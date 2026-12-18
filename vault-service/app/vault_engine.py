from __future__ import annotations

import base64
from contextlib import contextmanager
import json
import os
import re
import sqlite3
import threading
from pathlib import Path
from typing import Any

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

KDF_ALGO = "PBKDF2WithHmacSHA256"
KDF_ITERATIONS = 310_000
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


class VaultEngine:
    """Thread-safe standalone AES-256-GCM + PBKDF2-HMAC-SHA256 local vault."""

    def __init__(self, db_path: Path | None = None) -> None:
        self.db_path = (db_path or default_db_path()).expanduser()
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._active_key: bytes | None = None
        self._init_schema()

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
        key = self._active_key
        if key is None:
            raise VaultLockedError("Vault is locked. Unlock with your master passphrase first.")
        return key

    def is_initialized(self) -> bool:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT COUNT(*) AS c FROM vault_config WHERE id = 1").fetchone()
            return bool(row and row["c"] > 0)

    def is_unlocked(self) -> bool:
        return self._active_key is not None

    def status(self) -> dict[str, Any]:
        return {
            "initialized": self.is_initialized(),
            "unlocked": self.is_unlocked(),
            "dbPath": str(self.db_path),
        }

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
            self._active_key = key
            return {"initialized": True, "unlocked": True}

    def unlock(self, passphrase: str) -> bool:
        with self._lock, self._connect() as conn:
            cfg = conn.execute(
                "SELECT kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1"
            ).fetchone()
            if cfg is None:
                raise ValueError("Vault is not initialized yet.")
            iterations = int(cfg["kdf_iterations"])
            salt = base64.b64decode(cfg["salt_b64"])
            candidate = self._derive_key(passphrase, salt, iterations)
            try:
                plain = self._decrypt_with_key(candidate, cfg["verifier_cipher_b64"], cfg["verifier_iv_b64"])
                if plain != VERIFIER_PLAINTEXT:
                    return False
                self._active_key = candidate
                return True
            except Exception:
                return False

    def lock(self) -> dict[str, Any]:
        with self._lock:
            self._active_key = None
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
    card_digits = re.sub(r"[^0-9]", "", str(m.get("cardNumber") or ""))
    if card_digits:
        out["hasFullCard"] = len(card_digits) >= 12
        if len(card_digits) >= 4:
            out["cardLast4"] = card_digits[-4:]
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
