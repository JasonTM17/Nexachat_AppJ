-- V90: admin role model (AUDITOR / SUPPORT), staff MFA (TOTP) and short-lived
-- single-use step-up tokens for dangerous admin console actions.
--
-- Staff matrix:
--   ADMIN     - full console including dangerous mutations (with step-up).
--   MODERATOR - existing moderation capabilities (no role changes / E2EE /
--               social settings / config mutations).
--   AUDITOR   - read-only GETs across the admin console (audit list included)
--               but never content reveals, exports or mutations.
--   SUPPORT   - read-only plus alert notes and force-logout of plain USER
--               accounts.
--
-- Recovery codes and TOTP secrets never leave the server in plaintext:
-- secrets are AES-GCM encrypted with a key derived from the server JWT secret,
-- recovery codes are stored as SHA-256 hashes and step-up tokens are stored as
-- SHA-256 hashes bound to actor + purpose + access-token version + session.

ALTER TABLE users DROP CONSTRAINT IF EXISTS users_role_check;
ALTER TABLE users ADD CONSTRAINT users_role_check
    CHECK (role IN ('USER', 'MODERATOR', 'ADMIN', 'AUDITOR', 'SUPPORT'));

CREATE TABLE admin_mfa_credentials (
    user_id           UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    totp_secret       TEXT        NOT NULL,
    totp_confirmed_at TIMESTAMPTZ,
    last_used_step    BIGINT      CHECK (last_used_step IS NULL OR last_used_step > 0),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE admin_mfa_recovery_codes (
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash  CHAR(64)    NOT NULL,
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, code_hash)
);

CREATE TABLE admin_step_up_tokens (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    token_hash           CHAR(64)    NOT NULL UNIQUE,
    actor_id             UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose              VARCHAR(40) NOT NULL,
    access_token_version BIGINT      NOT NULL,
    session_binding      VARCHAR(128) NOT NULL,
    issued_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at           TIMESTAMPTZ NOT NULL,
    consumed_at          TIMESTAMPTZ,
    ip                   VARCHAR(45),
    CHECK (expires_at > issued_at)
);

CREATE INDEX idx_admin_step_up_tokens_actor
    ON admin_step_up_tokens (actor_id, expires_at);
CREATE INDEX idx_admin_step_up_tokens_expires
    ON admin_step_up_tokens (expires_at);
