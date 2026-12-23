-- V97: persist webhook-published Android app-update metadata in Postgres so
-- multi-replica backends serve newly published GitHub Releases immediately
-- without manual env updates or restarts.

ALTER TABLE app_update_announcements
    ADD COLUMN live_version_code               INTEGER NOT NULL DEFAULT 0 CHECK (live_version_code >= 0),
    ADD COLUMN live_version_name               VARCHAR(64),
    ADD COLUMN live_min_supported_version_code INTEGER NOT NULL DEFAULT 0 CHECK (live_min_supported_version_code >= 0),
    ADD COLUMN live_released_at                VARCHAR(64),
    ADD COLUMN live_grace_period_days          INTEGER CHECK (live_grace_period_days IS NULL OR live_grace_period_days > 0),
    ADD COLUMN live_apk_url                    TEXT,
    ADD COLUMN live_sha256                     VARCHAR(64),
    ADD COLUMN live_release_notes              TEXT,
    ADD COLUMN live_updated_at                 TIMESTAMPTZ;
