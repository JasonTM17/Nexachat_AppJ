-- Phase 5 RAG hardening: separate mutation/revocation epoch (ai_context_version) from
-- append-only watermark (ai_context_seq), and bump context watermarks when a user is deleted.

ALTER TABLE conversations
    ADD COLUMN IF NOT EXISTS ai_context_seq BIGINT NOT NULL DEFAULT 0 CHECK (ai_context_seq >= 0);

UPDATE conversations
SET ai_context_seq = ai_context_version;

DELETE FROM rag_ask_cache;

ALTER TABLE rag_ask_cache
    ADD COLUMN IF NOT EXISTS context_seq BIGINT NOT NULL DEFAULT 0 CHECK (context_seq >= 0);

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
    IF TG_OP <> 'INSERT' AND OLD.type = 'TEXT' AND NOT OLD.peer_suppressed THEN
        old_conversation := OLD.conversation_id;
    END IF;
    IF TG_OP <> 'DELETE' AND NEW.type = 'TEXT' AND NOT NEW.peer_suppressed THEN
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

CREATE OR REPLACE FUNCTION bump_opt_out_ai_context() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    old_conversation UUID;
    new_conversation UUID;
    affected_conversation UUID;
BEGIN
    IF TG_OP = 'UPDATE' AND ROW(OLD.conversation_id, OLD.user_id) IS NOT DISTINCT FROM
                              ROW(NEW.conversation_id, NEW.user_id) THEN
        RETURN NULL;
    END IF;
    IF TG_OP <> 'INSERT' THEN old_conversation := OLD.conversation_id; END IF;
    IF TG_OP <> 'DELETE' THEN new_conversation := NEW.conversation_id; END IF;
    FOR affected_conversation IN
        SELECT DISTINCT id FROM (VALUES (old_conversation), (new_conversation)) AS affected(id)
        WHERE id IS NOT NULL ORDER BY id
    LOOP
        UPDATE conversations
        SET ai_context_version = ai_context_version + 1,
            ai_context_seq = ai_context_seq + 1
        WHERE id = affected_conversation;
    END LOOP;
    RETURN NULL;
END;
$$;

CREATE OR REPLACE FUNCTION bump_e2ee_ai_context() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    UPDATE conversations
    SET ai_context_version = ai_context_version + 1,
        ai_context_seq = ai_context_seq + 1
    WHERE id = NEW.id;
    RETURN NULL;
END;
$$;

CREATE OR REPLACE FUNCTION bump_user_deleted_ai_context() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    affected_conversation UUID;
BEGIN
    FOR affected_conversation IN
        SELECT c.id
        FROM conversations c
        WHERE c.id IN (
            SELECT cm.conversation_id FROM conversation_members cm WHERE cm.user_id = NEW.id
            UNION
            SELECT m.conversation_id FROM messages m WHERE m.sender_id = NEW.id
        )
        ORDER BY c.id
        FOR UPDATE
    LOOP
        UPDATE conversations
        SET ai_context_version = ai_context_version + 1,
            ai_context_seq = ai_context_seq + 1
        WHERE id = affected_conversation;
    END LOOP;
    RETURN NULL;
END;
$$;

DROP TRIGGER IF EXISTS user_deleted_ai_context_changed ON users;
CREATE TRIGGER user_deleted_ai_context_changed
    AFTER UPDATE OF deleted_at ON users
    FOR EACH ROW
    WHEN (OLD.deleted_at IS DISTINCT FROM NEW.deleted_at)
    EXECUTE FUNCTION bump_user_deleted_ai_context();
