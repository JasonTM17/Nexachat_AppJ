-- V95: track automatic version-release email broadcasts and delivery history.
--
-- Extends app_update_announcements with an atomic multi-instance lease and
-- high-water marker so each strictly higher latestVersionCode is emailed
-- exactly once across restarts and replicas. mail_broadcast_log records
-- aggregate delivery counts only (never recipient addresses or message bodies).

ALTER TABLE app_update_announcements
    ADD COLUMN email_announced_version_code INTEGER NOT NULL DEFAULT 0 CHECK (email_announced_version_code >= 0),
    ADD COLUMN email_announced_at           TIMESTAMPTZ,
    ADD COLUMN email_claimed_version_code   INTEGER NOT NULL DEFAULT 0 CHECK (email_claimed_version_code >= 0),
    ADD COLUMN email_claim_expires_at       TIMESTAMPTZ;

-- Avoid retroactively emailing users for a version already announced via FCM.
UPDATE app_update_announcements
SET email_announced_version_code = announced_version_code,
    email_announced_at = CASE WHEN announced_version_code > 0 THEN announced_at ELSE NULL END
WHERE id = 1
  AND email_announced_version_code = 0
  AND announced_version_code > 0;

CREATE TABLE mail_broadcast_log (
    id              UUID        PRIMARY KEY,
    source_type     VARCHAR(32) NOT NULL CHECK (source_type IN ('APP_RELEASE_AUTO', 'APP_RELEASE_ADMIN', 'ANNOUNCEMENT', 'TEST_SEND')),
    release_key     VARCHAR(96) NOT NULL,
    category        VARCHAR(24) NOT NULL CHECK (category IN ('IMPORTANT', 'APP_UPDATE', 'SECURITY')),
    version_code    INTEGER,
    version_name    VARCHAR(64),
    status          VARCHAR(24) NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'PARTIAL', 'FAILED', 'SKIPPED')),
    total_count     INTEGER     NOT NULL DEFAULT 0 CHECK (total_count >= 0),
    sent_count      INTEGER     NOT NULL DEFAULT 0 CHECK (sent_count >= 0),
    failed_count    INTEGER     NOT NULL DEFAULT 0 CHECK (failed_count >= 0),
    skipped_count   INTEGER     NOT NULL DEFAULT 0 CHECK (skipped_count >= 0),
    triggered_by    UUID,
    started_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at    TIMESTAMPTZ
);

CREATE INDEX idx_mail_broadcast_log_started_at ON mail_broadcast_log (started_at DESC);
