-- Only shared text contributes evidence to Ask. Keep its revision independent of
-- sender-only messages, and invalidate it when a row crosses that boundary.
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
        UPDATE conversations SET ai_context_version = ai_context_version + 1
        WHERE id = affected_conversation;
    END LOOP;
    RETURN NULL;
END;
$$;
