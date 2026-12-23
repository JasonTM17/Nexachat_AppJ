-- V74: keep every existing notification, including its ID and read state.
-- Only the latest row per key participates in future coalescing. Older reaction and
-- follow rows remain available to normal visibility, read and deletion paths.
ALTER TABLE activity_notifications
    ADD COLUMN superseded BOOLEAN NOT NULL DEFAULT FALSE;

-- Pre-V74 NOTE_REPLY.secondary_id was a message ID. No note FK was
-- persisted, so preserve it as history without exposing unverified snippets.
UPDATE activity_notifications SET superseded = TRUE WHERE kind = 'NOTE_REPLY';

WITH ranked AS (
    SELECT id, row_number() OVER (
        PARTITION BY kind, recipient_id, actor_id, target_id
        ORDER BY created_at DESC, id DESC
    ) AS position
    FROM activity_notifications
    WHERE kind IN ('POST_REACTION', 'USER_FOLLOWED')
)
UPDATE activity_notifications n
SET superseded = TRUE
FROM ranked r
WHERE r.id = n.id AND r.position > 1;

CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_notification_reaction
    ON activity_notifications (recipient_id, actor_id, target_id)
    WHERE kind = 'POST_REACTION' AND NOT superseded;

CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_notification_follow
    ON activity_notifications (recipient_id, actor_id, target_id)
    WHERE kind = 'USER_FOLLOWED' AND NOT superseded;

CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_notification_note_reply
    ON activity_notifications (recipient_id, actor_id, target_id, secondary_id)
    WHERE kind = 'NOTE_REPLY' AND NOT superseded;
