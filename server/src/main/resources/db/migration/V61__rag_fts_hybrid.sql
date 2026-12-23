-- Phase 8: Partial full-text GIN index for conversation-wide hybrid FTS + vector RRF retrieval
-- and archive HTTP link trigram/expression scan support. Uses public.f_unaccent and btree_gin from V8.

CREATE INDEX IF NOT EXISTS idx_messages_rag_fts_simple_unaccent
    ON messages USING gin (
        conversation_id uuid_ops,
        to_tsvector('simple', public.f_unaccent(content))
    )
    WHERE deleted_at IS NULL
      AND encryption IS NULL
      AND type = 'TEXT'
      AND content IS NOT NULL;
