-- V20: Loan tracking with strict mail extraction flags and self-mail update metadata
CREATE TABLE IF NOT EXISTS loans (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    lender              VARCHAR(128) NOT NULL,
    loan_type           VARCHAR(48) NOT NULL DEFAULT 'OTHER'
                        CHECK (loan_type IN ('HOME', 'CAR', 'PERSONAL', 'EDUCATION', 'GOLD', 'CREDIT_CARD_EMI', 'OTHER')),
    account_ref         VARCHAR(128),
    principal_amount    NUMERIC(14, 2),
    outstanding_balance NUMERIC(14, 2),
    interest_rate       NUMERIC(6, 3),
    emi_amount          NUMERIC(14, 2),
    tenure_months       INT,
    remaining_months    INT,
    start_date          DATE,
    next_due_date       DATE,
    status              VARCHAR(24) NOT NULL DEFAULT 'ACTIVE'
                        CHECK (status IN ('ACTIVE', 'CLOSED', 'REVIEW')),
    source              VARCHAR(32) NOT NULL DEFAULT 'MANUAL'
                        CHECK (source IN ('MAIL_AUTO', 'TXN_AUTO', 'MANUAL', 'SELF_MAIL_UPDATE')),
    needs_review        BOOLEAN NOT NULL DEFAULT FALSE,
    review_reason       TEXT,
    verified_by_user    BOOLEAN NOT NULL DEFAULT FALSE,
    notes               TEXT,
    source_email_id     BIGINT REFERENCES finance_emails(id) ON DELETE SET NULL,
    last_mail_date      DATE,
    self_mail_sent_at   TIMESTAMPTZ,
    self_mail_status    VARCHAR(64),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_loans_unique_user_lender_ref
    ON loans (user_id, UPPER(lender), COALESCE(UPPER(account_ref), UPPER(loan_type)));

CREATE INDEX IF NOT EXISTS idx_loans_user_status
    ON loans (user_id, status, needs_review);
