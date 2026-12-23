-- V64: Durable cleanup queue for storage objects whose row was removed by
-- retention. The key is enqueued in the same transaction that deletes the
-- owning row; the object is deleted only after that commit succeeds. A failed
-- object delete stays queued for the next sweep, and a rolled-back row delete
-- can never leave a DB row pointing at an already-removed object.

CREATE TABLE IF NOT EXISTS pending_storage_deletions (
    storage_key VARCHAR(255) PRIMARY KEY,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_pending_storage_deletions_created_at
    ON pending_storage_deletions (created_at);
