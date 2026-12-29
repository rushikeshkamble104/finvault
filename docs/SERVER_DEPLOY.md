# FinVault Self-Hosted Server Deployment Guide

Deploy a single FinVault server once via Docker Compose, then use it securely from **macOS**, **Windows**, **Android**, and **any web browser** — with built-in **read-only streaming IMAP**, **DB-only minimal storage**, **username + password + PIN auth**, and **per-user E2EE vault keys** (zero MailCraft or Google Cloud API dependency).

## 1. Architecture Overview

```mermaid
flowchart LR
    WEB["Web Browser (macOS / Windows / Linux / Mobile)"] -->|"HTTPS :443"| CAD["Caddy (Auto TLS)"]
    MAC["macOS / Windows App\n(FINVAULT_SERVER_URL=https://...)"] -->|"HTTPS :443"| CAD
    AND["Android App\n(Username / Password / PIN)"] -->|"HTTPS :443"| CAD

    CAD --> NGINX["web (Nginx SPA + /api proxy)"]
    NGINX --> API["backend (Spring Boot 3.5, :8085)"]
    API --> PG[("postgres (PostgreSQL 16)")]
    API --> WRK["worker (FastAPI IMAP/PDF, :8001)"]
    API --> VLT["vault-service (:8002)"]
    WRK -.->|"Read-Only IMAP/TLS (EXAMINE)"| MAIL["Gmail / Zoho / iCloud / Fastmail"]
```

Only ports `80`/`443` (or `127.0.0.1:8080` behind your own proxy) are exposed. PostgreSQL, `worker`, and `vault-service` stay strictly on the internal Docker bridge network.

## 2. Quick Start (Linux VPS / Home Server)

1. **Clone the repository and create `.env`:**
   ```bash
   cp .env.example .env
   ```

2. **Generate strong random secrets into `.env`:**
   ```bash
   openssl rand -hex 32     # -> POSTGRES_PASSWORD
   openssl rand -hex 32     # -> FINVAULT_WORKER_TOKEN
   openssl rand -hex 32     # -> FINVAULT_VAULT_TOKEN
   openssl rand -base64 32  # -> FINVAULT_SERVER_KEY (optional: enables encrypted saved IMAP App Passwords)
   ```

3. **Configure domain & origin in `.env`:**
   ```dotenv
   FINVAULT_DOMAIN=finvault.yourdomain.com
   FINVAULT_ALLOWED_ORIGINS=https://finvault.yourdomain.com
   FINVAULT_AUTH_REQUIRED=true
   FINVAULT_ALLOW_SIGNUP=true
   FINVAULT_RETENTION_MODE=MINIMAL
   ```

4. **Launch with automatic Let's Encrypt HTTPS (Caddy):**
   ```bash
   docker compose --profile tls up -d --build
   ```
   *(Or omit `--profile tls` if you already terminate TLS with Cloudflare Tunnel / Tailscale / Nginx on the host — it binds safely to `127.0.0.1:8080`.)*

5. **Lock down registration (optional, after creating household accounts):**
   Set `FINVAULT_ALLOW_SIGNUP=false` in `.env` and run:
   ```bash
   docker compose up -d backend
   ```

## 3. Connecting Every Device

| Client | How to Connect |
| --- | --- |
| **Web Browser** | Open `https://finvault.yourdomain.com`, sign in or create an account (username, password, optional 4–8 digit PIN). Browser stores the session in an `HttpOnly; SameSite=Strict; Secure` cookie. |
| **macOS / Windows Desktop App** | Launch with `FINVAULT_SERVER_URL=https://finvault.yourdomain.com` to skip spawning local PostgreSQL/Python services and connect directly to your server. |
| **Android App** | Open the **Vault** tab → **FinVault Server Account** → enter `https://finvault.yourdomain.com`, username, password (and optional PIN on signup). Non-loopback HTTP is blocked. |

## 4. Storage Retention Modes (Zero Mail Bloat)

| Mode | Raw Mail Bodies | `_locked/` PDFs | Unlocked PDFs | `raw_extracted_json` | Recommended For |
| --- | --- | --- | --- | --- | --- |
| **`MINIMAL` (default)** | Discarded after parsing | Deleted once unlocked | Deleted after parsing | Cleared (`NULL`) after parsing | Server & low-disk laptops |
| **`BALANCED`** | Stripped hints kept | Deleted once unlocked | Kept on disk | Kept | Users who want unlocked PDF copies |
| **`FULL_ARCHIVE`** | Stripped hints kept (≤15 KB) | Kept | Kept | Kept | Archival / parser debugging |

> **Note:** Locked statements (`NEEDS_PASSWORD`) temporarily retain their `_locked/` file until unlocked; once parsed in `MINIMAL` mode, the file and JSON are removed automatically while keeping all normalized transactions, holdings, card cycles, SHA-256 hash, and short password hint.

Use **Sync Mail → Storage Retention Policy → Clean Up Bloat** at any time to shrink existing databases/folders.

## 5. Backups & Maintenance

```bash
# Backup PostgreSQL (all normalized financial records + wrapped E2EE keys)
docker compose exec -T postgres pg_dump -U finvault finvault | gzip > finvault-db-$(date +%F).sql.gz

# View logs
docker compose logs -f backend worker
```

## 6. Verification Note

The Dockerfiles, `docker-compose.yml`, Nginx config, and Caddyfile were authored and reviewed against the running Spring Boot, FastAPI, and Vite production builds; Docker runtime execution itself could not be run on the macOS development host because Docker is not installed locally.
