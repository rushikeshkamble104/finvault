from __future__ import annotations

from typing import Any

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from app.vault_engine import VaultConflictError, VaultEngine, VaultLockedError

app = FastAPI(
    title="Personal Vault Microservice",
    description="Standalone local AES-256-GCM + PBKDF2-HMAC-SHA256 personal PII, credentials, and KMS vault.",
    version="0.1.0",
    docs_url="/docs",
)

engine = VaultEngine()


class PassphraseRequest(BaseModel):
    passphrase: str


class SecretRequest(BaseModel):
    label: str
    bankName: str | None = None
    productName: str | None = None
    secretJson: str


class EncryptRequest(BaseModel):
    plaintext: str


class DecryptRequest(BaseModel):
    cipherB64: str
    ivB64: str


class LegacySecretRow(BaseModel):
    label: str
    bank_name: str | None = None
    product_name: str | None = None
    encrypted_payload: str
    iv_b64: str


class LegacyMigrationRequest(BaseModel):
    kdf_algorithm: str = "PBKDF2WithHmacSHA256"
    kdf_iterations: int = 310000
    salt_b64: str
    verifier_cipher_b64: str
    verifier_iv_b64: str
    secrets: list[LegacySecretRow] = Field(default_factory=list)


@app.get("/health")
def health() -> dict[str, Any]:
    st = engine.status()
    return {"status": "UP", "service": "personal-vault-service", **st}


@app.get("/api/vault/status")
def status() -> dict[str, Any]:
    return {"initialized": engine.is_initialized(), "unlocked": engine.is_unlocked()}


@app.post("/api/vault/init")
def init_vault(req: PassphraseRequest) -> dict[str, Any]:
    try:
        return engine.initialize(req.passphrase)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except VaultConflictError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc


@app.post("/api/vault/unlock")
def unlock_vault(req: PassphraseRequest) -> dict[str, Any]:
    try:
        ok = engine.unlock(req.passphrase)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    if not ok:
        raise HTTPException(status_code=401, detail="Invalid passphrase")
    return {"unlocked": True}


@app.post("/api/vault/lock")
def lock_vault() -> dict[str, Any]:
    return engine.lock()


@app.get("/api/vault/readiness")
def readiness() -> dict[str, Any]:
    return engine.readiness()


@app.get("/api/vault/secrets")
def list_secrets() -> list[dict[str, Any]]:
    try:
        return engine.list_secrets()
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.get("/api/vault/secrets/decrypted")
def list_decrypted_all() -> list[dict[str, Any]]:
    try:
        return engine.list_decrypted_all()
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.post("/api/vault/secrets")
def upsert_secret(req: SecretRequest) -> dict[str, Any]:
    try:
        return engine.upsert_secret(req.label, req.bankName, req.productName, req.secretJson)
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.get("/api/vault/secrets/{secret_id}/reveal")
def reveal_secret(secret_id: int) -> dict[str, Any]:
    try:
        res = engine.reveal_secret(secret_id)
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc
    if res is None:
        raise HTTPException(status_code=404, detail="Secret not found")
    return res


@app.delete("/api/vault/secrets/{secret_id}", status_code=204)
def delete_secret(secret_id: int) -> None:
    try:
        engine.delete_secret(secret_id)
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.post("/api/vault/crypto/encrypt")
def crypto_encrypt(req: EncryptRequest) -> dict[str, str]:
    try:
        return engine.encrypt(req.plaintext)
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.post("/api/vault/crypto/decrypt")
def crypto_decrypt(req: DecryptRequest) -> dict[str, str]:
    try:
        return {"plaintext": engine.decrypt(req.cipherB64, req.ivB64)}
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.post("/api/vault/migrate-from-legacy")
def migrate_from_legacy(req: LegacyMigrationRequest) -> dict[str, Any]:
    return engine.import_legacy_snapshot(
        req.kdf_algorithm,
        req.kdf_iterations,
        req.salt_b64,
        req.verifier_cipher_b64,
        req.verifier_iv_b64,
        [s.model_dump() for s in req.secrets],
    )
