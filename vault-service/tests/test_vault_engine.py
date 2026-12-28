import os
import stat
import tempfile
import time
from pathlib import Path

from app.vault_engine import (
    VaultAuthError,
    VaultConflictError,
    VaultEngine,
    VaultLockedError,
)


def test_vault_lifecycle_crypto_and_readiness() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        db_path = Path(tmp) / "vault.db"
        engine = VaultEngine(db_path)
        assert engine.is_initialized() is False
        assert engine.is_unlocked() is False

        init_res = engine.initialize("StrongPass#2026")
        assert init_res == {"initialized": True, "unlocked": True}
        assert engine.is_initialized() is True
        assert engine.is_unlocked() is True

        # Enforce owner-only file permissions on POSIX
        if os.name == "posix":
            mode = stat.S_IMODE(db_path.stat().st_mode)
            assert mode == 0o600, f"Expected 0600 vault.db permissions, got {oct(mode)}"

        try:
            engine.initialize("AnotherPass#2026")
            assert False, "Expected conflict on double init"
        except VaultConflictError:
            pass

        enc = engine.encrypt("top-secret-refresh-token")
        assert engine.decrypt(enc["cipherB64"], enc["ivB64"]) == "top-secret-refresh-token"

        engine.upsert_secret(
            "PERSONAL_IDENTITY",
            "ALL",
            "IDENTITY",
            '{"fullName": "Aarav Verma", "dob": "15081996", "pan": "ABCDE1234F", "mobileNumber": "9876543210"}',
        )
        r = engine.readiness()
        assert r["ready"] is True
        assert r["firstName"] == "Aarav"
        assert r["missingFields"] == []

        secrets = engine.list_secrets()
        assert len(secrets) == 1
        assert secrets[0]["summary"]["mobileMasked"] == "••••••3210"

        revealed = engine.reveal_secret(secrets[0]["id"])
        assert revealed is not None and revealed["fields"]["mobileNumber"] == "9876543210"

        # Encrypted .fvault bundle contains no plaintext PII
        bundle = engine.export_encrypted_bundle()
        assert bundle["format"] == "fvault-v1"
        assert bundle["kdf_iterations"] == 600_000
        assert "9876543210" not in str(bundle)
        assert "ABCDE1234F" not in str(bundle)

        engine.lock()
        assert engine.is_unlocked() is False
        try:
            engine.list_secrets()
            assert False, "Expected locked error"
        except VaultLockedError:
            pass

        assert engine.unlock("WrongPass123") is False
        assert engine.unlock("StrongPass#2026") is True
        assert engine.decrypt(enc["cipherB64"], enc["ivB64"]) == "top-secret-refresh-token"


def test_vault_security_hardening() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        # 1. Idle auto-lock
        idle_engine = VaultEngine(Path(tmp) / "idle.db", idle_timeout_seconds=1)
        idle_engine.initialize("StrongPass#2026")
        assert idle_engine.is_unlocked() is True
        time.sleep(1.15)
        assert idle_engine.is_unlocked() is False

        # 2. Brute-force exponential backoff after 5 wrong passphrases
        bf_engine = VaultEngine(Path(tmp) / "bf.db")
        bf_engine.initialize("StrongPass#2026")
        bf_engine.lock()
        for _ in range(5):
            assert bf_engine.unlock("WrongPass#999") is False
        try:
            bf_engine.unlock("StrongPass#2026")
            assert False, "Expected lockout error after 5 failed attempts"
        except VaultAuthError:
            pass

        # 3. Legacy downgrade rejection (kdf_iterations < 100,000)
        mig_engine = VaultEngine(Path(tmp) / "mig.db")
        try:
            mig_engine.import_legacy_snapshot(
                "PBKDF2WithHmacSHA256",
                1000,
                "AAAAAAAAAAAAAAAAAAAAAA==",
                "AAAA",
                "AAAAAAAAAAAAAAAA",
                [],
            )
            assert False, "Expected rejection of weak KDF iterations"
        except ValueError:
            pass


if __name__ == "__main__":
    test_vault_lifecycle_crypto_and_readiness()
    test_vault_security_hardening()
    print("Standalone vault-service tests PASSED")
