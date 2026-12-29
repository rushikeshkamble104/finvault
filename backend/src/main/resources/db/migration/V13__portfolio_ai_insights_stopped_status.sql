-- FinVault V13: Allow STOPPED status on portfolio_ai_insights for manual cancellation and stale-run recovery.

ALTER TABLE portfolio_ai_insights
    DROP CONSTRAINT IF EXISTS portfolio_ai_insights_status_check;

ALTER TABLE portfolio_ai_insights
    ADD CONSTRAINT portfolio_ai_insights_status_check
    CHECK (status IN ('IDLE', 'RUNNING', 'COMPLETED', 'STOPPED', 'FAILED'));
