-- FinVault V11: Persisted background local-AI portfolio analysis & data-quality proposals

CREATE TABLE IF NOT EXISTS portfolio_ai_insights (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT UNIQUE REFERENCES app_users(id) ON DELETE CASCADE,
    status              VARCHAR(24) NOT NULL DEFAULT 'IDLE'
        CHECK (status IN ('IDLE', 'RUNNING', 'COMPLETED', 'FAILED')),
    progress_pct        INTEGER NOT NULL DEFAULT 0,
    current_step        TEXT,
    provider            VARCHAR(128),
    data_fingerprint    VARCHAR(64),
    summary_text        TEXT,
    suggestions_json    TEXT,
    anomalies_json      TEXT,
    proposed_fixes_json TEXT,
    error_message       TEXT,
    analyzed_at         TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_portfolio_ai_insights_user
    ON portfolio_ai_insights (user_id);
