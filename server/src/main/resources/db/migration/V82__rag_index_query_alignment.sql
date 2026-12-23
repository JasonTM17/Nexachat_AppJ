-- V82: RAG index/query alignment.
--
-- 1. RagQuestionCache.contextSnapshot() computes MIN(expires_at) with
--    conversation_id = c.id, deleted_at IS NULL and expires_at > now().
--    The V39 idx_messages_expires_at index has no conversation_id, so the
--    correlated subplan walked every unexpired disappearing message across the
--    whole database and filtered by conversation. The composite partial index
--    below lets the subplan read only the conversation's live expiring rows.
--    V47's idx_msg_ai_context_expiry is a strict TEXT-only subset of this new
--    index (same leading columns, narrower predicate), so drop it to avoid
--    maintaining two overlapping btree indexes on every message write.
--
-- 2. Non-TEXT media rows and structured TEXT payloads (sticker/location/contact)
--    are a tiny fraction of a conversation, while the V61 FTS GIN index only
--    covers plain TEXT content. This partial btree index gives the FTS/lexical
--    media branches a conversation-scoped access path instead of scanning all
--    conversation messages. It is a regular transactional CREATE INDEX (the
--    messages table is small; CONCURRENTLY is not allowed inside Flyway's
--    transactional migrations).

CREATE INDEX IF NOT EXISTS idx_messages_conv_expires_active
    ON messages (conversation_id, expires_at)
    WHERE expires_at IS NOT NULL
      AND deleted_at IS NULL;

DROP INDEX IF EXISTS idx_msg_ai_context_expiry;

CREATE INDEX IF NOT EXISTS idx_messages_rag_media_scope
    ON messages (conversation_id, seq)
    WHERE deleted_at IS NULL
      AND encryption IS NULL
      AND (
          type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
          OR content LIKE 'nexachat:sticker:v1 %'
          OR content LIKE 'nexachat:loc:v1 %'
          OR content LIKE E'nexachat:contact:v1\n%'
      );
