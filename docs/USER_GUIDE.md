# FinVault Visual User Guide

This guide walks through **how FinVault works** on **Desktop (macOS & Windows)** and **Android**, using anonymized synthetic data.

## 1. Portfolio Overview

FinVault consolidates your bank balances, fixed deposits, recurring deposits, stocks, mutual funds, monthly cashflow, and financial-year (FY) credit card utilization into one private local screen.

![Desktop Portfolio Dark](images/macos-portfolio-dark.png)

* **Dark & Light Themes:** Toggle seamlessly from the sidebar (Desktop) or **Vault → Device Security & Appearance** (Android).
* **Live Health Banner:** Immediately shows whether the AES-256-GCM vault is initialized and unlocked in RAM, with one-click **Lock Vault** (`Cmd/Ctrl+L` on Desktop).

![Desktop Portfolio Light](images/macos-portfolio-light.png)

## 2. Accounts & Holdings

Manage all assets in one place—combining entries auto-extracted from CDSL/NSDL CAS and bank PDFs with manual CRUD additions.

![Desktop Holdings](images/macos-holdings-dark.png)

On Android, tap the **+** button to add a Bank Balance, FD, RD, Stock, or Mutual Fund directly on-device, or filter by asset class with scrollable chips.

![Android Holdings](images/android-holdings.png)

## 3. Trends & Multi-Dimensional Filtering

Analyze **Month-on-Month (MoM)** income vs spend, compare individual banks or credit cards side by side, inspect **Year-on-Year (YoY)** totals (up to 5 years), track credit utilization history, and search every transaction in the ledger.

![Desktop Trends](images/macos-trends-dark.png)

![Android Trends](images/android-trends.png)

## 4. Encrypted Vault, Card Stack & `.fvault` Backup

FinVault's vault encrypts your identity (Name, DOB, Mobile, PAN), credit card details, and bank overrides with **AES-256-GCM + PBKDF2-HMAC-SHA256 (600,000 iterations)**. Plaintext secrets are **never returned** in list endpoints—only masked summaries appear until you explicitly click **Show**.

![Desktop Vault Modal](images/macos-vault-modal.png)

* Click **Export .fvault** to save a zero-plaintext encrypted backup file you can import directly on Android or another PC.
* When PDF statements remain locked after analysis, the **Locked Files** modal highlights the exact email password hint and lets you add overrides without re-typing passwords every month.

## 5. Local Finance Agent

Ask natural-language questions grounded strictly in deterministic local analytics—**zero cloud API calls**.

* **Desktop:** Routes queries to loopback **Ollama** (`127.0.0.1:11434`, `temperature: 0.0`) with untrusted DB fields isolated inside `<FINANCIAL_DATA>` delimiters to resist prompt injection.
* **Android:** Runs instant deterministic offline SQLite analytics, or forwards questions to your paired Desktop Ollama instance when connected.

![Desktop Finance Agent](images/macos-agent-dark.png)

![Android Finance Agent](images/android-agent.png)

## 6. Native Android Experience

FinVault Android adapts cleanly across phones (bottom `NavigationBar`), foldables, and tablets (side `NavigationRail`), respects notches and gesture bars via edge-to-edge safe insets, blocks screenshots by default (`FLAG_SECURE`), excludes data from cloud backups, and auto-locks whenever moved to the background.

| Portfolio | Credit Card Wallet | Vault & Desktop Pairing |
| :---: | :---: | :---: |
| ![Android Portfolio](images/android-portfolio.png) | ![Android Cards](images/android-cards.png) | ![Android Vault](images/android-vault.png) |
