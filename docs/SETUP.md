# FinVault Setup Guide (Windows & macOS)

## 1. Native PostgreSQL 16+ Setup (No Docker)

### Windows
1. Install PostgreSQL natively via winget (or the official EDB installer):
   ```powershell
   winget install PostgreSQL.PostgreSQL.16
   ```
2. Add `C:\Program Files\PostgreSQL\16\bin` to your User `PATH`.
3. Create the database and user:
   ```powershell
   psql -U postgres -c "CREATE USER finvault WITH PASSWORD 'finvault_local';"
   psql -U postgres -c "CREATE DATABASE finvault OWNER finvault;"
   ```

### macOS
```bash
brew install postgresql@16
brew services start postgresql@16
psql postgres -c "CREATE USER finvault WITH PASSWORD 'finvault_local';"
psql postgres -c "CREATE DATABASE finvault OWNER finvault;"
```

Flyway in Spring Boot automatically applies `V1__init.sql` on first startup. You can also inspect [db/schema.sql](../db/schema.sql).

---

## 2. Local Ollama Setup (8 GB RAM, CPU-Only, Strictly Local)

1. Bind Ollama strictly to loopback so nothing on your LAN can reach it:
   - **Windows (PowerShell):**
     ```powershell
     [Environment]::SetEnvironmentVariable("OLLAMA_HOST", "127.0.0.1:11434", "User")
     [Environment]::SetEnvironmentVariable("OLLAMA_KEEP_ALIVE", "2m", "User")
     ```
     Restart Ollama from the system tray after setting these.
   - **macOS:**
     ```bash
     launchctl setenv OLLAMA_HOST "127.0.0.1:11434"
     launchctl setenv OLLAMA_KEEP_ALIVE "2m"
     ```
2. Pull the lightweight model recommended for 8 GB RAM (~1.1 GB):
   ```bash
   ollama pull qwen2.5:1.5b
   ```
   *(If you already have `qwen2.5-coder:3b`, you can override `FINVAULT_OLLAMA_MODEL=qwen2.5-coder:3b` before starting the backend.)*

---

## 3. Free Google Cloud Gmail OAuth2 Setup

1. Open [Google Cloud Console](https://console.cloud.google.com/) and create a free project (e.g., `FinVault-Local`) — **no billing account or credit card is needed**.
2. Go to **APIs & Services -> Library**, search for **Gmail API**, and click **Enable**.
3. Go to **Google Auth Platform / OAuth consent screen**:
   - Choose **External**, keep publishing status as **Testing**.
   - Add only the read-only scope: `https://www.googleapis.com/auth/gmail.readonly`.
   - Under **Test users**, add every Gmail address you plan to connect.
4. Go to **Clients -> Create Client**:
   - Application type: **Web application** (or Desktop app).
   - Authorized redirect URI: `http://localhost:8085/api/gmail/oauth/callback`.
5. Save the Client ID and Client Secret in your local environment variables (`FINVAULT_GMAIL_CLIENT_ID` and `FINVAULT_GMAIL_CLIENT_SECRET`) — never commit them to git.

> **Testing-mode note:** Google expires unverified Testing-mode refresh tokens after 7 days. Because FinVault uses on-demand / weekly / monthly syncs, simply click **Reconnect** when you trigger a sync.

---

## 4. Storage Directory (Cross-Platform)

Unlocked PDFs and statement folders are stored deterministically under:
- **Windows:** `C:\Users\<you>\finance-vault\<Bank_Name>\<Product_Name>\<YYYY_MM>\`
- **macOS:** `/Users/<you>/finance-vault/<Bank_Name>/<Product_Name>/<YYYY_MM>/`

Both Java (`Path.of(user.home, "finance-vault")`) and Python (`Path.home() / "finance-vault"`) resolve this identically.
