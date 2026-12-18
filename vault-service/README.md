# Personal Vault Service (Standalone AES-256-GCM Microservice)

A lightweight, zero-cloud, cross-platform (Windows & macOS) local encryption & PII/credential vault service built with **FastAPI**, **SQLite**, and **AES-256-GCM + PBKDF2-HMAC-SHA256 (310,000 iterations)**.

Designed as an **independent microservice** (`127.0.0.1:8002`, ~35 MB RAM) so FinVault — or any other local desktop/web app — can share one encrypted personal identity, card/bank metadata, and local KMS (`encrypt`/`decrypt`) without embedding PII inside each product.

## Quick Start

### Windows (PowerShell)
```powershell
.\scripts\start-vault.ps1
```

### macOS / Linux
```bash
./scripts/start-vault.sh
```

Or directly:
```bash
python -m venv .venv
# Windows: .\.venv\Scripts\Activate.ps1
# macOS/Linux: source .venv/bin/activate
pip install -r requirements.txt
uvicorn app.main:app --host 127.0.0.1 --port 8002
```

## Configuration (Environment Variables)
- `VAULT_HOST`: Bind address (default `127.0.0.1`)
- `VAULT_PORT`: Port (default `8002`)
- `VAULT_DB_PATH`: SQLite database path (default `~/.personal-vault/vault.db`)

## API Endpoints
- `GET /health` — Service health & DB path
- `GET /api/vault/status` — `{ initialized, unlocked }`
- `POST /api/vault/init` — Initialize with master passphrase (`>= 8` chars)
- `POST /api/vault/unlock` — Derive in-memory AES-256-GCM key from passphrase
- `POST /api/vault/lock` — Zero out in-memory key immediately
- `GET /api/vault/readiness` — Identity completeness summary (`firstName`, `missingFields`, `ready`)
- `GET /api/vault/secrets` — Masked summaries of stored encrypted secrets
- `POST /api/vault/secrets` — Upsert an encrypted JSON secret by `label`
- `GET /api/vault/secrets/{id}/reveal` — Decrypt a secret (only when unlocked)
- `DELETE /api/vault/secrets/{id}` — Delete a secret
- `POST /api/vault/crypto/encrypt` & `POST /api/vault/crypto/decrypt` — General-purpose local KMS endpoints
