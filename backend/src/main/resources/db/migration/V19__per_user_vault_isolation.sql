-- V19: Per-user isolated encrypted vault storage for multi-user desktop instances.
-- Primary owner (MIN(app_users.id)) continues using the legacy/vault-service store seamlessly;
-- every additional user gets fully isolated config and AES-256-GCM secrets keyed by user_id.

CREATE TABLE IF NOT EXISTS user_vault_configs (
    user_id             BIGINT PRIMARY KEY REFERENCES app_users(id) ON DELETE CASCADE,
    kdf_algorithm       VARCHAR(64) NOT NULL,
    kdf_iterations      INTEGER NOT NULL,
    salt_b64            TEXT NOT NULL,
    verifier_cipher_b64 TEXT NOT NULL,
    verifier_iv_b64     TEXT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS user_vault_secrets (
    id                BIGSERIAL PRIMARY KEY,
    user_id           BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    label             VARCHAR(160) NOT NULL,
    bank_name         VARCHAR(120),
    product_name      VARCHAR(120),
    encrypted_payload TEXT NOT NULL,
    iv_b64            TEXT NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, label)
);

CREATE INDEX IF NOT EXISTS idx_user_vault_secrets_user
    ON user_vault_secrets (user_id);
