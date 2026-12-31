-- V21: Persist LAN Wi-Fi pairing sessions so any local FinVault backend instance
-- (e.g. desktop bundle vs dev backend) validates the same single-use 5-minute pairing code.
CREATE TABLE IF NOT EXISTS lan_pairing_sessions (
    id              SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    user_id         BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    salt_b64        TEXT NOT NULL,
    pair_key_b64    TEXT NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    failed_attempts INT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
