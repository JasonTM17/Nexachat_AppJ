-- One private choice per account. No public media path or conversation reference.
CREATE TABLE personal_wallpapers (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    revision UUID NOT NULL,
    preset TEXT,
    photo BYTEA,
    CONSTRAINT personal_wallpaper_value CHECK (
        -- A revision-only tombstone prevents delayed uploads after reset.
        (photo IS NULL AND preset IS NULL)
        OR (photo IS NULL AND preset IS NOT NULL AND preset IN
         ('aurora', 'sunset', 'lavender', 'mint', 'peach', 'ocean', 'midnight', 'dune'))
        OR (preset IS NULL AND photo IS NOT NULL AND octet_length(photo) BETWEEN 1 AND 524288)
    )
);
