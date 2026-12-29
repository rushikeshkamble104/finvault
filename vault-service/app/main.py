from __future__ import annotations

import base64
import hmac
import os
from typing import Any, List, Optional

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.vault_engine import VaultConflictError, VaultEngine, VaultLockedError, VaultRateLimitError

app = FastAPI(
    title="Personal Vault Microservice",
    description="Standalone local AES-256-GCM + PBKDF2-HMAC-SHA256 personal PII, credentials, and KMS vault.",
    version="0.2.0",
    docs_url="/docs",
)

engine = VaultEngine()
SERVICE_TOKEN = os.environ.get("FINVAULT_VAULT_TOKEN", "").strip()
_extra_hosts = {h.strip().lower() for h in os.environ.get("FINVAULT_ALLOWED_HOSTS", "").split(",") if h.strip()}
ALLOWED_HOSTS = {"127.0.0.1", "localhost", "[::1]", "testserver"} | _extra_hosts


@app.middleware("http")
async def security_middleware(request: Request, call_next):
    host_header = (request.headers.get("host") or "").strip().lower()
    if host_header.startswith("["):
        host_only = host_header.split("]")[0] + "]"
    elif ":" in host_header:
        host_only = host_header.rsplit(":", 1)[0]
    else:
        host_only = host_header
    if host_only and host_only not in ALLOWED_HOSTS:
        return JSONResponse(status_code=403, content={"detail": "Forbidden host header"})

    path = request.url.path
    if SERVICE_TOKEN and path != "/health":
        supplied = (request.headers.get("x-finvault-token") or "").strip()
        if not hmac.compare_digest(supplied, SERVICE_TOKEN):
            return JSONResponse(status_code=401, content={"detail": "Invalid or missing service token"})

    response = await call_next(request)
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["X-Frame-Options"] = "DENY"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["Cache-Control"] = "no-store"
    return response


class PassphraseRequest(BaseModel):
    passphrase: str


class SecretRequest(BaseModel):
    label: str
    bankName: Optional[str] = None
    productName: Optional[str] = None
    secretJson: str


class EncryptRequest(BaseModel):
    plaintext: str


class DecryptRequest(BaseModel):
    cipherB64: str
    ivB64: str


class LegacySecretRow(BaseModel):
    label: str
    bank_name: Optional[str] = None
    product_name: Optional[str] = None
    encrypted_payload: str
    iv_b64: str


class LegacyMigrationRequest(BaseModel):
    kdf_algorithm: str = "PBKDF2WithHmacSHA256"
    kdf_iterations: int = 310000
    salt_b64: str
    verifier_cipher_b64: str
    verifier_iv_b64: str
    secrets: List[LegacySecretRow] = Field(default_factory=list)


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
    except VaultRateLimitError as exc:
        raise HTTPException(status_code=429, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    if not ok:
        raise HTTPException(status_code=401, detail="Invalid passphrase")
    return {"unlocked": True}


@app.post("/api/vault/lock")
def lock_vault() -> dict[str, Any]:
    return engine.lock()


@app.post("/api/vault/wipe")
def wipe_vault() -> dict[str, Any]:
    return engine.wipe_all()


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


class SecretMergeRequest(BaseModel):
    label: str
    bankName: Optional[str] = None
    productName: Optional[str] = None
    patch: dict[str, Any]


class DocumentSyncRequest(BaseModel):
    documents: List[dict[str, Any]] = Field(default_factory=list)


class DocumentStatusUpdate(BaseModel):
    status: str
    filePathUnlocked: Optional[str] = None


@app.post("/api/vault/secrets/merge")
def merge_secret(req: SecretMergeRequest) -> dict[str, Any]:
    try:
        return engine.merge_secret(req.label, req.bankName, req.productName, req.patch)
    except VaultLockedError as exc:
        raise HTTPException(status_code=423, detail=str(exc)) from exc


@app.post("/api/vault/documents/sync")
def sync_documents(req: DocumentSyncRequest) -> dict[str, Any]:
    return engine.sync_documents(req.documents)


@app.get("/api/vault/documents")
def list_documents(status: Optional[str] = None, limit: int = 500) -> list[dict[str, Any]]:
    return engine.list_documents(status=status, limit=limit)


@app.get("/api/vault/documents/summary")
def documents_summary() -> dict[str, Any]:
    return engine.documents_summary()


@app.put("/api/vault/documents/{external_doc_id}")
def update_document(external_doc_id: int, req: DocumentStatusUpdate) -> dict[str, Any]:
    return engine.update_document_status(external_doc_id, req.status, req.filePathUnlocked)


@app.get("/api/vault/export")
def export_vault_bundle() -> dict[str, Any]:
    try:
        return engine.export_encrypted_bundle()
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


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
