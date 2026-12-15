-- V65: Retry fairness for the retention storage-delete queue. A permanently
-- failing key is re-eligible immediately after its first failure, then backs
-- off exponentially (capped at one day) so it cannot fill every batch and
-- starve newer pending deletes while still being retried eventually.

ALTER TABLE pending_storage_deletions
    ADD COLUMN IF NOT EXISTS attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now();

CREATE INDEX IF NOT EXISTS idx_pending_storage_deletions_next_attempt_at
    ON pending_storage_deletions (next_attempt_at, created_at);
