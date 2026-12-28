-- FinVault V10: Full diy-tools Gold Inventory & Personal Budget Tracker schema parity

-- Expand gold_holdings to match diy-tools precision & provenance columns
ALTER TABLE gold_holdings
    ALTER COLUMN person_name TYPE VARCHAR(255),
    ALTER COLUMN purchase_location TYPE VARCHAR(255),
    ALTER COLUMN gold_type TYPE VARCHAR(120),
    ALTER COLUMN purchase_weight_grams TYPE NUMERIC(12, 4),
    ALTER COLUMN gross_weight_grams TYPE NUMERIC(12, 4);

ALTER TABLE gold_holdings
    ADD COLUMN IF NOT EXISTS image_url TEXT,
    ADD COLUMN IF NOT EXISTS receipt_details_json TEXT,
    ADD COLUMN IF NOT EXISTS source_page_number INTEGER,
    ADD COLUMN IF NOT EXISTS source_line_number INTEGER,
    ADD COLUMN IF NOT EXISTS current_gold_rate NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS current_value NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS profit_loss NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS profit_loss_percentage NUMERIC(10, 2),
    ADD COLUMN IF NOT EXISTS valuation_error TEXT,
    ADD COLUMN IF NOT EXISTS profit_loss_error TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS idx_gold_receipt_identity
    ON gold_holdings (COALESCE(user_id, 0), UPPER(receipt_number), source_page_number, source_line_number)
    WHERE receipt_number IS NOT NULL AND source_page_number IS NOT NULL AND source_line_number IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_gold_holdings_user_date
    ON gold_holdings (user_id, purchase_date DESC, id DESC);

-- Expand gold_rate_snapshots to store full provider feed URL, timestamp, and raw response
ALTER TABLE gold_rate_snapshots
    ALTER COLUMN source TYPE VARCHAR(512);

ALTER TABLE gold_rate_snapshots
    ADD COLUMN IF NOT EXISTS provider_updated_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS raw_response TEXT;

UPDATE gold_rate_snapshots
SET provider_updated_at = fetched_at
WHERE provider_updated_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_gold_rate_snapshots_fetched_at
    ON gold_rate_snapshots (fetched_at DESC);

CREATE INDEX IF NOT EXISTS idx_gold_rate_snapshots_provider_updated_at
    ON gold_rate_snapshots (provider_updated_at ASC);

-- Expand budget_plans to support diy-tools "MMM yy" keys, 30/20/50 amounts, and expense line-item JSON
ALTER TABLE budget_plans
    ALTER COLUMN month_key TYPE VARCHAR(16);

ALTER TABLE budget_plans
    ADD COLUMN IF NOT EXISTS needs_amount NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS wants_amount NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS investments_amount NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS cash_balance NUMERIC(14, 2),
    ADD COLUMN IF NOT EXISTS needs_expenses_json TEXT,
    ADD COLUMN IF NOT EXISTS wants_expenses_json TEXT,
    ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
