-- FinVault Phase 0 PostgreSQL Schema (PostgreSQL 16+)
-- Run against database: finvault

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Master Passphrase Vault Config (stores key derivation salt & verification tag; master key stays in RAM only)
CREATE TABLE IF NOT EXISTS vault_config (
    id                  SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    kdf_algorithm       VARCHAR(32) NOT NULL DEFAULT 'PBKDF2WithHmacSHA256',
    kdf_iterations      INTEGER NOT NULL DEFAULT 310000,
    salt_b64            TEXT NOT NULL,
    verifier_cipher_b64 TEXT NOT NULL,
    verifier_iv_b64     TEXT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. Connected Gmail Accounts (multi-account support + backfill checkpoint)
CREATE TABLE IF NOT EXISTS gmail_accounts (
    id                      BIGSERIAL PRIMARY KEY,
    email                   VARCHAR(255) NOT NULL UNIQUE,
    encrypted_refresh_token TEXT,
    token_iv_b64            TEXT,
    last_synced_at          TIMESTAMPTZ,
    last_message_id         VARCHAR(128),
    sync_status             VARCHAR(32) NOT NULL DEFAULT 'DISCONNECTED',
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 3. Encrypted PII Secrets (DOB, PAN, full name, card numbers for PDF unlocking)
CREATE TABLE IF NOT EXISTS vault_secrets (
    id                  BIGSERIAL PRIMARY KEY,
    label               VARCHAR(128) NOT NULL UNIQUE,
    bank_name           VARCHAR(128),
    product_name        VARCHAR(128),
    encrypted_payload   TEXT NOT NULL,
    iv_b64              TEXT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 4. Statements & Consolidated PDFs (CAS, CC statements, bank statements)
CREATE TABLE IF NOT EXISTS documents (
    id                  BIGSERIAL PRIMARY KEY,
    account_id          BIGINT REFERENCES gmail_accounts(id) ON DELETE SET NULL,
    gmail_message_id    VARCHAR(128),
    bank_name           VARCHAR(128) NOT NULL,
    product_name        VARCHAR(128) NOT NULL,
    period_ym           VARCHAR(7) NOT NULL, -- YYYY_MM
    file_path_locked    TEXT,
    file_path_unlocked  TEXT,
    sha256_hash         VARCHAR(64) NOT NULL UNIQUE,
    raw_extracted_json  JSONB,
    status              VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_documents_period ON documents(bank_name, product_name, period_ym);

-- 5. Normalized Transactions (from PDFs and HTML/Text alert emails)
CREATE TABLE IF NOT EXISTS transactions (
    id              BIGSERIAL PRIMARY KEY,
    document_id     BIGINT REFERENCES documents(id) ON DELETE SET NULL,
    account_id      BIGINT REFERENCES gmail_accounts(id) ON DELETE SET NULL,
    gmail_msg_id    VARCHAR(128),
    txn_date        DATE NOT NULL,
    merchant        VARCHAR(255) NOT NULL,
    description     TEXT,
    amount          NUMERIC(14, 2) NOT NULL,
    txn_type        VARCHAR(16) NOT NULL CHECK (txn_type IN ('DEBIT', 'CREDIT')),
    category        VARCHAR(64) NOT NULL DEFAULT 'Uncategorized',
    source          VARCHAR(24) NOT NULL CHECK (source IN ('PDF', 'EMAIL_BODY', 'MANUAL')),
    raw_payload     JSONB,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_transactions_date ON transactions(txn_date DESC);
CREATE INDEX IF NOT EXISTS idx_transactions_category ON transactions(category);

-- 6. Holdings (Bank Balances, FDs, RDs, Stocks, Mutual Funds)
CREATE TABLE IF NOT EXISTS holdings (
    id              BIGSERIAL PRIMARY KEY,
    asset_type      VARCHAR(16) NOT NULL CHECK (asset_type IN ('BANK', 'FD', 'RD', 'STOCK', 'MF')),
    institution     VARCHAR(128) NOT NULL,
    name            VARCHAR(255) NOT NULL,
    account_ref     VARCHAR(64),
    current_value   NUMERIC(16, 2) NOT NULL DEFAULT 0,
    invested_value  NUMERIC(16, 2) NOT NULL DEFAULT 0,
    interest_rate   NUMERIC(6, 3),
    maturity_date   DATE,
    source          VARCHAR(24) NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('CAS_PDF', 'BANK_PDF', 'MANUAL')),
    metadata        JSONB,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_holdings_type ON holdings(asset_type);

-- 7. Credit Card Snapshots (for monthly utilization & bill tracking)
CREATE TABLE IF NOT EXISTS credit_card_cycles (
    id              BIGSERIAL PRIMARY KEY,
    document_id     BIGINT REFERENCES documents(id) ON DELETE SET NULL,
    bank_name       VARCHAR(128) NOT NULL,
    card_name       VARCHAR(128) NOT NULL,
    period_ym       VARCHAR(7) NOT NULL,
    credit_limit    NUMERIC(14, 2) NOT NULL DEFAULT 0,
    statement_due   NUMERIC(14, 2) NOT NULL DEFAULT 0,
    minimum_due     NUMERIC(14, 2) NOT NULL DEFAULT 0,
    due_date        DATE,
    utilization_pct NUMERIC(6, 2) GENERATED ALWAYS AS (
        CASE WHEN credit_limit > 0 THEN ROUND((statement_due / credit_limit) * 100.0, 2) ELSE 0 END
    ) STORED,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (bank_name, card_name, period_ym)
);
