-- FinVault V6: Hardened authentication, PIN lockout, rotating sessions,
-- security audit log, and per-user E2EE vault keys (diy-tools 016 pattern).

CREATE TABLE IF NOT EXISTS app_users (
    id                    BIGSERIAL PRIMARY KEY,
    username              VARCHAR(120) NOT NULL UNIQUE,
    email                 VARCHAR(255) NOT NULL UNIQUE,
    display_name          VARCHAR(120) NOT NULL,
    password_hash         TEXT NOT NULL,
    password_salt_b64     TEXT NOT NULL,
    password_iterations   INTEGER NOT NULL DEFAULT 600000,
    pin_hash              TEXT,
    pin_salt_b64          TEXT,
    pin_iterations        INTEGER NOT NULL DEFAULT 600000,
    pin_failed_attempts   INTEGER NOT NULL DEFAULT 0,
    pin_locked_until      TIMESTAMPTZ,
    preferred_mail_source VARCHAR(32) NOT NULL DEFAULT 'MAILCRAFT',
    client_mode           VARCHAR(16) NOT NULL DEFAULT 'APP',
    created_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS user_sessions (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    token_hash          VARCHAR(64) NOT NULL UNIQUE,
    refresh_token_hash  VARCHAR(64) NOT NULL UNIQUE,
    client_mode         VARCHAR(16) NOT NULL DEFAULT 'APP',
    expires_at          TIMESTAMPTZ NOT NULL,
    refresh_expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_user_sessions_user ON user_sessions(user_id);

CREATE TABLE IF NOT EXISTS user_data_keys (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT NOT NULL UNIQUE REFERENCES app_users(id) ON DELETE CASCADE,
    wrapped_key TEXT NOT NULL,
    kdf_params  TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS user_vault_records (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    record_type VARCHAR(40) NOT NULL,
    record_uid  VARCHAR(128) NOT NULL,
    payload     TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_vault_user_type_uid UNIQUE (user_id, record_type, record_uid)
);

CREATE TABLE IF NOT EXISTS security_audit_logs (
    id          BIGSERIAL PRIMARY KEY,
    event_type  VARCHAR(64) NOT NULL,
    actor       VARCHAR(160) NOT NULL DEFAULT 'system',
    client_mode VARCHAR(24) NOT NULL DEFAULT '',
    detail      TEXT NOT NULL DEFAULT '',
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_security_audit_created ON security_audit_logs(created_at DESC);
