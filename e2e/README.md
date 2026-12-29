# FinVault Playwright E2E Automation

End-to-end automated test suite covering API security guards, authentication flows, Portfolio **Quick AI Edit + Undo**, **Background AI Audit + Stop**, **Data Quality Review** deep-links, **Trends & Ledger** sorting/filtering, **Budget Tracker**, **Gold Inventory**, **Vault Card Wallet**, **Settings / Delete Account** safety guards, **Royal Maroon & Gold** theming, and multi-viewport overflow checks.

## Prerequisites
- Running stack: `postgres`, `vault-service` (`:8002`), `worker` (`:8001`), `backend` (`:8085`), `frontend` (`:5173`).
- Local Google Chrome installed (default `channel: 'chrome'`). In CI or Linux without Chrome, set `PLAYWRIGHT_CHANNEL=""` after `npx playwright install chromium`.

## Run
```bash
cd e2e
npm install

# Security headers & 401/auth-gate checks (no credentials required)
npm run test:security
npm run test:auth

# Full suite including authenticated financial & vault UI checks
FINVAULT_TEST_EMAIL="you@example.com" \
FINVAULT_TEST_PIN="1234" \
npm test

# Optional: also verify unlocked Vault Card Wallet modal & controls
FINVAULT_VAULT_PASSPHRASE="..." npm test

# Open HTML report
npm run report
```

> **Safety guarantees:** The suite never deletes any account, never saves dummy cards into your real Vault, and always clicks **Undo** after testing live Quick AI Edit updates. Never commit credentials to this repository.
