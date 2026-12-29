-- V15: Enforce DB-level deduplication for statement holdings and accelerate cross-source transaction dedup checks.

CREATE UNIQUE INDEX IF NOT EXISTS idx_holdings_user_source_key
    ON holdings (
        COALESCE(user_id, 0),
        asset_type,
        UPPER(TRIM(institution)),
        COALESCE(NULLIF(TRIM(account_ref), ''), UPPER(TRIM(name))),
        source
    )
    WHERE source IN ('CAS_PDF', 'BANK_PDF');

CREATE INDEX IF NOT EXISTS idx_transactions_cross_src_lookup
    ON transactions (COALESCE(user_id, 0), txn_date, amount, txn_type, source);
