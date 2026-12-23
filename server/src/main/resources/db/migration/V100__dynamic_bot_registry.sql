-- V100: dynamic bot registry, durable delivery queue, and generic HUMAN/BOT
-- SQL defenses. Create the complete real schema here so later owner,
-- delivery, polling and webhook code never projects tables that do not exist
-- yet (and never fabricates queue/status counts).
--
-- Account classification is users.account_kind (HUMAN/BOT), never suspension:
-- built-in and external bot identities are suspended credential-free rows
-- with no human membership/roster relationship. Cross-table state is enforced
-- with triggers that lock the referenced users parents FOR SHARE in sorted
-- UUID order; PostgreSQL CHECK constraints cannot perform cross-table lookups.

-- ---------------------------------------------------------------------------
-- 1. Immutable account kind on users
-- ---------------------------------------------------------------------------
ALTER TABLE users ADD COLUMN account_kind VARCHAR(8) NOT NULL DEFAULT 'HUMAN';
ALTER TABLE users ADD CONSTRAINT users_account_kind_check
    CHECK (account_kind IN ('HUMAN', 'BOT'));

UPDATE users SET account_kind = 'BOT'
WHERE id IN ('00000000-0000-4000-8000-000000000001',
             '00000000-0000-4000-8000-000000000002');

-- Generalize the V98 two-UUID bot constraints into generic kind rules. The
-- HUMAN sign-in-anchor formula is unchanged (deleted, phone, password or
-- verified email); BOT rows require suspension and carry no human credentials.
ALTER TABLE users DROP CONSTRAINT users_active_has_sign_in_anchor;
ALTER TABLE users DROP CONSTRAINT users_builtin_bot_has_no_credentials;

ALTER TABLE users ADD CONSTRAINT users_active_has_sign_in_anchor CHECK (
    (account_kind = 'HUMAN' AND (
        deleted_at IS NOT NULL
        OR phone IS NOT NULL
        OR password_hash IS NOT NULL
        OR email_verified_at IS NOT NULL))
    OR (account_kind = 'BOT' AND suspended_at IS NOT NULL)
);

ALTER TABLE users ADD CONSTRAINT users_bot_has_no_credentials CHECK (
    account_kind = 'HUMAN'
    OR (phone IS NULL
        AND email IS NULL
        AND password_hash IS NULL
        AND email_verified_at IS NULL
        AND role = 'USER'
        AND suspended_at IS NOT NULL
        AND show_presence = FALSE
        AND show_seen = FALSE)
);

CREATE OR REPLACE FUNCTION users_account_kind_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.account_kind IS DISTINCT FROM OLD.account_kind THEN
        RAISE EXCEPTION 'users.account_kind is immutable' USING ERRCODE = '23514';
    END IF;
    IF NEW.account_kind = 'BOT' AND (
        NEW.phone IS NOT NULL
        OR NEW.email IS NOT NULL
        OR NEW.password_hash IS NOT NULL
        OR NEW.email_verified_at IS NOT NULL
        OR NEW.role <> 'USER'
        OR NEW.suspended_at IS NULL
        OR NEW.show_presence
        OR NEW.show_seen)
    THEN
        RAISE EXCEPTION 'BOT accounts cannot hold human credentials or privileges'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER users_account_kind_guard
    BEFORE INSERT OR UPDATE ON users
    FOR EACH ROW EXECUTE FUNCTION users_account_kind_guard();

-- ---------------------------------------------------------------------------
-- 2. Dynamic bot registry
-- ---------------------------------------------------------------------------
CREATE TABLE bots (
    id                    UUID PRIMARY KEY REFERENCES users(id),
    owner_id              UUID REFERENCES users(id),
    kind                  VARCHAR(8) NOT NULL,
    username              VARCHAR(32) NOT NULL,
    description           VARCHAR(512),
    enabled               BOOLEAN NOT NULL DEFAULT TRUE,
    deleted_at            TIMESTAMPTZ,
    metadata_version      BIGINT NOT NULL DEFAULT 1,
    token_hash            BYTEA,
    credential_generation BIGINT NOT NULL DEFAULT 0,
    delivery_generation   BIGINT NOT NULL DEFAULT 0,
    next_update_id        BIGINT NOT NULL DEFAULT 0,
    poll_ack_offset       BIGINT NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT bots_username_key UNIQUE (username),
    CONSTRAINT bots_kind_check CHECK (kind IN ('BUILTIN', 'EXTERNAL')),
    CONSTRAINT bots_username_format CHECK (
        username ~ '^[a-z][a-z0-9_]{4,31}$' AND username LIKE '%bot'),
    CONSTRAINT bots_description_length CHECK (
        description IS NULL OR char_length(description) <= 512),
    CONSTRAINT bots_metadata_version_positive CHECK (metadata_version > 0),
    CONSTRAINT bots_token_hash_length CHECK (
        token_hash IS NULL OR octet_length(token_hash) = 32),
    CONSTRAINT bots_generation_nonnegative CHECK (
        credential_generation >= 0 AND delivery_generation >= 0),
    CONSTRAINT bots_counters_nonnegative CHECK (
        next_update_id >= 0 AND poll_ack_offset >= 0),
    CONSTRAINT bots_kind_owner CHECK (
        (kind = 'BUILTIN' AND owner_id IS NULL)
        OR (kind = 'EXTERNAL' AND owner_id IS NOT NULL)),
    CONSTRAINT bots_owner_not_self CHECK (owner_id IS NULL OR owner_id <> id)
);

CREATE INDEX idx_bots_owner_created_id ON bots (owner_id, created_at, id);
CREATE INDEX idx_bots_username_id ON bots (username, id);
CREATE INDEX idx_bots_active_username_id ON bots (username, id)
    WHERE deleted_at IS NULL AND enabled;

INSERT INTO bots (id, kind, username, description, enabled, metadata_version)
VALUES
    ('00000000-0000-4000-8000-000000000001', 'BUILTIN', 'helper_bot',
     'Get command help, repeat text and check UTC time.', TRUE, 1),
    ('00000000-0000-4000-8000-000000000002', 'BUILTIN', 'dice_bot',
     'Roll a die with 2 to 100 sides.', TRUE, 1)
ON CONFLICT (id) DO NOTHING;

-- ---------------------------------------------------------------------------
-- 3. Authoritative persistent command definitions
-- ---------------------------------------------------------------------------
CREATE TABLE bot_commands (
    bot_id       UUID NOT NULL REFERENCES bots(id) ON DELETE CASCADE,
    command      VARCHAR(32) NOT NULL,
    description  VARCHAR(256) NOT NULL,
    usage_suffix VARCHAR(128),
    position     INTEGER NOT NULL,
    PRIMARY KEY (bot_id, command),
    CONSTRAINT bot_commands_position_unique UNIQUE (bot_id, position),
    CONSTRAINT bot_commands_command_format CHECK (command ~ '^[a-z0-9_]{1,32}$'),
    CONSTRAINT bot_commands_description_length CHECK (
        char_length(description) BETWEEN 1 AND 256),
    CONSTRAINT bot_commands_usage_suffix_length CHECK (
        usage_suffix IS NULL OR char_length(usage_suffix) <= 128),
    CONSTRAINT bot_commands_position_range CHECK (position BETWEEN 0 AND 99)
);

-- Seed the built-in command metadata exactly as BotCatalog defines it. The
-- server derives "/command@username" + usage_suffix for wire DTOs.
INSERT INTO bot_commands (bot_id, command, description, usage_suffix, position)
VALUES
    ('00000000-0000-4000-8000-000000000001', 'start', 'Meet Helper Bot', '', 0),
    ('00000000-0000-4000-8000-000000000001', 'help', 'Show supported commands', '', 1),
    ('00000000-0000-4000-8000-000000000001', 'echo', 'Repeat your text', ' <text>', 2),
    ('00000000-0000-4000-8000-000000000001', 'time', 'Show message time in UTC', '', 3),
    ('00000000-0000-4000-8000-000000000002', 'start', 'Meet Dice Bot', '', 0),
    ('00000000-0000-4000-8000-000000000002', 'help', 'Show supported commands', '', 1),
    ('00000000-0000-4000-8000-000000000002', 'roll', 'Roll a die (default: 6 sides)', ' [2–100]', 2)
ON CONFLICT (bot_id, command) DO NOTHING;

-- ---------------------------------------------------------------------------
-- 4. Installation epochs and registry FK on conversation_bots
-- ---------------------------------------------------------------------------
ALTER TABLE conversation_bots DROP CONSTRAINT conversation_bots_known_identity;
ALTER TABLE conversation_bots DROP CONSTRAINT IF EXISTS conversation_bots_bot_id_fkey;
ALTER TABLE conversation_bots
    ADD COLUMN installation_epoch UUID NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE conversation_bots
    ADD CONSTRAINT conversation_bots_bot_id_fkey FOREIGN KEY (bot_id) REFERENCES bots(id);
CREATE INDEX idx_conversation_bots_bot_chat
    ON conversation_bots (bot_id, conversation_id);

-- ---------------------------------------------------------------------------
-- 5. Membership epochs on conversation_members
-- ---------------------------------------------------------------------------
ALTER TABLE conversation_members
    ADD COLUMN membership_epoch UUID NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE conversation_members
    DROP CONSTRAINT conversation_members_no_builtin_bots;

-- ---------------------------------------------------------------------------
-- 6. Durable delivery configuration and one-time credential operations
-- ---------------------------------------------------------------------------
CREATE TABLE bot_dispatch_config (
    bot_id                    UUID PRIMARY KEY REFERENCES bots(id) ON DELETE CASCADE,
    mode                      VARCHAR(8) NOT NULL DEFAULT 'POLLING',
    poll_lease_id             UUID,
    poll_lease_until          TIMESTAMPTZ,
    webhook_url               VARCHAR(2048),
    webhook_secret_ciphertext BYTEA,
    webhook_secret_nonce      BYTEA,
    webhook_key_version       INTEGER,
    last_success_at           TIMESTAMPTZ,
    last_error_at             TIMESTAMPTZ,
    last_error_code           VARCHAR(64),
    next_retry_at             TIMESTAMPTZ,
    updated_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT bot_delivery_mode_check CHECK (mode IN ('POLLING', 'WEBHOOK')),
    CONSTRAINT bot_delivery_mode_url CHECK (
        (mode = 'POLLING' AND webhook_url IS NULL)
        OR (mode = 'WEBHOOK' AND webhook_url IS NOT NULL)),
    CONSTRAINT bot_delivery_webhook_url_length CHECK (
        webhook_url IS NULL OR char_length(webhook_url) BETWEEN 1 AND 2048),
    CONSTRAINT bot_delivery_poll_lease_pair CHECK (
        (poll_lease_id IS NULL AND poll_lease_until IS NULL)
        OR (poll_lease_id IS NOT NULL AND poll_lease_until IS NOT NULL)),
    CONSTRAINT bot_delivery_secret_parts CHECK (
        (webhook_secret_ciphertext IS NULL
            AND webhook_secret_nonce IS NULL
            AND webhook_key_version IS NULL)
        OR (webhook_secret_ciphertext IS NOT NULL
            AND webhook_secret_nonce IS NOT NULL
            AND webhook_key_version IS NOT NULL)),
    CONSTRAINT bot_delivery_nonce_length CHECK (
        webhook_secret_nonce IS NULL OR octet_length(webhook_secret_nonce) = 12),
    CONSTRAINT bot_delivery_key_version_positive CHECK (
        webhook_key_version IS NULL OR webhook_key_version > 0)
);

INSERT INTO bot_dispatch_config (bot_id, mode)
VALUES
    ('00000000-0000-4000-8000-000000000001', 'POLLING'),
    ('00000000-0000-4000-8000-000000000002', 'POLLING')
ON CONFLICT (bot_id) DO NOTHING;

CREATE TABLE bot_credential_operations (
    owner_id     UUID NOT NULL REFERENCES users(id),
    operation_id UUID NOT NULL,
    operation    VARCHAR(8) NOT NULL,
    fingerprint  BYTEA NOT NULL,
    bot_id       UUID NOT NULL REFERENCES bots(id),
    generation   BIGINT NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, operation_id),
    CONSTRAINT bot_credential_operations_operation_check CHECK (
        operation IN ('CREATE', 'ROTATE')),
    CONSTRAINT bot_credential_operations_fingerprint_length CHECK (
        octet_length(fingerprint) = 32),
    CONSTRAINT bot_credential_operations_generation_nonnegative CHECK (generation >= 0)
);
CREATE INDEX idx_bot_credential_operations_bot
    ON bot_credential_operations (bot_id);

-- ---------------------------------------------------------------------------
-- 7. Durable bot updates (references/revisions/epochs only; no plaintext)
-- ---------------------------------------------------------------------------
CREATE TABLE bot_updates (
    bot_id                    UUID NOT NULL REFERENCES bots(id) ON DELETE CASCADE,
    update_id                 BIGINT NOT NULL,
    source_message_id         UUID NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    conversation_id           UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    source_sender_id          UUID NOT NULL REFERENCES users(id),
    source_revision           BIGINT NOT NULL,
    installation_epoch        UUID NOT NULL,
    requester_membership_epoch UUID NOT NULL,
    state                     VARCHAR(8) NOT NULL DEFAULT 'READY',
    attempts                  INTEGER NOT NULL DEFAULT 0,
    next_attempt_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_id                  UUID,
    lease_until               TIMESTAMPTZ,
    claim_generation          BIGINT NOT NULL DEFAULT 0,
    drop_reason               VARCHAR(64),
    created_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at                TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (bot_id, update_id),
    CONSTRAINT bot_updates_source_unique UNIQUE (bot_id, source_message_id),
    CONSTRAINT bot_updates_update_id_positive CHECK (update_id >= 1),
    CONSTRAINT bot_updates_source_revision_nonnegative CHECK (source_revision >= 0),
    CONSTRAINT bot_updates_state_check CHECK (
        state IN ('READY', 'CLAIMED', 'ACKED', 'DROPPED')),
    CONSTRAINT bot_updates_attempts_nonnegative CHECK (attempts >= 0),
    CONSTRAINT bot_updates_claim_generation_nonnegative CHECK (claim_generation >= 0),
    CONSTRAINT bot_updates_expiry_after_created CHECK (expires_at > created_at),
    CONSTRAINT bot_updates_lease_pair CHECK (
        (lease_id IS NULL AND lease_until IS NULL)
        OR (lease_id IS NOT NULL AND lease_until IS NOT NULL)),
    CONSTRAINT bot_updates_claimed_lease CHECK (
        state <> 'CLAIMED' OR (lease_id IS NOT NULL AND lease_until IS NOT NULL))
);

CREATE INDEX idx_bot_updates_bot_state_id
    ON bot_updates (bot_id, state, update_id);
CREATE INDEX idx_bot_updates_ready_next
    ON bot_updates (bot_id, next_attempt_at, update_id)
    WHERE state = 'READY';
CREATE INDEX idx_bot_updates_expires ON bot_updates (expires_at);
CREATE INDEX idx_bot_updates_source ON bot_updates (source_message_id);

-- ---------------------------------------------------------------------------
-- 8. Generic BOT credential/roster/contact/block/installation guards
-- ---------------------------------------------------------------------------

-- Every credential-like child row must reference a HUMAN parent. The
-- referenced parent is locked FOR SHARE in the same statement so a concurrent
-- relationship write cannot race the kind read.
CREATE OR REPLACE FUNCTION guard_human_user_reference() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    kind VARCHAR(8);
BEGIN
    SELECT account_kind INTO kind FROM users WHERE id = NEW.user_id FOR SHARE;
    IF kind = 'BOT' THEN
        RAISE EXCEPTION '% cannot reference BOT account %', TG_TABLE_NAME, NEW.user_id
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER refresh_tokens_no_bot_account
    BEFORE INSERT OR UPDATE OF user_id ON refresh_tokens
    FOR EACH ROW EXECUTE FUNCTION guard_human_user_reference();
CREATE TRIGGER email_otps_no_bot_account
    BEFORE INSERT OR UPDATE OF user_id ON email_otps
    FOR EACH ROW EXECUTE FUNCTION guard_human_user_reference();
CREATE TRIGGER user_identities_no_bot_account
    BEFORE INSERT OR UPDATE OF user_id ON user_identities
    FOR EACH ROW EXECUTE FUNCTION guard_human_user_reference();
CREATE TRIGGER user_device_tokens_no_bot_account
    BEFORE INSERT OR UPDATE OF user_id ON user_device_tokens
    FOR EACH ROW EXECUTE FUNCTION guard_human_user_reference();
CREATE TRIGGER e2ee_devices_no_bot_account
    BEFORE INSERT OR UPDATE OF user_id ON e2ee_devices
    FOR EACH ROW EXECUTE FUNCTION guard_human_user_reference();

CREATE OR REPLACE FUNCTION guard_human_owner_reference() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    kind VARCHAR(8);
BEGIN
    SELECT account_kind INTO kind FROM users WHERE id = NEW.owner_id FOR SHARE;
    IF kind = 'BOT' THEN
        RAISE EXCEPTION '% cannot reference BOT owner %', TG_TABLE_NAME, NEW.owner_id
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER bot_credential_operations_no_bot_owner
    BEFORE INSERT OR UPDATE OF owner_id ON bot_credential_operations
    FOR EACH ROW EXECUTE FUNCTION guard_human_owner_reference();

-- Human roster rows never accept a BOT account. Suspended HUMANS keep the
-- existing relationship policy because only account_kind is checked.
CREATE OR REPLACE FUNCTION guard_human_conversation_member() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    kind VARCHAR(8);
BEGIN
    SELECT account_kind INTO kind FROM users WHERE id = NEW.user_id FOR SHARE;
    IF kind = 'BOT' THEN
        RAISE EXCEPTION 'conversation_members_no_builtin_bots: conversation_members cannot reference BOT account %', NEW.user_id
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER conversation_members_no_bot_account
    BEFORE INSERT OR UPDATE OF user_id ON conversation_members
    FOR EACH ROW EXECUTE FUNCTION guard_human_conversation_member();

-- Contacts and blocks have two user parents. Lock both parents FOR SHARE in
-- sorted UUID order before validating either side; FOR SHARE conflicts with
-- the sorted FOR NO KEY UPDATE writers used by block/unblock.
CREATE OR REPLACE FUNCTION guard_human_relationship() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    first_id UUID;
    second_id UUID;
    parent RECORD;
BEGIN
    IF TG_TABLE_NAME = 'contacts' THEN
        first_id := NEW.owner_id;
        second_id := NEW.contact_user_id;
    ELSE
        first_id := NEW.blocker_id;
        second_id := NEW.blocked_id;
    END IF;

    FOR parent IN
        SELECT id, account_kind FROM users
        WHERE id IN (first_id, second_id)
        ORDER BY id
        FOR SHARE
    LOOP
        IF parent.account_kind = 'BOT' THEN
            RAISE EXCEPTION '% cannot reference BOT account %', TG_TABLE_NAME, parent.id
                USING ERRCODE = '23514';
        END IF;
    END LOOP;
    RETURN NEW;
END;
$$;

CREATE TRIGGER contacts_no_bot_account
    BEFORE INSERT OR UPDATE OF owner_id, contact_user_id ON contacts
    FOR EACH ROW EXECUTE FUNCTION guard_human_relationship();
CREATE TRIGGER user_blocks_no_bot_account
    BEFORE INSERT OR UPDATE OF blocker_id, blocked_id ON user_blocks
    FOR EACH ROW EXECUTE FUNCTION guard_human_relationship();

-- A bot registry row must reference a BOT user and, when present, a HUMAN
-- owner. Identity fields are immutable once created.
CREATE OR REPLACE FUNCTION guard_bot_registry_row() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    parent_ids UUID[];
    parent RECORD;
BEGIN
    IF TG_OP = 'UPDATE' AND (
        NEW.id <> OLD.id
        OR NEW.kind <> OLD.kind
        OR NEW.username <> OLD.username
        OR NEW.owner_id IS DISTINCT FROM OLD.owner_id)
    THEN
        RAISE EXCEPTION 'bots id, kind, username and owner_id are immutable'
            USING ERRCODE = '23514';
    END IF;

    parent_ids := ARRAY(
        SELECT DISTINCT x
        FROM unnest(ARRAY[NEW.id, NEW.owner_id]) AS t(x)
        WHERE x IS NOT NULL
        ORDER BY x);

    FOR parent IN
        SELECT id, account_kind FROM users
        WHERE id = ANY(parent_ids)
        ORDER BY id
        FOR SHARE
    LOOP
        IF parent.id = NEW.id AND parent.account_kind IS DISTINCT FROM 'BOT' THEN
            RAISE EXCEPTION 'bots.id % must reference a BOT account', NEW.id
                USING ERRCODE = '23514';
        END IF;
        IF NEW.owner_id IS NOT NULL AND parent.id = NEW.owner_id
                AND parent.account_kind IS DISTINCT FROM 'HUMAN' THEN
            RAISE EXCEPTION 'bots.owner_id % must reference a HUMAN account', NEW.owner_id
                USING ERRCODE = '23514';
        END IF;
    END LOOP;
    RETURN NEW;
END;
$$;

CREATE TRIGGER bots_registry_guard
    BEFORE INSERT OR UPDATE OF id, kind, username, owner_id ON bots
    FOR EACH ROW EXECUTE FUNCTION guard_bot_registry_row();

-- Registered installations: lock bot and installer parents sorted FOR SHARE,
-- require a registered BOT and a HUMAN installer. Tombstoned/unavailable bots
-- remain referenceable so they can be removed from conversations later.
CREATE OR REPLACE FUNCTION guard_conversation_bot_installation() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    parent_ids UUID[];
    parent RECORD;
BEGIN
    parent_ids := ARRAY(
        SELECT DISTINCT x
        FROM unnest(ARRAY[NEW.bot_id, NEW.installed_by]) AS t(x)
        WHERE x IS NOT NULL
        ORDER BY x);

    FOR parent IN
        SELECT id, account_kind FROM users
        WHERE id = ANY(parent_ids)
        ORDER BY id
        FOR SHARE
    LOOP
        IF parent.id = NEW.bot_id AND parent.account_kind IS DISTINCT FROM 'BOT' THEN
            RAISE EXCEPTION 'conversation_bots.bot_id % must reference a BOT account', NEW.bot_id
                USING ERRCODE = '23514';
        END IF;
        IF NEW.installed_by IS NOT NULL AND parent.id = NEW.installed_by
                AND parent.account_kind IS DISTINCT FROM 'HUMAN' THEN
            RAISE EXCEPTION 'conversation_bots.installed_by % must reference a HUMAN account',
                NEW.installed_by USING ERRCODE = '23514';
        END IF;
    END LOOP;

    IF NOT EXISTS (SELECT 1 FROM bots WHERE id = NEW.bot_id) THEN
        RAISE EXCEPTION 'conversation_bots.bot_id % is not a registered bot', NEW.bot_id
            USING ERRCODE = '23503';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER conversation_bots_registry_guard
    BEFORE INSERT OR UPDATE OF bot_id, installed_by ON conversation_bots
    FOR EACH ROW EXECUTE FUNCTION guard_conversation_bot_installation();
