-- FinVault V3: Live stage and current item tracking for Gmail sync jobs

ALTER TABLE sync_jobs
    ADD COLUMN IF NOT EXISTS current_stage VARCHAR(128),
    ADD COLUMN IF NOT EXISTS last_item VARCHAR(255);
