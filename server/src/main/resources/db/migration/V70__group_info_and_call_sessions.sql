-- Group description belongs to the group. Photo preferences expire with membership.
ALTER TABLE conversations ADD COLUMN group_description varchar(512) NOT NULL DEFAULT '';
ALTER TABLE conversation_members ADD COLUMN save_photos varchar(7) NOT NULL DEFAULT 'DEFAULT'
    CHECK (save_photos IN ('DEFAULT', 'ALWAYS', 'NEVER'));

-- Ephemeral signaling is shared by API instances. There is no audio/video storage.
CREATE TABLE group_call_sessions (
    id uuid PRIMARY KEY,
    conversation_id uuid NOT NULL,
    user_id uuid NOT NULL UNIQUE,
    video boolean NOT NULL,
    expires_at timestamptz NOT NULL,
    FOREIGN KEY (conversation_id, user_id)
        REFERENCES conversation_members(conversation_id, user_id) ON DELETE CASCADE
);
CREATE INDEX group_calls_room ON group_call_sessions(conversation_id);
CREATE INDEX group_calls_expiry ON group_call_sessions(expires_at);
CREATE TABLE group_call_signals (
    seq bigserial PRIMARY KEY,
    sender uuid NOT NULL REFERENCES group_call_sessions(id) ON DELETE CASCADE,
    recipient uuid NOT NULL REFERENCES group_call_sessions(id) ON DELETE CASCADE,
    payload varchar(65536) NOT NULL,
    expires_at timestamptz NOT NULL DEFAULT (now() + interval '30 seconds'),
    CHECK (sender <> recipient)
);
CREATE INDEX group_signals_inbox ON group_call_signals(recipient, seq);
CREATE INDEX group_signals_outbox ON group_call_signals(sender);
CREATE INDEX group_signals_expiry ON group_call_signals(expires_at);
