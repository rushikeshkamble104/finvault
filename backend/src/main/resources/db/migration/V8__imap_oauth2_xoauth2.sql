-- FinVault V8: Support passwordless OAuth2 (IMAP XOAUTH2) in Direct Email Sync
-- Mirrors MailCraft's RFC 8252 / RFC 7636 browser sign-in + refresh token model:
-- access tokens stay in memory only; only encrypted refresh tokens are persisted.

ALTER TABLE imap_accounts
    ADD COLUMN IF NOT EXISTS auth_method VARCHAR(24) NOT NULL DEFAULT 'APP_PASSWORD';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_imap_accounts_auth_method'
    ) THEN
        ALTER TABLE imap_accounts
            ADD CONSTRAINT chk_imap_accounts_auth_method
            CHECK (auth_method IN ('APP_PASSWORD', 'XOAUTH2_GOOGLE', 'XOAUTH2_MICROSOFT'));
    END IF;
END $$;
