-- FinVault V7: Direct IMAP streaming accounts, DB-only retention policy,
-- multi-user tenant isolation columns, and Budget / Gold Inventory schemas.

ALTER TABLE app_users
    ADD COLUMN IF NOT EXISTS retention_mode VARCHAR(24) NOT NULL DEFAULT 'MINIMAL'
        CHECK (retention_mode IN ('MINIMAL', 'BALANCED', 'FULL_ARCHIVE'));

CREATE TABLE IF NOT EXISTS app_settings (
    setting_key   VARCHAR(64) PRIMARY KEY,
    setting_value TEXT NOT NULL,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO app_settings (setting_key, setting_value)
VALUES ('retention_mode', 'MINIMAL')
ON CONFLICT (setting_key) DO NOTHING;

CREATE TABLE IF NOT EXISTS imap_accounts (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT REFERENCES app_users(id) ON DELETE CASCADE,
    email               VARCHAR(255) NOT NULL,
    imap_host           VARCHAR(255) NOT NULL,
    imap_port           INTEGER NOT NULL DEFAULT 993,
    folder              VARCHAR(128) NOT NULL DEFAULT 'INBOX',
    encrypted_secret    TEXT NOT NULL,
    secret_iv_b64       TEXT NOT NULL,
    uid_validity        BIGINT,
    last_uid            BIGINT NOT NULL DEFAULT 0,
    last_synced_at      TIMESTAMPTZ,
    sync_status         VARCHAR(32) NOT NULL DEFAULT 'CONNECTED',
    retention_mode      VARCHAR(24) NOT NULL DEFAULT 'MINIMAL'
        CHECK (retention_mode IN ('MINIMAL', 'BALANCED', 'FULL_ARCHIVE')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_imap_accounts_unique_user_email_folder
    ON imap_accounts (COALESCE(user_id, 0), LOWER(email), folder);

-- Tenant scoping & DB-only retention tracking columns
ALTER TABLE gmail_accounts     ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE documents          ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE documents          ADD COLUMN IF NOT EXISTS retention_state VARCHAR(24) NOT NULL DEFAULT 'ARCHIVED';
ALTER TABLE transactions       ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE holdings           ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE credit_card_cycles ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE finance_emails     ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE sync_jobs          ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;
ALTER TABLE analysis_jobs      ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES app_users(id) ON DELETE CASCADE;

ALTER TABLE documents DROP CONSTRAINT IF EXISTS documents_sha256_hash_key;
CREATE UNIQUE INDEX IF NOT EXISTS idx_documents_user_sha256
    ON documents (COALESCE(user_id, 0), sha256_hash);

ALTER TABLE credit_card_cycles DROP CONSTRAINT IF EXISTS credit_card_cycles_bank_name_card_name_period_ym_key;
CREATE UNIQUE INDEX IF NOT EXISTS idx_cc_cycles_user_bank_card_period
    ON credit_card_cycles (COALESCE(user_id, 0), bank_name, card_name, period_ym);

-- Personal Budget Tracker
CREATE TABLE IF NOT EXISTS budget_plans (
    id               BIGSERIAL PRIMARY KEY,
    user_id          BIGINT REFERENCES app_users(id) ON DELETE CASCADE,
    month_key        VARCHAR(7) NOT NULL,
    monthly_income   NUMERIC(14, 2) NOT NULL DEFAULT 0,
    needs_pct        NUMERIC(5, 2) NOT NULL DEFAULT 50,
    wants_pct        NUMERIC(5, 2) NOT NULL DEFAULT 30,
    investments_pct  NUMERIC(5, 2) NOT NULL DEFAULT 20,
    needs_spent      NUMERIC(14, 2) NOT NULL DEFAULT 0,
    wants_spent      NUMERIC(14, 2) NOT NULL DEFAULT 0,
    investments_spent NUMERIC(14, 2) NOT NULL DEFAULT 0,
    user_verified    BOOLEAN NOT NULL DEFAULT FALSE,
    source           VARCHAR(24) NOT NULL DEFAULT 'MANUAL',
    notes            TEXT,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_budget_plans_user_month
    ON budget_plans (COALESCE(user_id, 0), month_key);

CREATE TABLE IF NOT EXISTS budget_line_items (
    id                 BIGSERIAL PRIMARY KEY,
    plan_id            BIGINT NOT NULL REFERENCES budget_plans(id) ON DELETE CASCADE,
    bucket             VARCHAR(16) NOT NULL CHECK (bucket IN ('NEEDS', 'WANTS', 'INVESTMENTS')),
    item_key           VARCHAR(64) NOT NULL,
    label              VARCHAR(128) NOT NULL,
    planned_amount     NUMERIC(14, 2) NOT NULL DEFAULT 0,
    actual_amount      NUMERIC(14, 2) NOT NULL DEFAULT 0,
    paid               BOOLEAN NOT NULL DEFAULT FALSE,
    detected_from_mail BOOLEAN NOT NULL DEFAULT FALSE,
    user_verified      BOOLEAN NOT NULL DEFAULT FALSE,
    matched_txn_count  INTEGER NOT NULL DEFAULT 0,
    source_note        TEXT
);

-- Gold Inventory Tracker
CREATE TABLE IF NOT EXISTS gold_holdings (
    id                      BIGSERIAL PRIMARY KEY,
    user_id                 BIGINT REFERENCES app_users(id) ON DELETE CASCADE,
    person_name             VARCHAR(120) NOT NULL DEFAULT 'Owner',
    purchase_date           DATE NOT NULL,
    purchase_weight_grams   NUMERIC(12, 3) NOT NULL,
    purchase_price_per_gram NUMERIC(14, 2),
    purchase_location       VARCHAR(160),
    purity                  VARCHAR(16) NOT NULL DEFAULT '24K',
    gold_type               VARCHAR(64),
    transaction_type        VARCHAR(12) NOT NULL DEFAULT 'BUY' CHECK (transaction_type IN ('BUY', 'SELL')),
    item_description        TEXT,
    receipt_number          VARCHAR(128),
    seller_gstin            VARCHAR(32),
    gross_weight_grams      NUMERIC(12, 3),
    making_charges          NUMERIC(14, 2) DEFAULT 0,
    gst_amount              NUMERIC(14, 2) DEFAULT 0,
    invoice_total           NUMERIC(14, 2),
    purchase_amount         NUMERIC(14, 2),
    entry_method            VARCHAR(32) NOT NULL DEFAULT 'MANUAL',
    source                  VARCHAR(24) NOT NULL DEFAULT 'MANUAL',
    source_email_id         BIGINT,
    user_verified           BOOLEAN NOT NULL DEFAULT TRUE,
    notes                   TEXT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS gold_rate_snapshots (
    id                BIGSERIAL PRIMARY KEY,
    market_date       DATE NOT NULL DEFAULT CURRENT_DATE,
    rates_json        TEXT NOT NULL,
    source            VARCHAR(64) NOT NULL DEFAULT 'MANUAL',
    fetched_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
