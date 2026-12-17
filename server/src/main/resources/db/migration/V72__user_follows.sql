-- Follow relationships between users plus USER_FOLLOWED activity notifications.
CREATE TABLE IF NOT EXISTS user_follows (
    follower_id UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    followee_id UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (follower_id, followee_id),
    CHECK (follower_id <> followee_id)
);

CREATE INDEX IF NOT EXISTS idx_user_follows_followee
    ON user_follows (followee_id, created_at DESC, follower_id);

CREATE INDEX IF NOT EXISTS idx_user_follows_follower
    ON user_follows (follower_id, created_at DESC, followee_id);

ALTER TABLE activity_notifications DROP CONSTRAINT activity_notifications_kind_check;
ALTER TABLE activity_notifications ADD CONSTRAINT activity_notifications_kind_check
    CHECK (kind IN ('POST_REACTION', 'POST_COMMENT', 'NOTE_REPLY', 'CONTACT_ADDED',
                    'FRIEND_REQUEST', 'FRIEND_ACCEPTED', 'USER_FOLLOWED'));
