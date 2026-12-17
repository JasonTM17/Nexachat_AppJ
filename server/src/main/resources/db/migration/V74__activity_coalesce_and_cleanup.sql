-- V74: M-08 social activity coalescing.
--
-- Reactions, follows and note replies can be toggled or replayed repeatedly.
-- Coalesce them onto one row per (recipient, actor, target[, note]) so the
-- Notification Center and FCM do not accumulate one row/push per toggle.
-- Existing duplicates are collapsed to the newest row before the partial
-- unique indexes are created.

DELETE FROM activity_notifications a
USING activity_notifications b
WHERE a.kind = b.kind
  AND a.recipient_id = b.recipient_id
  AND a.actor_id = b.actor_id
  AND a.target_id = b.target_id
  AND (
      a.kind IN ('POST_REACTION', 'USER_FOLLOWED')
      OR (a.kind = 'NOTE_REPLY' AND a.secondary_id IS NOT DISTINCT FROM b.secondary_id)
  )
  AND (a.created_at, a.id) < (b.created_at, b.id);

CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_notification_reaction
    ON activity_notifications (recipient_id, actor_id, target_id)
    WHERE kind = 'POST_REACTION';

CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_notification_follow
    ON activity_notifications (recipient_id, actor_id, target_id)
    WHERE kind = 'USER_FOLLOWED';

CREATE UNIQUE INDEX IF NOT EXISTS uq_activity_notification_note_reply
    ON activity_notifications (recipient_id, actor_id, target_id, secondary_id)
    WHERE kind = 'NOTE_REPLY';
