-- FinVault V4: Email password hints on documents & live analysis job logs

ALTER TABLE documents
    ADD COLUMN IF NOT EXISTS source_subject TEXT,
    ADD COLUMN IF NOT EXISTS password_hint TEXT;

CREATE TABLE IF NOT EXISTS analysis_jobs (
    id              BIGSERIAL PRIMARY KEY,
    status          VARCHAR(24) NOT NULL, -- RUNNING | COMPLETED | FAILED
    current_step    VARCHAR(160),
    total_files     INTEGER NOT NULL DEFAULT 0,
    processed_files INTEGER NOT NULL DEFAULT 0,
    newly_unlocked  INTEGER NOT NULL DEFAULT 0,
    still_locked    INTEGER NOT NULL DEFAULT 0,
    txns_inserted   INTEGER NOT NULL DEFAULT 0,
    logs_text       TEXT NOT NULL DEFAULT '',
    started_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at     TIMESTAMPTZ
);
