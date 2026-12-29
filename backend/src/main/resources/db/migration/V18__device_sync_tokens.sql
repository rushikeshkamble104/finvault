-- V18: Persistent paired device sync keys (for Wi-Fi / Bluetooth same-account sync
-- with Android and future iOS clients) plus short-lived pairing audit tracking.

CREATE TABLE IF NOT EXISTS paired_sync_devices (
    id              BIGSERIAL PRIMARY KEY,
    user_id         BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    device_id       VARCHAR(64) NOT NULL UNIQUE,
    device_name     VARCHAR(120) NOT NULL DEFAULT 'Mobile Device',
    platform        VARCHAR(24) NOT NULL DEFAULT 'ANDROID',
    sync_key_b64    TEXT NOT NULL,
    paired_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_synced_at  TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_paired_sync_devices_user
    ON paired_sync_devices (user_id)
    WHERE revoked_at IS NULL;
