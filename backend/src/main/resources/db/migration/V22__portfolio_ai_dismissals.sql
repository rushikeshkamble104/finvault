CREATE TABLE IF NOT EXISTS portfolio_ai_dismissals (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    item_key   VARCHAR(180) NOT NULL,
    item_kind  VARCHAR(24) NOT NULL CHECK (item_kind IN ('ANOMALY', 'SUGGESTION')),
    title      TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, item_key)
);

CREATE INDEX IF NOT EXISTS idx_portfolio_ai_dismissals_user
    ON portfolio_ai_dismissals (user_id, created_at DESC);
