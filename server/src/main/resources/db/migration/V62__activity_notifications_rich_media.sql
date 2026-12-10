-- V62: Social Activity Center, opt-in Social FCM pushes, Multi-Photo Feed Posts, and Notes Photo Stories.

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS social_notifications_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS activity_notifications (
    id           UUID         PRIMARY KEY,
    recipient_id UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    actor_id     UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind         VARCHAR(32)  NOT NULL CHECK (kind IN ('POST_REACTION', 'POST_COMMENT', 'NOTE_REPLY', 'CONTACT_ADDED')),
    target_id    UUID         NOT NULL,
    secondary_id UUID,
    snippet      VARCHAR(200),
    read_at      TIMESTAMPTZ,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_activity_notifications_recipient_created
    ON activity_notifications (recipient_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_activity_notifications_recipient_unread
    ON activity_notifications (recipient_id, created_at DESC)
    WHERE read_at IS NULL;

CREATE TABLE IF NOT EXISTS public_post_images (
    post_id  UUID    NOT NULL REFERENCES public_posts(id) ON DELETE CASCADE,
    image_id UUID    NOT NULL UNIQUE REFERENCES public_images(id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0 AND position < 10),
    PRIMARY KEY (post_id, position)
);

CREATE INDEX IF NOT EXISTS idx_public_post_images_image
    ON public_post_images (image_id);

ALTER TABLE account_notes
    ADD COLUMN IF NOT EXISTS image_key VARCHAR(255);
