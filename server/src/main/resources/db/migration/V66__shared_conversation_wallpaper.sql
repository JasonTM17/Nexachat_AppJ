-- Shared two-sided conversation wallpaper: moves active chat theme state onto
-- conversations so every participant (Android, Web, Desktop) sees preset and
-- custom uploaded photo changes in sync while preserving legacy
-- conversation_members.wallpaper_* columns for non-destructive rollback.
ALTER TABLE conversations ADD COLUMN wallpaper_key VARCHAR(128);
ALTER TABLE conversations ADD COLUMN wallpaper_dim INTEGER NOT NULL DEFAULT 0
    CHECK (wallpaper_dim BETWEEN 0 AND 100);
ALTER TABLE conversations ADD COLUMN wallpaper_image_key VARCHAR(255);

UPDATE conversations c
SET wallpaper_key = src.wallpaper_key,
    wallpaper_dim = src.wallpaper_dim
FROM (
    SELECT DISTINCT ON (cm.conversation_id)
           cm.conversation_id,
           cm.wallpaper_key,
           cm.wallpaper_dim
    FROM conversation_members cm
    WHERE cm.wallpaper_key IS NOT NULL
      AND btrim(cm.wallpaper_key) <> ''
    ORDER BY cm.conversation_id, cm.joined_at DESC, cm.user_id ASC
) src
WHERE c.id = src.conversation_id;
