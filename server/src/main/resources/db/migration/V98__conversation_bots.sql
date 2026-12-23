-- Built-ins are durable senders with no login credentials, never conversation members.
ALTER TABLE users DROP CONSTRAINT users_active_has_sign_in_anchor;
ALTER TABLE users ADD CONSTRAINT users_active_has_sign_in_anchor CHECK (
    deleted_at IS NOT NULL OR phone IS NOT NULL OR password_hash IS NOT NULL OR email_verified_at IS NOT NULL
    OR (id IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002')
        AND suspended_at IS NOT NULL)
);
ALTER TABLE users ADD CONSTRAINT users_builtin_bot_has_no_credentials CHECK (
    id NOT IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002')
    OR (phone IS NULL AND email IS NULL AND password_hash IS NULL AND email_verified_at IS NULL
        AND suspended_at IS NOT NULL)
);
INSERT INTO users (id, display_name, show_presence, show_seen, suspended_at, suspended_reason)
VALUES ('00000000-0000-4000-8000-000000000001', 'Helper Bot', false, false, now(), 'Built-in bot identity'),
       ('00000000-0000-4000-8000-000000000002', 'Dice Bot', false, false, now(), 'Built-in bot identity');

CREATE TABLE conversation_bots (
    conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    bot_id UUID NOT NULL REFERENCES users(id),
    installed_by UUID REFERENCES users(id) ON DELETE SET NULL,
    installed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (conversation_id, bot_id),
    CONSTRAINT conversation_bots_known_identity CHECK (bot_id IN
        ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002'))
);
