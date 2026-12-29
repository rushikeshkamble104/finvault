# FinVault Architecture

FinVault is a **100% local-first, privacy-first personal finance & encrypted vault platform** built to run across **macOS**, **Windows**, and **Android** with zero mandatory cloud dependencies.

## High-Level System Architecture

```mermaid
flowchart TB
    subgraph Clients["Cross-Platform Clients"]
        WEB["Web Browser (Nginx SPA + Cookie Session)"]
        MAC["macOS Desktop App (Electron + React)"]
        WIN["Windows Desktop App (Electron + React)"]
        AND["Android App (Native Kotlin + Jetpack Compose)"]
    end

    subgraph ServerOrLocal["Core Stack (Local Loopback OR Self-Hosted Server)"]
        API["Spring Boot Backend (:8085, -Xmx512m)"]
        WRK["Python Streaming IMAP, PDF & Mailbox Worker (:8001)"]
        VLT["Standalone Vault Microservice (:8002)"]
        PG["PostgreSQL 16+ (Tenant-Isolated, DB-Only Retention)"]
        OLL["Ollama Local LLM (:11434)"]
    end

    subgraph MobileStore["Android On-Device Store"]
        SQL["Local SQLite + AES-256-GCM Secrets"]
        SAF["Encrypted .fvault Backup (SAF)"]
    end

    WEB -->|"HttpOnly Cookie / TLS"| API
    MAC -->|"X-FinVault-Token / Server URL"| API
    WIN -->|"X-FinVault-Token / Server URL"| API
    API --> PG
    API -->|"X-FinVault-Token"| WRK
    API -->|"X-FinVault-Token"| VLT
    API -->|"Loopback Only"| OLL

    AND --> SQL
    AND <-->|"Zero-Plaintext .fvault-v1"| SAF
    VLT -.->|"Export/Import .fvault-v1"| SAF
    AND -.->|"Optional Paired Sync (HTTPS LAN / ADB)"| API
```

## Components & Responsibilities

| Component | Path | Tech Stack | Port / Storage | Purpose |
| --- | --- | --- | --- | --- |
| **Web Frontend** | `frontend/` | React 18, TypeScript, Tailwind CSS, Recharts | `:5173` (dev) / `desktop/renderer` (prod) | Unified dashboard: Portfolio, Accounts & Holdings, Trends, Finance Agent, Vault & Sync modals |
| **Desktop App (macOS & Windows)** | `desktop/` | Electron 35, hardened preload IPC, `electron-builder` | `.app`/`.dmg` (macOS), `.exe` NSIS/portable (Windows) | Auto-supervises local services with ephemeral tokens, OS lock-screen auto-lock, native file pickers |
| **Android App** | `android/` | Kotlin, Jetpack Compose, Material 3, SQLite | On-device APK (`minSdk 26`, `targetSdk 37`) | Standalone offline finance tracker & encrypted vault + optional paired desktop sync |
| **Core Backend** | `backend/` | Java 21+, Spring Boot 3.5, Flyway, PostgreSQL | `127.0.0.1:8085` (or internal `:8085`) | Multi-user auth (password/PIN/sessions), tenant-scoped analytics, `/api/v1/vault` E2EE store, retention cleanup, direct IMAP orchestration, optional Gmail OAuth2+PKCE, Ollama routing |
| **PDF, IMAP & Mailbox Worker** | `worker/` | Python, FastAPI, stdlib `imaplib`/`ssl`, `pikepdf`, `pdfplumber`, `PyMuPDF` | `127.0.0.1:8001` (or internal `:8001`) | Read-only streaming IMAP (`EXAMINE`, header-first screening, SSRF protection), sandboxed PDF unlocking/extraction, and optional MailCraft/`.mbox`/`.eml` parsing |
| **Vault Microservice** | `vault-service/` | Python, FastAPI, `cryptography`, SQLite | `127.0.0.1:8002` (`~/.personal-vault/vault.db`) | Standalone AES-256-GCM + PBKDF2-HMAC-SHA256 PII & credential vault (`0600` permissions) |

## End-to-End Statement & Email Pipeline

```mermaid
sequenceDiagram
    participant U as User
    participant D as Desktop / Web UI
    participant B as Spring Boot (:8085)
    participant W as Python Worker (:8001)
    participant V as Vault Service (:8002)
    participant DB as PostgreSQL

    U->>D: Unlock Vault (Master Passphrase)
    D->>B: POST /api/vault/unlock (X-FinVault-Token)
    B->>V: POST /api/vault/unlock (X-FinVault-Token)
    V-->>B: Key derived in RAM (PBKDF2 600k)

    U->>D: Sync Gmail (OAuth2 PKCE) or Local Mailbox (.mailcraft/.mbox/.eml)
    D->>B: POST /api/local-mail/import
    B->>W: POST /mailbox/extract (allowlisted roots)
    W-->>B: Filtered finance emails + PDF attachments
    B->>V: Fetch password candidates (in RAM)
    B->>W: POST /pdf/unlock-and-extract (vault root confined)
    W-->>B: Decrypted PDF text + tables + SHA-256
    B->>DB: Atomic transaction: store normalized txns, holdings, CC cycles
```

## Interoperable `.fvault-v1` Encrypted Backup Format

Both the Desktop stack (`vault-service` / `backend`) and the native Android app share the exact same **zero-plaintext** JSON container for offline cross-device vault transfer:

```json
{
  "format": "fvault-v1",
  "kdf_algorithm": "PBKDF2WithHmacSHA256",
  "kdf_iterations": 600000,
  "salt_b64": "<16+ random bytes base64>",
  "verifier_cipher_b64": "<AES-256-GCM ciphertext of FINVAULT_VERIFIED_V1>",
  "verifier_iv_b64": "<12-byte GCM IV base64>",
  "secrets": [
    {
      "label": "PERSONAL_IDENTITY",
      "bank_name": "ALL",
      "product_name": "IDENTITY",
      "encrypted_payload": "<AES-256-GCM ciphertext base64>",
      "iv_b64": "<12-byte GCM IV base64>"
    }
  ]
}
```

* Because every secret remains encrypted under the master passphrase key, `.fvault` files contain **no plaintext PII, card numbers, PAN, or refresh tokens**.
* All implementations validate `kdf_algorithm == "PBKDF2WithHmacSHA256"`, `100,000 <= kdf_iterations <= 2,000,000`, `len(salt) >= 16`, and `len(iv) == 12` to prevent downgrade or malformed-header attacks.

---

## v2.0 Single-Binary Roadmap (Rust / Tauri + Embedded SQLite)

Today FinVault Desktop bundles the Spring Boot backend JAR, Python PDF/Vault workers, and React UI inside an Electron shell with a built-in **First-Run Setup & Requirements Wizard** (`desktop/setup.js`) so users can install missing runtimes (Java 21, PostgreSQL 16, Python 3.11, Ollama) with guided prompts or manual links.

To eliminate external runtime prerequisites completely for global macOS and Windows users, the recommended next architectural milestone is:
1. **Desktop Shell:** Move Electron (~110 MB) to **Tauri 2 (Rust)** (~15 MB installer) keeping the exact same React/TypeScript frontend.
2. **Database:** Migrate single-user desktop storage from external PostgreSQL to **embedded SQLite (WAL + SQLCipher)** so zero DB server installation is required.
3. **Sync & Vault Core:** Share one Rust crate for AES-256-GCM vault encryption, `finvault-sync-v1` Wi-Fi/BLE transport, and Android/iOS FFI bindings while keeping Python only for specialized PDF/OCR extraction (or bundled via PyInstaller/Nuitka sidecar).
4. **Cross-Platform Packaging & Testing:** Use Playwright E2E + `node --test` + JUnit/pytest today, and add reproducible native bundles (e.g., `rattler-build` / conda-forge or Cargo workspaces) when adopting the Rust core.
