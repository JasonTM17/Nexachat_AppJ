-- V59: Performance indexes from 261209-2309 Phase 4 (additive-only).
-- Removes sequential scans on FeedStore.isImageVisibleTo, UserDeviceTokenRepository
-- token lookups (now non-unique per shared-device support), AccountNote timeline queries,
-- and message reply/date lookups.

CREATE INDEX IF NOT EXISTS idx_public_posts_image_id
    ON public_posts (image_id)
    WHERE image_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_user_device_tokens_token
    ON user_device_tokens (token);

CREATE INDEX IF NOT EXISTS idx_account_notes_created_at_id
    ON account_notes (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_messages_created_at
    ON messages (created_at);

CREATE INDEX IF NOT EXISTS idx_messages_reply_to_id
    ON messages (reply_to_id)
    WHERE reply_to_id IS NOT NULL;
