-- V63: Persistent reservations for direct-to-S3 presigned uploads.
--
-- A presigned PUT URL is handed out before any attachment/feed row exists, so an
-- upload the client never finalizes is invisible to the unbound-upload quota and
-- its object leaks in object storage. Each presign now reserves a row here
-- (owner + scope + storage key + expiry): finalize deletes the row when the
-- upload becomes a real attachment/feed row, account deletion deletes the owner's
-- rows with the rest of the account, and the retention sweep purges expired rows
-- together with their S3 objects when neither message_attachments nor
-- public_images references the storage key.

CREATE TABLE IF NOT EXISTS pending_presigned_uploads (
    upload_id   UUID         PRIMARY KEY,
    owner_id    UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    scope       VARCHAR(16)  NOT NULL CHECK (scope IN ('ATTACHMENT', 'FEED')),
    storage_key VARCHAR(255) NOT NULL UNIQUE,
    expires_at  TIMESTAMPTZ  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_pending_presigned_uploads_owner_scope
    ON pending_presigned_uploads (owner_id, scope);

CREATE INDEX IF NOT EXISTS idx_pending_presigned_uploads_expires_at
    ON pending_presigned_uploads (expires_at);
