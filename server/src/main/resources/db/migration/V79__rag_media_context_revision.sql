-- Ask context revision must track RAG-indexed media, not only TEXT.
--
-- V60's bump_message_ai_context() only advanced ai_context_version and
-- ai_context_seq for TEXT rows. RAG now indexes IMAGE, VIDEO, AUDIO and FILE
-- messages too (their formatted placeholder, caption and attachment names are
-- part of retrieval and prompt context), so inserting or changing one of those
-- rows could leave a cached Ask answer, a saved history receipt or a cached
-- summary marker on the old revision.
--
-- The eligibility domain of the trigger stays deliberately the same two
-- conditions V60 used: the indexed message types, and NOT peer_suppressed.
-- Sender-only rows still do not advance the watermark. Every other state that
-- changes visibility or prompt text (content, deleted_at, expires_at,
-- encryption, reply_to_id, ...) is already part of the row comparison below,
-- so moving a media row into or out of the eligible set bumps both the epoch
-- and the sequence exactly as it does for TEXT. INSERT keeps the append-only
-- behaviour (sequence only); UPDATE and DELETE keep bumping the epoch too.

CREATE OR REPLACE FUNCTION bump_message_ai_context() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    old_conversation UUID;
    new_conversation UUID;
    affected_conversation UUID;
BEGIN
    IF TG_OP = 'UPDATE' AND
       ROW(OLD.type, OLD.content, OLD.sender_id, OLD.seq, OLD.conversation_id,
           OLD.reply_to_id, OLD.encryption, OLD.created_at, OLD.edited_at,
           OLD.deleted_at, OLD.expires_at, OLD.peer_suppressed) IS NOT DISTINCT FROM
       ROW(NEW.type, NEW.content, NEW.sender_id, NEW.seq, NEW.conversation_id,
           NEW.reply_to_id, NEW.encryption, NEW.created_at, NEW.edited_at,
           NEW.deleted_at, NEW.expires_at, NEW.peer_suppressed) THEN
        RETURN NULL;
    END IF;
    IF TG_OP <> 'INSERT' AND OLD.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
       AND NOT OLD.peer_suppressed THEN
        old_conversation := OLD.conversation_id;
    END IF;
    IF TG_OP <> 'DELETE' AND NEW.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
       AND NOT NEW.peer_suppressed THEN
        new_conversation := NEW.conversation_id;
    END IF;
    FOR affected_conversation IN
        SELECT DISTINCT id FROM (VALUES (old_conversation), (new_conversation)) AS affected(id)
        WHERE id IS NOT NULL ORDER BY id
    LOOP
        IF TG_OP = 'INSERT' THEN
            UPDATE conversations
            SET ai_context_seq = ai_context_seq + 1
            WHERE id = affected_conversation;
        ELSE
            UPDATE conversations
            SET ai_context_version = ai_context_version + 1,
                ai_context_seq = ai_context_seq + 1
            WHERE id = affected_conversation;
        END IF;
    END LOOP;
    RETURN NULL;
END;
$$;

-- Existing media rows never advanced either counter. Bump each conversation
-- that currently holds at least one RAG-eligible media message exactly once so
-- ask-cache rows and receipts issued before this migration cannot replay under
-- the old epoch. The predicate mirrors JdbcRagMessageIndex eligibility (type,
-- suppression, deletion, expiry, encryption, live sender). Conversations with
-- only TEXT, sender-only, deleted, expired or encrypted media keep their
-- current revision. This is deliberately a one-way watermark bump: a rolling
-- deploy with older application instances stays compatible because the trigger
-- is database-side and no table shape changes.
UPDATE conversations c
SET ai_context_version = c.ai_context_version + 1,
    ai_context_seq = c.ai_context_seq + 1
WHERE NOT c.e2ee_enabled
  AND EXISTS (
      SELECT 1
      FROM messages m
      JOIN users u ON u.id = m.sender_id AND u.deleted_at IS NULL
      WHERE m.conversation_id = c.id
        AND m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
        AND NOT m.peer_suppressed
        AND m.deleted_at IS NULL
        AND m.encryption IS NULL
        AND (m.expires_at IS NULL OR m.expires_at > now())
  );
