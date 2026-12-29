-- FinVault V9: Add exact item count and integer percentage (0..100) columns for live 1%-step progress
ALTER TABLE sync_jobs
    ADD COLUMN IF NOT EXISTS total_messages INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS progress_pct INTEGER NOT NULL DEFAULT 0;

ALTER TABLE analysis_jobs
    ADD COLUMN IF NOT EXISTS progress_pct INTEGER NOT NULL DEFAULT 0;
