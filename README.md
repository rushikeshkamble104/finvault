# FinVault — 100% Local Personal Finance & Encrypted Vault

A privacy-first personal finance hub for **macOS**, **Windows**, **Android**, and **Web Browsers** — run **100% locally** on your laptop or deploy **one self-hosted server** (Docker Compose + HTTPS) shared across every device with **username/password/PIN auth** and **DB-only zero-bloat storage**.

## What FinVault Solves

Managing finances across Indian banks, credit cards, fixed deposits, mutual funds, gold holdings, and brokerage accounts usually forces a bad choice: manually maintain brittle spreadsheets or hand bank statements, email credentials, and PAN/DOB details to cloud aggregators.

FinVault solves this completely locally:

1. **Automated Statement Unlocking Without Exposing PII:** Encrypts your identity, PAN, DOB, mobile numbers, card suffixes, and bank credentials locally using **AES-256-GCM + PBKDF2-HMAC-SHA256 (600,000 iterations)**. Derives bank-specific PDF password permutations strictly in RAM.
2. **OS-Aware MailCraft Backend Bridge (Passwordless Sign-In, Zero Bloat):**
   * Auto-detects **macOS** (`arm64`/`x64`), **Windows** (`x64`/`arm64`/`x86`), and **Linux** (`x86_64`/`aarch64`) plus headless server status (`DISPLAY`/`WAYLAND_DISPLAY`).
   * Downloads and installs the official **`UCSLabs/mailcraft`** release **only on explicit user click**, enforcing an HTTPS GitHub host allowlist, **SHA-256 verification against `SHA256SUMS.txt`**, and Zip-Slip / path-traversal checks.
   * Users sign in directly inside MailCraft (zero email passwords shared with FinVault, zero per-user Google Cloud setup). FinVault streams `mailbox.mailcraft` in the background, saves extracted records to PostgreSQL, and cleans up temporary PDFs/JSON under default **`MINIMAL` (DB-Only)** retention.
   * Also supports offline **PDF Statement**, **`.mailcraft`**, **`.mbox`**, and **`.eml`** imports, plus optional server-side **`gmail.readonly`** OAuth2 (`FINVAULT_GMAIL_CLIENT_ID` / `FINVAULT_GMAIL_CLIENT_SECRET`) for headless Ubuntu servers.
3. **Multi-User Auth, PIN Quick-Unlock & Per-User E2EE Vault:** Supports username + password (`PBKDF2-HMAC-SHA256`, 600k iterations), optional 4–8 digit PIN with 5-attempt lockout, rotating opaque SHA-256 session tokens, tenant-isolated SQL rows, and per-user WebCrypto wrapped DEKs (`/api/v1/vault/key` & `/api/v1/vault/{recordType}`).
4. **Budget Tracker, Gold Inventory & Reports:** Built-in 50/30/20 monthly budget tracker, physical/digital gold holdings tracker with live rate snapshots, and Excel/report import-export.
5. **Cross-Platform Ownership:**
   * **Web Browser (`frontend/` via Nginx + Caddy HTTPS):** Works from any laptop/tablet/phone via same-origin `HttpOnly; SameSite=Strict; Secure` session cookies.
   * **macOS Desktop App (`desktop/`):** Hardened Electron `.app` / `.dmg` / `.zip` with automatic local service supervision **or** remote `FINVAULT_SERVER_URL` mode, OS sleep/lock-screen auto-lock, and native Finder pickers.
   * **Windows Desktop App (`desktop/`):** Matching Electron NSIS `.exe` installer & portable build with cross-platform PowerShell scripts and tree-safe process shutdown.
   * **Android App (`android/`):** Native **Kotlin + Jetpack Compose (Material 3)** app with standalone offline SQLite mode, **Server Account mode** (HTTPS enforced for non-loopback URLs, username/password/PIN + rotating Bearer tokens), `FLAG_SECURE` screenshot blocking, backup exclusion, `.fvault` encrypted transfer, and paired Desktop sync.
6. **Deterministic Analytics + Strictly Local AI:** Exact PostgreSQL / SQLite math powers Net Worth, Asset Allocation, MoM/YoY Cashflow, FY Credit Utilization, and Category Trends. Optional local **Ollama** (`127.0.0.1:11434`) answers natural-language questions grounded strictly in your local summaries (with offline deterministic Q&A on Android).

## Snapshots (Anonymized / Clean State)

### Mail Sync (OS-Aware MailCraft Backend Bridge)

| Mail Sync — MailCraft Detection, Verified Install & DB-Only Sync |
| :---: |
| ![FinVault Mail Sync MailCraft Bridge](docs/images/macos-mail-sync-mailcraft.png) |

### macOS & Windows Desktop App

| Portfolio (Dark) | Accounts & Holdings |
| :---: | :---: |
| ![FinVault Desktop Portfolio Dark](docs/images/macos-portfolio-dark.png) | ![FinVault Desktop Holdings](docs/images/macos-holdings-dark.png) |

| Trends & Bank/Card Filters | Finance Agent (Local Ollama) |
| :---: | :---: |
| ![FinVault Desktop Trends](docs/images/macos-trends-dark.png) | ![FinVault Desktop Agent](docs/images/macos-agent-dark.png) |

| Portfolio (Light Mode) | Encrypted Vault & Card Stack |
| :---: | :---: |
| ![FinVault Desktop Portfolio Light](docs/images/macos-portfolio-light.png) | ![FinVault Desktop Vault Modal](docs/images/macos-vault-modal.png) |

### Native Android App (Kotlin + Jetpack Compose)

| Portfolio | Credit Card Wallet | Holdings | Trends | Agent | Vault & Pairing |
| :---: | :---: | :---: | :---: | :---: | :---: |
| ![Android Portfolio](docs/images/android-portfolio.png) | ![Android Cards](docs/images/android-cards.png) | ![Android Holdings](docs/images/android-holdings.png) | ![Android Trends](docs/images/android-trends.png) | ![Android Agent](docs/images/android-agent.png) | ![Android Vault](docs/images/android-vault.png) |

## Device Modes: Local vs Self-Hosted Server

| Platform | Local Mode | Server URL Mode | Mail Sign-In |
| --- | --- | --- | --- |
| **macOS Desktop** | Auto-starts local backend/worker/vault | `FINVAULT_SERVER_URL` | **Sign in with MailCraft** (native app + optional `mailcraft-cli`) or PDF/`.mailcraft` |
| **Windows Desktop** | Auto-starts local backend/worker/vault | `FINVAULT_SERVER_URL` | **Sign in with MailCraft** (verified portable zip) or PDF/`.mailcraft` |
| **Linux Desktop** | Local Docker or CLI stack | Browser / server URL | **Sign in with MailCraft** (requires `gnome-keyring`, `dbus-x11`, `libsecret-tools`) |
| **Headless Linux Server** | Docker Compose + Caddy HTTPS | Primary server | Upload/import `.mailcraft`/`.mbox`/`.eml`/PDF, or configure one-time server `FINVAULT_GMAIL_CLIENT_ID` (`gmail.readonly`) |
| **Android App** | Offline SQLite + `.fvault` backup | HTTPS URL + username/password/PIN | Syncs from your FinVault server |

> **Why headless Linux servers don't launch MailCraft GUI:** MailCraft's native Google/Microsoft sign-in opens a browser window on the same machine and captures the callback on `127.0.0.1:<port>`, and on Linux requires a Secret Service keyring. FinVault automatically detects headless Linux, disables the GUI launch button, displays the missing `apt` keyring packages if needed, and keeps archive/PDF imports working.

## Server Hardware Requirements (Measured)

Measured locally on macOS and on an Ubuntu 24.04.3 LTS (`x86_64`, 2 vCPU, `956 MiB` RAM, `8 GiB` swap) test VM:

| Service | Measured Idle / Boot RAM | Notes |
| --- | --- | --- |
| `backend` (Java 21 Spring Boot, `-Xmx224m`) | ~110–134 MiB | CPU bursts during cold startup |
| `worker` (Python FastAPI + PDF/MailCraft) | ~27–65 MiB | Spikes briefly during large PDF parsing |
| `vault-service` (Python FastAPI + crypto) | ~22–26 MiB | Lightweight AES-256-GCM service |
| `postgres:16-alpine` | ~40–60 MiB active | Tuned (`shared_buffers=32MB`, `max_connections=20`) |
| `web` (Nginx static `dist/`) | ~3 MiB | Proxies `/api/` to `backend:8085` |
| **Total FinVault stack** | **~210–300 MiB idle** | Without Ollama |

| Deployment Profile | Minimum | Recommended |
| --- | --- | --- |
| **FinVault standalone (no other apps, no Ollama)** | 1 vCPU, 1 GB RAM + 2 GB swap (pre-built images) | 2 vCPUs, 2 GB RAM, 20 GB disk |
| **FinVault alongside other apps** | 2 vCPUs, 2 GB RAM | 2–4 vCPUs, 4 GB RAM, 30 GB disk |
| **With local Ollama (`qwen2.5-coder:3b`)** | 4 vCPUs, 6 GB RAM | 4+ vCPUs, 8 GB+ RAM |

## Release Notes — `v0.2.0`

* **MailCraft OS-Aware Backend Bridge (`worker/app/mailcraft_bridge.py`, `MailCraftController.java`, `SyncPage.tsx`):** Replaced complex Direct Email Sync / IMAP / OAuth Client ID forms with auto-detect + SHA-256-verified MailCraft installation (`macOS`, `Windows`, `Linux`), headless Linux detection, safe `shell=False` launcher, and 1-click DB sync.
* **DB-Only Retention (`MINIMAL` Mode):** Wired user retention policy across Google OAuth sync (`GmailSyncService`), local mailbox sync, and statement ingestion so raw email bodies and extracted PDFs/JSON are removed immediately after saving records to PostgreSQL.
* **Security Hardening:** Auth filter + HttpOnly cookie / rotating Bearer sessions, HTML-escaped + CSP-protected OAuth callbacks (`default-src 'none'; style-src 'unsafe-inline'`, `X-Content-Type-Options: nosniff`), HTTPS host allowlist + Zip-Slip protection in MailCraft installer, `ServerSecretCipher` (AES-256-GCM), Flyway migrations `V6`–`V8` (kept intact for schema upgrade compatibility).
* **Cross-Platform Expansion:** Complete Electron desktop wrapper (`desktop/`), native Android Kotlin/Compose app (`android/`), Docker Compose + Nginx + Caddy HTTPS deployment stack (`docker-compose.yml`, `deploy/`), Budget Tracker, Gold Inventory, and Reports modules.
* **Verified Test Suite:**
  * Backend: `./backend/mvnw -f backend/pom.xml test package` — 14/14 JUnit tests passed.
  * Python worker & vault-service: 5/5 suites passed (`test_mailcraft_bridge.py`, `test_imap_service.py`, `test_mailbox_service.py`, `test_pdf_service.py`, `test_vault_engine.py`).
  * Frontend: `npm --prefix frontend run build` (`tsc -b && vite build`) succeeded with 0 errors.
  * Android & Desktop CI workflows configured in `.github/workflows/ci.yml` (triggered on `main`, `feature/mailcraft-integration`, and `v*` tags).

## Documentation

* **[Server Deployment Guide](docs/SERVER_DEPLOY.md)** — Self-hosted Docker Compose + Caddy HTTPS server for macOS, Windows, Android, and Web Browsers.
* **[Setup Guide](docs/SETUP.md)** — macOS, Windows, Android, Desktop packaging, PostgreSQL, Ollama, and optional Gmail OAuth2 setup.
* **[Visual User Guide](docs/USER_GUIDE.md)** — End-to-end walkthrough of how FinVault works across devices.
* **[Architecture](docs/ARCHITECTURE.md)** — System diagrams, data pipeline, and interoperable `.fvault-v1` backup spec.
* **[Security Details & Audit Log](docs/SECURITY.md)** — Threat model, cryptography specs, complete v0.2.0 security & code review findings and fixes.
* **[Cross-Device Support Matrix](docs/DEVICE_SUPPORT.md)** — macOS, Windows, Android, and responsive web compatibility & troubleshooting.
* **[Standalone Vault Microservice](vault-service/README.md)** — Independent AES-256-GCM local vault API (`127.0.0.1:8002`).

## Quick Commands

```bash
# 1. Start local backend stack (CLI mode)
./scripts/start-worker.sh
./vault-service/scripts/start-vault.sh
./scripts/start-backend.sh
npm --prefix frontend run dev

# 2. Build Desktop App (macOS .app/.dmg / Windows .exe)
./desktop/scripts/build-macos.sh       # macOS
# Windows: .\desktop\scripts\build-windows.ps1

# 3. Build & Test Native Android App
./android/gradlew -p android testDebugUnitTest assembleDebug

# 4. Self-Hosted Server Deployment (Docker Compose + Auto HTTPS)
cp .env.example .env   # generate strong random secrets first
docker compose --profile tls up -d --build
```
