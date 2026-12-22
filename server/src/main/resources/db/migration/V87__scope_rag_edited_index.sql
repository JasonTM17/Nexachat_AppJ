-- V87: scope the RAG edited-message catch-up index to indexable message rows.
--
-- V86 created a broad partial index on messages(edited_at DESC, id DESC).
-- PostgreSQL also considered it for per-conversation edited-delta queries
-- (V19's idx_messages_conv_edited path), changing the planner choice that
-- V19MigrationTest pins. Recreate it with the eligibility predicate used by
-- JdbcRagMessageIndex.findUnindexedEditedSince so only RAG edit catch-up can
-- use it; per-conversation delta scans keep their conversation-leading index.

DROP INDEX IF EXISTS idx_messages_edited_at_id;

CREATE INDEX IF NOT EXISTS idx_messages_edited_at_id
    ON messages (edited_at DESC, id DESC)
    WHERE edited_at IS NOT NULL
      AND deleted_at IS NULL
      AND type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE');
