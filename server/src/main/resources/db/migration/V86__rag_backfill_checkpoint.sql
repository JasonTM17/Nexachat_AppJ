-- V86: resumable RAG embedding backfill checkpoint.
--
-- The old backfill restarted a newest-first anti-join against message_embeddings
-- on every 60 s tick, so a steady-state corpus scanned the whole messages table
-- for zero rows. The checkpoint stores the active resumable pass plus the
-- created/edited high-water marks per embedding model. Additive-only.
--
-- The partial edited_at index makes the bounded edit catch-up query cheap;
-- created_at ranges already use idx_messages_created_at from V59. Regular
-- CREATE INDEX matches V82/V85 (Flyway runs transactional migrations).

CREATE TABLE IF NOT EXISTS rag_backfill_state (
    model                   VARCHAR(64) PRIMARY KEY,
    active_kind             VARCHAR(16) NULL
                            CHECK (active_kind IS NULL
                                   OR active_kind IN ('SWEEP', 'INCREMENTAL', 'EDITS')),
    active_started_at       TIMESTAMPTZ NULL,
    active_floor_at         TIMESTAMPTZ NULL,
    active_cursor_at        TIMESTAMPTZ NULL,
    active_cursor_id        UUID NULL,
    high_water_at           TIMESTAMPTZ NULL,
    edit_high_water_at      TIMESTAMPTZ NULL,
    last_sweep_completed_at TIMESTAMPTZ NULL,
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_messages_edited_at_id
    ON messages (edited_at DESC, id DESC)
    WHERE edited_at IS NOT NULL;
