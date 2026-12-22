-- Built-in bot senders are installed through conversation_bots, never human roster entries.
ALTER TABLE conversation_members ADD CONSTRAINT conversation_members_no_builtin_bots CHECK (
    user_id NOT IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002')
);
