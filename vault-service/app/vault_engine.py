from __future__ import annotations

import base64
from contextlib import contextmanager
import json
import os
import re
import sqlite3
import stat
import threading
import time
from pathlib import Path
from typing import Any

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

KDF_ALGO = "PBKDF2WithHmacSHA256"
KDF_ITERATIONS = 600_000
MIN_KDF_ITERATIONS = 100_000
MAX_KDF_ITERATIONS = 2_000_000
KEY_BYTES = 32
GCM_IV_BYTES = 12
VERIFIER_PLAINTEXT = "FINVAULT_VERIFIED_V1"


def default_db_path() -> Path:
    env_path = os.environ.get("VAULT_DB_PATH")
    if env_path:
        return Path(env_path).expanduser()
    return Path.home() / ".personal-vault" / "vault.db"


class VaultLockedError(PermissionError):
    pass


class VaultConflictError(RuntimeError):
    pass


class VaultAuthError(RuntimeError):
    pass


VaultRateLimitError = VaultAuthError


MAX_UNLOCK_ATTEMPTS = 5
UNLOCK_COOLDOWN_SECONDS = 300


class VaultEngine:
    """Thread-safe standalone AES-256-GCM + PBKDF2-HMAC-SHA256 local vault."""

    def __init__(self, db_path: Path | None = None, idle_timeout_seconds: int | None = None) -> None:
        self.db_path = (db_path or default_db_path()).expanduser()
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        try:
            os.chmod(self.db_path.parent, stat.S_IRUSR | stat.S_IWUSR | stat.S_IXUSR)
        except OSError:
            pass
        self._lock = threading.RLock()
        self._active_key: bytearray | None = None
        self._last_activity_monotonic: float = 0.0
        env_timeout = os.environ.get("FINVAULT_VAULT_IDLE_TIMEOUT_SECONDS", "").strip()
        if idle_timeout_seconds is not None:
            self._idle_timeout_seconds = max(0, int(idle_timeout_seconds))
        elif env_timeout.isdigit():
            self._idle_timeout_seconds = max(0, int(env_timeout))
        else:
            self._idle_timeout_seconds = 900
        self._failed_unlocks: int = 0
        self._unlock_locked_until: float = 0.0
        self._init_schema()
        try:
            if self.db_path.exists():
                os.chmod(self.db_path, stat.S_IRUSR | stat.S_IWUSR)
        except OSError:
            pass

    @contextmanager
    def _connect(self):
        conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
        conn.row_factory = sqlite3.Row
        try:
            with conn:
                yield conn
        finally:
            conn.close()

    def _init_schema(self) -> None:
        with self._lock, self._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS vault_config (
                    id                  INTEGER PRIMARY KEY CHECK (id = 1),
                    kdf_algorithm       TEXT NOT NULL DEFAULT 'PBKDF2WithHmacSHA256',
                    kdf_iterations      INTEGER NOT NULL DEFAULT 310000,
                    salt_b64            TEXT NOT NULL,
                    verifier_cipher_b64 TEXT NOT NULL,
                    verifier_iv_b64     TEXT NOT NULL,
                    created_at          TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at          TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );

                CREATE TABLE IF NOT EXISTS vault_secrets (
                    id                INTEGER PRIMARY KEY AUTOINCREMENT,
                    label             TEXT NOT NULL UNIQUE,
                    bank_name         TEXT,
                    product_name      TEXT,
                    encrypted_payload TEXT NOT NULL,
                    iv_b64            TEXT NOT NULL,
                    created_at        TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at        TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );

                CREATE TABLE IF NOT EXISTS vault_documents (
                    id                  INTEGER PRIMARY KEY AUTOINCREMENT,
                    external_doc_id     INTEGER UNIQUE,
                    bank_name           TEXT NOT NULL,
                    product_name        TEXT NOT NULL,
                    period_ym           TEXT,
                    file_name           TEXT,
                    file_path_locked    TEXT,
                    file_path_unlocked  TEXT,
                    sha256_hash         TEXT,
                    status              TEXT NOT NULL DEFAULT 'PENDING',
                    source_subject      TEXT,
                    password_hint       TEXT,
                    updated_at          TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );

                CREATE INDEX IF NOT EXISTS idx_vault_docs_status ON vault_documents(status);
                CREATE INDEX IF NOT EXISTS idx_vault_docs_bank ON vault_documents(bank_name);
                """
            )

    def _derive_key(self, passphrase: str, salt: bytes, iterations: int) -> bytes:
        kdf = PBKDF2HMAC(
            algorithm=hashes.SHA256(),
            length=KEY_BYTES,
            salt=salt,
            iterations=iterations,
        )
        return kdf.derive(passphrase.encode("utf-8"))

    def _encrypt_with_key(self, key: bytes, plaintext: str) -> tuple[str, str]:
        iv = os.urandom(GCM_IV_BYTES)
        ct = AESGCM(key).encrypt(iv, plaintext.encode("utf-8"), None)
        return (
            base64.b64encode(ct).decode("ascii"),
            base64.b64encode(iv).decode("ascii"),
        )

    def _decrypt_with_key(self, key: bytes, cipher_b64: str, iv_b64: str) -> str:
        ct = base64.b64decode(cipher_b64)
        iv = base64.b64decode(iv_b64)
        pt = AESGCM(key).decrypt(iv, ct, None)
        return pt.decode("utf-8")

    def _require_key(self) -> bytes:
        if self._active_key is not None and self._idle_timeout_seconds > 0:
            if time.monotonic() - self._last_activity_monotonic >= self._idle_timeout_seconds:
                self._zero_active_key()
        key = self._active_key
        if key is None:
            raise VaultLockedError("Vault is locked. Unlock with your master passphrase first.")
        self._last_activity_monotonic = time.monotonic()
        return bytes(key)

    def _zero_active_key(self) -> None:
        if self._active_key is not None:
            for i in range(len(self._active_key)):
                self._active_key[i] = 0
            self._active_key = None
        self._last_activity_monotonic = 0.0

    def is_initialized(self) -> bool:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT COUNT(*) AS c FROM vault_config WHERE id = 1").fetchone()
            return bool(row and row["c"] > 0)

    def is_unlocked(self) -> bool:
        with self._lock:
            if self._active_key is not None and self._idle_timeout_seconds > 0:
                if time.monotonic() - self._last_activity_monotonic >= self._idle_timeout_seconds:
                    self._zero_active_key()
            return self._active_key is not None

    def status(self) -> dict[str, Any]:
        return {
            "initialized": self.is_initialized(),
            "unlocked": self.is_unlocked(),
            "dbPath": str(self.db_path),
        }

    def wipe_all(self) -> dict[str, Any]:
        """Permanently erase all vault config, encrypted secrets, and tracked document metadata."""
        with self._lock:
            self._zero_active_key()
            self._failed_unlocks = 0
            self._unlock_locked_until = 0.0
            with self._connect() as conn:
                conn.execute("DELETE FROM vault_secrets")
                conn.execute("DELETE FROM vault_documents")
                conn.execute("DELETE FROM vault_config")
            # Reclaim freed pages so erased ciphertext/metadata does not linger on disk
            conn = sqlite3.connect(str(self.db_path), isolation_level=None, check_same_thread=False)
            try:
                conn.execute("VACUUM")
            finally:
                conn.close()
            return {"wiped": True, "initialized": False, "unlocked": False}

    def initialize(self, passphrase: str) -> dict[str, Any]:
        if not passphrase or len(passphrase) < 8:
            raise ValueError("Master passphrase must be at least 8 characters.")
        with self._lock:
            if self.is_initialized():
                raise VaultConflictError("Vault is already initialized.")
            salt = os.urandom(16)
            key = self._derive_key(passphrase, salt, KDF_ITERATIONS)
            verifier_cipher, verifier_iv = self._encrypt_with_key(key, VERIFIER_PLAINTEXT)
            with self._connect() as conn:
                conn.execute(
                    """
                    INSERT INTO vault_config (id, kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64)
                    VALUES (1, ?, ?, ?, ?, ?)
                    """,
                    (
                        KDF_ALGO,
                        KDF_ITERATIONS,
                        base64.b64encode(salt).decode("ascii"),
                        verifier_cipher,
                        verifier_iv,
                    ),
                )
            self._active_key = bytearray(key)
            self._last_activity_monotonic = time.monotonic()
            return {"initialized": True, "unlocked": True}

    def unlock(self, passphrase: str) -> bool:
        with self._lock, self._connect() as conn:
            now = time.monotonic()
            if self._unlock_locked_until > now:
                remaining = int(self._unlock_locked_until - now) + 1
                raise VaultRateLimitError(f"Too many failed Vault attempts. Wait {remaining}s.")
            cfg = conn.execute(
                "SELECT kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1"
            ).fetchone()
            if cfg is None:
                raise ValueError("Vault is not initialized yet.")
            iterations = int(cfg["kdf_iterations"])
            if iterations < MIN_KDF_ITERATIONS or iterations > MAX_KDF_ITERATIONS:
                raise ValueError("Stored KDF iteration count is outside allowed bounds.")
            salt = base64.b64decode(cfg["salt_b64"])
            candidate = self._derive_key(passphrase, salt, iterations)
            try:
                plain = self._decrypt_with_key(candidate, cfg["verifier_cipher_b64"], cfg["verifier_iv_b64"])
                if plain != VERIFIER_PLAINTEXT:
                    self._record_unlock_failure()
                    return False
                self._failed_unlocks = 0
                self._unlock_locked_until = 0.0
                self._active_key = bytearray(candidate)
                self._last_activity_monotonic = time.monotonic()
                return True
            except Exception:
                self._record_unlock_failure()
                return False

    def _record_unlock_failure(self) -> None:
        self._failed_unlocks += 1
        if self._failed_unlocks >= MAX_UNLOCK_ATTEMPTS:
            exp = min(6, self._failed_unlocks - MAX_UNLOCK_ATTEMPTS)
            delay = min(UNLOCK_COOLDOWN_SECONDS, 5 * (2 ** exp))
            self._unlock_locked_until = time.monotonic() + delay

    def export_encrypted_bundle(self) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            cfg = conn.execute(
                "SELECT kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 "
                "FROM vault_config WHERE id = 1"
            ).fetchone()
            if cfg is None:
                raise ValueError("Vault is not initialized yet.")
            rows = conn.execute(
                "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 "
                "FROM vault_secrets ORDER BY label"
            ).fetchall()
            return {
                "format": "fvault-v1",
                "kdf_algorithm": cfg["kdf_algorithm"],
                "kdf_iterations": cfg["kdf_iterations"],
                "salt_b64": cfg["salt_b64"],
                "verifier_cipher_b64": cfg["verifier_cipher_b64"],
                "verifier_iv_b64": cfg["verifier_iv_b64"],
                "secrets": [dict(r) for r in rows],
            }

    def lock(self) -> dict[str, Any]:
        with self._lock:
            self._zero_active_key()
        return {"unlocked": False}

    def encrypt(self, plaintext: str) -> dict[str, str]:
        with self._lock:
            key = self._require_key()
            cipher_b64, iv_b64 = self._encrypt_with_key(key, plaintext)
            return {"cipherB64": cipher_b64, "ivB64": iv_b64}

    def decrypt(self, cipher_b64: str, iv_b64: str) -> str:
        with self._lock:
            key = self._require_key()
            return self._decrypt_with_key(key, cipher_b64, iv_b64)

    def import_legacy_snapshot(
        self,
        kdf_algorithm: str,
        kdf_iterations: int,
        salt_b64: str,
        verifier_cipher_b64: str,
        verifier_iv_b64: str,
        secrets: list[dict[str, Any]],
    ) -> dict[str, Any]:
        with self._lock:
            if self.is_initialized():
                return {"migrated": False, "reason": "Already initialized"}
            if kdf_algorithm and kdf_algorithm != KDF_ALGO:
                raise ValueError(f"Unsupported KDF algorithm: {kdf_algorithm}")
            if not (MIN_KDF_ITERATIONS <= int(kdf_iterations) <= MAX_KDF_ITERATIONS):
                raise ValueError("Legacy KDF iterations outside allowed security bounds.")
            if len(base64.b64decode(salt_b64)) < 16 or len(base64.b64decode(verifier_iv_b64)) != GCM_IV_BYTES:
                raise ValueError("Invalid legacy vault salt or IV length.")
            with self._connect() as conn:
                conn.execute(
                    """
                    INSERT INTO vault_config (id, kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64)
                    VALUES (1, ?, ?, ?, ?, ?)
                    """,
                    (kdf_algorithm or KDF_ALGO, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64),
                )
                for s in secrets:
                    conn.execute(
                        """
                        INSERT INTO vault_secrets (label, bank_name, product_name, encrypted_payload, iv_b64)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (label) DO NOTHING
                        """,
                        (
                            s["label"],
                            s.get("bank_name"),
                            s.get("product_name"),
                            s["encrypted_payload"],
                            s["iv_b64"],
                        ),
                    )
            return {"migrated": True, "importedSecrets": len(secrets)}

    def upsert_secret(
        self, label: str, bank_name: str | None, product_name: str | None, secret_json: str
    ) -> dict[str, Any]:
        with self._lock:
            key = self._require_key()
            cipher_b64, iv_b64 = self._encrypt_with_key(key, secret_json)
            with self._connect() as conn:
                conn.execute(
                    """
                    INSERT INTO vault_secrets (label, bank_name, product_name, encrypted_payload, iv_b64)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (label) DO UPDATE SET
                        bank_name = excluded.bank_name,
                        product_name = excluded.product_name,
                        encrypted_payload = excluded.encrypted_payload,
                        iv_b64 = excluded.iv_b64,
                        updated_at = CURRENT_TIMESTAMP
                    """,
                    (label, bank_name, product_name, cipher_b64, iv_b64),
                )
            return {"saved": True, "label": label}

    def list_secrets(self) -> list[dict[str, Any]]:
        with self._lock:
            key = self._require_key()
            with self._connect() as conn:
                rows = conn.execute(
                    "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64, updated_at "
                    "FROM vault_secrets ORDER BY label"
                ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                json_text = self._decrypt_with_key(key, row["encrypted_payload"], row["iv_b64"])
                out.append({
                    "id": row["id"],
                    "label": row["label"],
                    "bank_name": row["bank_name"],
                    "product_name": row["product_name"],
                    "summary": summarize_secret(json_text),
                    "updated_at": row["updated_at"],
                })
            return out

    def reveal_secret(self, secret_id: int) -> dict[str, Any] | None:
        with self._lock:
            key = self._require_key()
            with self._connect() as conn:
                row = conn.execute(
                    "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets WHERE id = ?",
                    (secret_id,),
                ).fetchone()
            if row is None:
                return None
            json_text = self._decrypt_with_key(key, row["encrypted_payload"], row["iv_b64"])
            fields = json.loads(json_text)
            return {
                "id": row["id"],
                "label": row["label"],
                "bank_name": row["bank_name"],
                "product_name": row["product_name"],
                "fields": fields,
            }

    def list_decrypted_all(self) -> list[dict[str, Any]]:
        with self._lock:
            key = self._require_key()
            with self._connect() as conn:
                rows = conn.execute(
                    "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets ORDER BY label"
                ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                json_text = self._decrypt_with_key(key, row["encrypted_payload"], row["iv_b64"])
                out.append({
                    "id": row["id"],
                    "label": row["label"],
                    "bank_name": row["bank_name"],
                    "product_name": row["product_name"],
                    "fields": json.loads(json_text),
                })
            return out

    def delete_secret(self, secret_id: int) -> None:
        with self._lock:
            self._require_key()
            with self._connect() as conn:
                conn.execute("DELETE FROM vault_secrets WHERE id = ?", (secret_id,))

    def merge_secret(
        self, label: str, bank_name: str | None, product_name: str | None, patch: dict[str, Any]
    ) -> dict[str, Any]:
        """Merges non-empty fields into an existing secret without wiping user-entered PII/CVV/expiry."""
        with self._lock:
            key = self._require_key()
            existing: dict[str, Any] = {}
            with self._connect() as conn:
                row = conn.execute(
                    "SELECT encrypted_payload, iv_b64 FROM vault_secrets WHERE label = ?",
                    (label,),
                ).fetchone()
                if row is not None:
                    try:
                        existing = json.loads(self._decrypt_with_key(key, row["encrypted_payload"], row["iv_b64"]))
                    except Exception:
                        existing = {}
            for k, v in patch.items():
                if v is not None and str(v).strip() != "":
                    existing[k] = v
            return self.upsert_secret(label, bank_name, product_name, json.dumps(existing))

    # ==================== VAULT PDF DOCUMENTS (SEPARATE DB) ====================

    def sync_documents(self, docs: list[dict[str, Any]]) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            count = 0
            for d in docs:
                ext_id = d.get("external_doc_id")
                if ext_id is None:
                    continue
                conn.execute(
                    """
                    INSERT INTO vault_documents (
                        external_doc_id, bank_name, product_name, period_ym, file_name,
                        file_path_locked, file_path_unlocked, sha256_hash, status,
                        source_subject, password_hint, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                    ON CONFLICT (external_doc_id) DO UPDATE SET
                        bank_name = excluded.bank_name,
                        product_name = excluded.product_name,
                        period_ym = excluded.period_ym,
                        file_name = excluded.file_name,
                        file_path_locked = excluded.file_path_locked,
                        file_path_unlocked = excluded.file_path_unlocked,
                        sha256_hash = excluded.sha256_hash,
                        status = excluded.status,
                        source_subject = excluded.source_subject,
                        password_hint = excluded.password_hint,
                        updated_at = CURRENT_TIMESTAMP
                    """,
                    (
                        int(ext_id),
                        str(d.get("bank_name") or "Other_Bank"),
                        str(d.get("product_name") or "Statement"),
                        str(d.get("period_ym") or ""),
                        str(d.get("file_name") or ""),
                        d.get("file_path_locked"),
                        d.get("file_path_unlocked"),
                        d.get("sha256_hash"),
                        str(d.get("status") or "PENDING"),
                        d.get("source_subject"),
                        d.get("password_hint"),
                    ),
                )
                count += 1
        return {"synced": count}

    def list_documents(self, status: str | None = None, limit: int = 500) -> list[dict[str, Any]]:
        clamped = max(1, min(5000, int(limit)))
        with self._lock, self._connect() as conn:
            if status:
                rows = conn.execute(
                    "SELECT * FROM vault_documents WHERE status = ? ORDER BY period_ym DESC, id DESC LIMIT ?",
                    (status, clamped),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM vault_documents ORDER BY period_ym DESC, id DESC LIMIT ?",
                    (clamped,),
                ).fetchall()
        return [dict(r) for r in rows]

    def documents_summary(self) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            totals = conn.execute(
                """
                SELECT
                    COUNT(*) AS total,
                    SUM(CASE WHEN status = 'PARSED' THEN 1 ELSE 0 END) AS parsed,
                    SUM(CASE WHEN status = 'NEEDS_PASSWORD' THEN 1 ELSE 0 END) AS needs_password
                FROM vault_documents
                """
            ).fetchone()
            breakdown = conn.execute(
                """
                SELECT bank_name, product_name, status, COUNT(*) AS count
                FROM vault_documents
                GROUP BY bank_name, product_name, status
                ORDER BY bank_name, product_name, status
                """
            ).fetchall()
        return {
            "totals": {
                "total": int((totals["total"] if totals else 0) or 0),
                "parsed": int((totals["parsed"] if totals else 0) or 0),
                "needs_password": int((totals["needs_password"] if totals else 0) or 0),
            },
            "breakdown": [dict(r) for r in breakdown],
            "dbPath": str(self.db_path),
        }

    def update_document_status(
        self, external_doc_id: int, status: str, file_path_unlocked: str | None = None
    ) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                UPDATE vault_documents
                SET status = ?, file_path_unlocked = COALESCE(?, file_path_unlocked), updated_at = CURRENT_TIMESTAMP
                WHERE external_doc_id = ?
                """,
                (status, file_path_unlocked, int(external_doc_id)),
            )
        return {"updated": True, "external_doc_id": external_doc_id, "status": status}

    def readiness(self) -> dict[str, Any]:
        initialized = self.is_initialized()
        unlocked = self.is_unlocked()
        if not unlocked:
            return {
                "initialized": initialized,
                "unlocked": False,
                "ready": False,
                "missingFields": ["fullName", "dob", "pan", "mobileNumber"],
            }

        with self._lock:
            key = self._require_key()
            with self._connect() as conn:
                rows = conn.execute(
                    "SELECT label, encrypted_payload, iv_b64 FROM vault_secrets "
                    "WHERE label IN ('PRIMARY_PROFILE', 'PERSONAL_IDENTITY') ORDER BY label DESC"
                ).fetchall()
            merged: dict[str, Any] = {}
            for row in rows:
                try:
                    data = json.loads(self._decrypt_with_key(key, row["encrypted_payload"], row["iv_b64"]))
                    for k, v in data.items():
                        if v is not None and str(v).strip() and k not in merged:
                            merged[k] = v
                except Exception:
                    pass

        full_name = str(merged.get("fullName") or "").strip()
        dob = re.sub(r"[^0-9]", "", str(merged.get("dob") or ""))
        pan = str(merged.get("pan") or "").strip()
        mobile = re.sub(r"[^0-9]", "", str(merged.get("mobileNumber") or ""))

        missing: list[str] = []
        if not full_name:
            missing.append("fullName")
        if len(dob) != 8:
            missing.append("dob")
        if len(pan) < 10:
            missing.append("pan")
        if len(mobile) < 10:
            missing.append("mobileNumber")

        first_raw = full_name.split()[0] if full_name else ""
        first_name = first_raw[:1].upper() + first_raw[1:].lower() if first_raw else ""

        return {
            "initialized": initialized,
            "unlocked": True,
            "ready": bool(full_name and len(dob) == 8 and len(mobile) >= 10),
            "hasName": bool(full_name),
            "firstName": first_name,
            "fullName": full_name,
            "hasDob": len(dob) == 8,
            "dobMasked": f"••••{dob[4:]}" if len(dob) == 8 else "",
            "hasPan": len(pan) >= 10,
            "panMasked": f"{pan[:3]}••••{pan[-2:]}" if len(pan) >= 6 else "",
            "hasMobile": len(mobile) >= 10,
            "mobileMasked": f"••••••{mobile[-4:]}" if len(mobile) >= 4 else "",
            "missingFields": missing,
        }


def summarize_secret(secret_json: str) -> dict[str, Any]:
    try:
        m = json.loads(secret_json)
    except Exception:
        return {}
    out: dict[str, Any] = {}
    full_name = str(m.get("fullName") or "").strip()
    if full_name:
        out["hasName"] = True
        out["fullName"] = full_name
    dob = re.sub(r"[^0-9]", "", str(m.get("dob") or ""))
    if dob:
        out["hasDob"] = True
        if len(dob) == 8:
            out["dobMasked"] = f"••••{dob[4:]}"
    pan = str(m.get("pan") or "").strip()
    if pan:
        out["hasPan"] = True
        if len(pan) >= 6:
            out["panMasked"] = f"{pan[:3]}••••{pan[-2:]}"
    mob = re.sub(r"[^0-9]", "", str(m.get("mobileNumber") or ""))
    if mob:
        out["hasMobile"] = True
        if len(mob) >= 4:
            out["mobileMasked"] = f"••••••{mob[-4:]}"
    if str(m.get("cardLast4") or "").strip():
        out["cardLast4"] = str(m["cardLast4"]).strip()
    if str(m.get("cardName") or "").strip():
        out["cardName"] = str(m["cardName"]).strip()
    if str(m.get("cardholderName") or "").strip():
        out["cardholderName"] = str(m["cardholderName"]).strip()
    if str(m.get("network") or "").strip():
        out["network"] = str(m["network"]).strip()
    if str(m.get("expiry") or "").strip():
        out["hasExpiry"] = True
        out["expiryMasked"] = "••/••"
    if str(m.get("cvv") or "").strip():
        out["hasCvv"] = True
        out["cvvMasked"] = "•••"
    if m.get("creditLimit") not in (None, ""):
        out["creditLimit"] = m.get("creditLimit")
    if m.get("billingDay") not in (None, ""):
        out["billingDay"] = m.get("billingDay")
    card_digits = re.sub(r"[^0-9]", "", str(m.get("cardNumber") or ""))
    if card_digits:
        out["hasFullCard"] = len(card_digits) >= 12
        if len(card_digits) >= 4:
            out["cardLast4"] = card_digits[-4:]
    if str(m.get("ifsc") or "").strip():
        out["hasIfsc"] = True
        out["ifsc"] = str(m["ifsc"]).strip()
    if str(m.get("accountType") or "").strip():
        out["accountType"] = str(m["accountType"]).strip()
    if str(m.get("upiId") or "").strip():
        out["hasUpi"] = True
    if str(m.get("pin") or "").strip():
        out["hasPin"] = True
    acct_digits = re.sub(r"[^0-9]", "", str(m.get("accountNumber") or ""))
    acct_last4 = re.sub(r"[^0-9]", "", str(m.get("accountLast4") or ""))
    if not acct_last4 and len(acct_digits) >= 4:
        acct_last4 = acct_digits[-4:]
    if acct_last4:
        out["accountLast4"] = acct_last4
    if acct_digits:
        out["hasAccountNumber"] = True
    if str(m.get("customerId") or "").strip():
        out["hasCustomerId"] = True
    if str(m.get("customPassword") or "").strip():
        out["hasCustomPassword"] = True
    return out
