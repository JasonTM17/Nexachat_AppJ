-- Phase 4 (R4 bio + R3 wallpaper): the Android Room schema already models
-- users.bio; this lands the matching server columns.

-- Public short profile text shown on profiles; nullable = unset.
ALTER TABLE users ADD COLUMN bio VARCHAR(280);

-- Per-member chat wallpaper (R3). wallpaper_key names a synced preset
-- (WallpaperCatalog) or is NULL for the default theme; a local gallery photo
-- stays device-local by design and is not synced through this column.
-- wallpaper_dim is the caller's 0..100 readability scrim strength.
ALTER TABLE conversation_members ADD COLUMN wallpaper_key VARCHAR(128);
ALTER TABLE conversation_members ADD COLUMN wallpaper_dim INTEGER NOT NULL DEFAULT 0
    CHECK (wallpaper_dim BETWEEN 0 AND 100);
