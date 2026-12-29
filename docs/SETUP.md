# FinVault Setup Guide (macOS, Windows & Android)

## 1. Prerequisites

| Platform | Required Tools |
| --- | --- |
| **macOS** | macOS 13+, PostgreSQL 16+ (`brew install postgresql@16` or Postgres.app), JDK 21+ (or Android Studio JBR), Python 3.9+, Node.js 20+ |
| **Windows 10/11** | PostgreSQL 16+ (`winget install PostgreSQL.PostgreSQL.16`), JDK 21+, Python 3.10+, Node.js 20+ |
| **Android** | Android Studio (for emulator/development) or Android 8.0+ (API 26–37) phone/tablet to install the APK |

> **Local mode requires no Docker.** Every service binds strictly to `127.0.0.1`. For multi-device server hosting with HTTPS, see [docs/SERVER_DEPLOY.md](SERVER_DEPLOY.md).

---

## 2. Native PostgreSQL 16+ Setup

### macOS
```bash
brew install postgresql@16
brew services start postgresql@16
psql postgres -c "CREATE USER finvault WITH PASSWORD 'finvault_local';"
psql postgres -c "CREATE DATABASE finvault OWNER finvault;"
```

### Windows (PowerShell)
```powershell
winget install PostgreSQL.PostgreSQL.16
# Add C:\Program Files\PostgreSQL\16\bin to your User PATH, then:
psql -U postgres -c "CREATE USER finvault WITH PASSWORD 'finvault_local';"
psql -U postgres -c "CREATE DATABASE finvault OWNER finvault;"
```

Flyway in Spring Boot automatically applies migrations `V1__init.sql` through `V6__multi_user_imap_and_retention.sql` on first startup. You can inspect the baseline schema in [db/schema.sql](../db/schema.sql).

Configure DB credentials via environment variables if not using the defaults:
```bash
export FINVAULT_DB_URL=jdbc:postgresql://127.0.0.1:5432/finvault
export FINVAULT_DB_USER=finvault
export FINVAULT_DB_PASSWORD=finvault_local
```

---

## 3. Inter-Service Security Tokens (Recommended)

When running services manually from the CLI, set random shared tokens so no other local process or website can access your localhost APIs (the Electron Desktop app generates these automatically per launch):

```bash
export FINVAULT_API_TOKEN="$(python3 -c 'import secrets; print(secrets.token_hex(32))')"
export FINVAULT_WORKER_TOKEN="$(python3 -c 'import secrets; print(secrets.token_hex(32))')"
export FINVAULT_VAULT_TOKEN="$(python3 -c 'import secrets; print(secrets.token_hex(32))')"
```

---

## 4. Running on macOS & Windows

### Option A — Packaged Desktop App (Recommended)

* **macOS:**
  ```bash
  ./desktop/scripts/build-macos.sh
  open desktop/release/mac-arm64/FinVault.app
  ```
  *(For unsigned local builds, run `xattr -dr com.apple.quarantine desktop/release/mac-arm64/FinVault.app` once if Gatekeeper prompts.)*

* **Windows (PowerShell):**
  ```powershell
  .\desktop\scripts\build-windows.ps1
  # Launches NSIS installer / portable .exe from desktop\release\
  ```

The Desktop app automatically:
1. Bundles the compiled backend JAR, `worker`, `vault-service`, and setup docs inside the app package.
2. Remembers your last open page, theme, and window size/position across restarts, with an optional **Launch FinVault at Login** toggle in **Settings → General & Security**.
3. Runs a built-in **First-Run Setup Check** if Java 21+, PostgreSQL 16+, or Python are missing — offering one-click guided installation (with explicit confirmation prompt) or direct setup links before starting FinVault.
4. Generates ephemeral `X-FinVault-Token` secrets per session and starts local services (`:8002`, `:8001`, `:8085`) automatically.
5. Lets you **Enable / Disable Mobile Sync** (`finvault-sync-v1`, AES-256-GCM over Wi-Fi port `8086`) right inside **Settings → General & Security** — turning it off immediately closes the sync port.
6. Locks the vault on OS sleep, screen lock, or `Cmd/Ctrl+L`.
7. Provides native Finder/Explorer pickers for MailCraft/MBOX/PDF imports and `.fvault` backups.

> **macOS Gatekeeper:** For unsigned local/GitHub builds, run `xattr -dr com.apple.quarantine /Applications/FinVault.app` once if macOS reports the app is damaged or from an unidentified developer.

### Option B — CLI Dev Mode

```bash
# Terminal 1 — Standalone Vault Microservice (127.0.0.1:8002)
./vault-service/scripts/start-vault.sh

# Terminal 2 — PDF & Mailbox Worker (127.0.0.1:8001)
./scripts/start-worker.sh

# Terminal 3 — Spring Boot Backend (127.0.0.1:8085, -Xmx512m)
./scripts/start-backend.sh

# Terminal 4 — React + Vite Dashboard (127.0.0.1:5173)
npm --prefix frontend ci
npm --prefix frontend run dev
```

*(On Windows, use the matching `.ps1` scripts under `scripts\` and `vault-service\scripts\`.)*

---

## 5. Android App Setup & Emulator Testing

```bash
# Run JVM unit tests & build debug APK
./android/gradlew -p android testDebugUnitTest assembleDebug

# Install & launch on connected phone or running Android Emulator
adb install -r android/app/build/outputs/apk/debug/finvault.apk
adb shell am start -n com.finvault.mobile/.MainActivity
```

* **Standalone Mode (Default):** Works immediately with zero PC or internet required.
* **Encrypted Wi-Fi Sync (`finvault-sync-v1`):** Enable **Mobile Device Sync** in Desktop **Settings → General & Security**, click **Generate 6-Digit Pairing Code**, then open Android **Offline → Vault → Pair With Mac (Wi-Fi)** and enter the shown IP, port (`8086`), and code. All snapshots transfer encrypted with AES-256-GCM and save locally in SQLite (no plaintext HTTP exposure).
* **Offline `.fvault` Backup:** On Desktop, open **Vault → Export .fvault**. Copy the encrypted file to Android and import via **Vault → Import .fvault Backup**.

---

## 6. Local Ollama Setup (8 GB RAM, Strictly Local)

Bind Ollama strictly to loopback so nothing on your LAN can reach it:

* **macOS:**
  ```bash
  launchctl setenv OLLAMA_HOST "127.0.0.1:11434"
  launchctl setenv OLLAMA_KEEP_ALIVE "2m"
  ```
* **Windows (PowerShell):**
  ```powershell
  [Environment]::SetEnvironmentVariable("OLLAMA_HOST", "127.0.0.1:11434", "User")
  [Environment]::SetEnvironmentVariable("OLLAMA_KEEP_ALIVE", "2m", "User")
  ```
Pull a lightweight model (~1.1 GB):
```bash
ollama pull qwen2.5:1.5b
# Optional override: export FINVAULT_OLLAMA_MODEL=qwen2.5-coder:3b
```

---

## 7. Free Google Cloud Gmail OAuth2 Setup (Optional)

1. Open [Google Cloud Console](https://console.cloud.google.com/) and create a free project (`FinVault-Local`).
2. Enable **Gmail API** under **APIs & Services → Library**.
3. Configure **OAuth consent screen**: External, Testing mode, add read-only scope `https://www.googleapis.com/auth/gmail.readonly`, and add your Gmail address as a Test user.
4. Create an OAuth Client (**Web application** or **Desktop app**) with redirect URI `http://localhost:8085/api/gmail/oauth/callback`.
5. Export `FINVAULT_GMAIL_CLIENT_ID` and `FINVAULT_GMAIL_CLIENT_SECRET` locally — never commit them to git.

> FinVault automatically uses **PKCE (S256)** and a `SecureRandom` `state` token during the OAuth2 handshake, and encrypts the resulting refresh token inside the AES-256-GCM vault.

---

## 8. Cross-Platform Storage Layout

Unlocked PDFs and staging files are isolated under owner-only permissions (`0700` on POSIX):
* **macOS:** `/Users/<you>/finance-vault/<Bank_Name>/<Product_Name>/<YYYY_MM>/`
* **Windows:** `C:\Users\<you>\finance-vault\<Bank_Name>\<Product_Name>\<YYYY_MM>\`
* **Vault SQLite DB:** `~/.personal-vault/vault.db` (`0600` on POSIX)

Override storage roots anytime with `FINVAULT_STORAGE_ROOT`, `VAULT_DB_PATH`, or `FINVAULT_ALLOWED_MAILBOX_ROOTS`.
