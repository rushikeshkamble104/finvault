-- FinVault V2: Sync jobs, deterministic category rules, and transaction deduplication

ALTER TABLE transactions
    ADD COLUMN IF NOT EXISTS dedup_hash VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS idx_transactions_dedup_hash
    ON transactions(dedup_hash)
    WHERE dedup_hash IS NOT NULL;

CREATE TABLE IF NOT EXISTS sync_jobs (
    id                  BIGSERIAL PRIMARY KEY,
    account_id          BIGINT REFERENCES gmail_accounts(id) ON DELETE CASCADE,
    sync_mode           VARCHAR(32) NOT NULL, -- FULL_5Y | INCREMENTAL | LOCAL_IMPORT
    status              VARCHAR(24) NOT NULL, -- RUNNING | COMPLETED | FAILED
    messages_scanned    INTEGER NOT NULL DEFAULT 0,
    pdfs_saved          INTEGER NOT NULL DEFAULT 0,
    emails_parsed       INTEGER NOT NULL DEFAULT 0,
    txns_inserted       INTEGER NOT NULL DEFAULT 0,
    error_message       TEXT,
    started_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at         TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS category_rules (
    id          BIGSERIAL PRIMARY KEY,
    keyword     VARCHAR(128) NOT NULL UNIQUE,
    category    VARCHAR(64) NOT NULL,
    txn_type    VARCHAR(16), -- NULL matches both DEBIT/CREDIT
    priority    INTEGER NOT NULL DEFAULT 100
);

INSERT INTO category_rules (keyword, category, txn_type, priority) VALUES
    ('SWIGGY', 'Food & Dining', 'DEBIT', 10),
    ('ZOMATO', 'Food & Dining', 'DEBIT', 10),
    ('STARBUCKS', 'Food & Dining', 'DEBIT', 20),
    ('BLINKIT', 'Groceries', 'DEBIT', 10),
    ('ZEPTO', 'Groceries', 'DEBIT', 10),
    ('BIGBASKET', 'Groceries', 'DEBIT', 10),
    ('DMART', 'Groceries', 'DEBIT', 10),
    ('UBER', 'Transport', 'DEBIT', 10),
    ('OLA', 'Transport', 'DEBIT', 10),
    ('METRO', 'Transport', 'DEBIT', 20),
    ('HPCL', 'Fuel', 'DEBIT', 15),
    ('BPCL', 'Fuel', 'DEBIT', 15),
    ('IOCL', 'Fuel', 'DEBIT', 15),
    ('AMAZON', 'Shopping', 'DEBIT', 20),
    ('FLIPKART', 'Shopping', 'DEBIT', 20),
    ('MYNTRA', 'Shopping', 'DEBIT', 20),
    ('NETFLIX', 'Subscriptions', 'DEBIT', 15),
    ('SPOTIFY', 'Subscriptions', 'DEBIT', 15),
    ('AIRTEL', 'Utilities & Telecom', 'DEBIT', 20),
    ('JIO', 'Utilities & Telecom', 'DEBIT', 20),
    ('BESCOM', 'Utilities & Telecom', 'DEBIT', 15),
    ('MSEDCL', 'Utilities & Telecom', 'DEBIT', 15),
    ('APOLLO', 'Healthcare', 'DEBIT', 20),
    ('PHARMEASY', 'Healthcare', 'DEBIT', 20),
    ('INDIGO', 'Travel', 'DEBIT', 15),
    ('MAKEMYTRIP', 'Travel', 'DEBIT', 15),
    ('SALARY', 'Salary & Income', 'CREDIT', 10),
    ('DIVIDEND', 'Investment Income', 'CREDIT', 10),
    ('INTEREST', 'Interest Income', 'CREDIT', 20),
    ('ZERODHA', 'Investments', 'DEBIT', 15),
    ('GROWW', 'Investments', 'DEBIT', 15)
ON CONFLICT (keyword) DO NOTHING;
