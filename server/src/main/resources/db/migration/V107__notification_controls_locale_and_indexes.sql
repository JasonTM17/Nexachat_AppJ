-- V107: Quiet hours, quick push mute, preferred email locale, and production
-- hotpath partial indexes observed in Azure RepositoryTimingAspect logs.

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS quiet_hours_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS quiet_hours_start_minute SMALLINT NOT NULL DEFAULT 1380,
    ADD COLUMN IF NOT EXISTS quiet_hours_end_minute SMALLINT NOT NULL DEFAULT 420,
    ADD COLUMN IF NOT EXISTS quiet_hours_timezone VARCHAR(64) NOT NULL DEFAULT 'UTC',
    ADD COLUMN IF NOT EXISTS push_muted_until TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS preferred_language VARCHAR(16);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_users_quiet_hours_start_minute'
    ) THEN
        ALTER TABLE users
            ADD CONSTRAINT chk_users_quiet_hours_start_minute
            CHECK (quiet_hours_start_minute >= 0 AND quiet_hours_start_minute <= 1439);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_users_quiet_hours_end_minute'
    ) THEN
        ALTER TABLE users
            ADD CONSTRAINT chk_users_quiet_hours_end_minute
            CHECK (quiet_hours_end_minute >= 0 AND quiet_hours_end_minute <= 1439);
    END IF;
END $$;

-- RefreshTokenRepository.scrubExpiredReplayPayloads ordered partial scan.
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_replay_scrub
    ON refresh_tokens (replay_until, id)
    WHERE replay_ciphertext IS NOT NULL;

-- UserRepository.findActiveVerifiedEmailRecipients / countActiveVerifiedEmailRecipients.
CREATE INDEX IF NOT EXISTS idx_users_email_notifications_opt_in
    ON users (id)
    WHERE deleted_at IS NULL
      AND suspended_at IS NULL
      AND email IS NOT NULL
      AND email_verified_at IS NOT NULL
      AND email_notifications_enabled = TRUE;

-- BotDeliveryRepository.captureDueWebhookHeads outer bot filter.
CREATE INDEX IF NOT EXISTS idx_bots_external_active_webhook
    ON bots (id, owner_id)
    WHERE kind = 'EXTERNAL'
      AND deleted_at IS NULL
      AND enabled = TRUE
      AND token_hash IS NOT NULL;

-- UserRepository.findByPhoneAndDeletedAtIsNull active human lookup.
CREATE INDEX IF NOT EXISTS idx_users_active_human_phone
    ON users (phone)
    WHERE deleted_at IS NULL
      AND account_kind = 'HUMAN'
      AND phone IS NOT NULL;
