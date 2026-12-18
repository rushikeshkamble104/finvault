import tempfile
from pathlib import Path

from app.vault_engine import VaultConflictError, VaultEngine, VaultLockedError


def test_vault_lifecycle_crypto_and_readiness() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        engine = VaultEngine(Path(tmp) / "vault.db")
        assert engine.is_initialized() is False
        assert engine.is_unlocked() is False

        init_res = engine.initialize("StrongPass#2026")
        assert init_res == {"initialized": True, "unlocked": True}
        assert engine.is_initialized() is True
        assert engine.is_unlocked() is True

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


if __name__ == "__main__":
    test_vault_lifecycle_crypto_and_readiness()
    print("Standalone vault-service tests PASSED")
