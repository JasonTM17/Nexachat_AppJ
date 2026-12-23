-- Public profile media, distinct from the avatar. Existing users keep the default artwork.
ALTER TABLE users ADD COLUMN cover_url varchar(255);
