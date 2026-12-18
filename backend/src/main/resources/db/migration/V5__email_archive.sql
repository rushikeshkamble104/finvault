-- FinVault V5: Local archive of finance-related emails (banks, credit cards, bills)

CREATE TABLE IF NOT EXISTS finance_emails (
    id               BIGSERIAL PRIMARY KEY,
    account_id       BIGINT REFERENCES gmail_accounts(id) ON DELETE SET NULL,
    gmail_message_id VARCHAR(128) NOT NULL UNIQUE,
    sender           TEXT,
    subject          TEXT,
    body_text        TEXT,
    received_at      TIMESTAMPTZ,
    bank_name        VARCHAR(128),
    category         VARCHAR(64),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_finance_emails_bank ON finance_emails(bank_name);
