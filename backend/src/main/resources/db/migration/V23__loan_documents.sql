-- V23: Link source PDFs and user-attached policy/sanction documents to loans
ALTER TABLE loans
    ADD COLUMN IF NOT EXISTS source_document_id BIGINT REFERENCES documents(id) ON DELETE SET NULL;

CREATE TABLE IF NOT EXISTS loan_documents (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    loan_id     BIGINT NOT NULL REFERENCES loans(id) ON DELETE CASCADE,
    document_id BIGINT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    label       VARCHAR(160),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (loan_id, document_id)
);

CREATE INDEX IF NOT EXISTS idx_loan_documents_loan
    ON loan_documents (loan_id, created_at DESC);
