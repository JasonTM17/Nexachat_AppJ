-- V94: staff passkeys (WebAuthn) for MFA self-service and step-up re-authentication.
--
-- Credentials are soft-revoked: cancelled rows stay for audit/forensics and the
-- active lookup filters `revoked_at IS NULL`. `credential_id` (base64url, no
-- padding of the raw WebAuthn credential id) is globally unique; a revoked
-- credential owned by the same staff member is re-activated by a fresh
-- registration ceremony instead of creating a duplicate row.
--
-- Challenges are single-use and bound to actor + purpose (+ step-up purpose) +
-- the same session binding (access-token jti or issue instant) used by
-- admin_step_up_tokens. They are consumed atomically before verification so a
-- failed ceremony cannot be replayed. `purpose` is REGISTER for enrollment and
-- STEP_UP for step-up assertions; `step_up_purpose` is one of the
-- AdminStepUpService purposes (ROLE_CHANGE, USER_SUSPEND, E2EE_ADMIN,
-- SOCIAL_SETTINGS, CONTENT_REVEAL).

CREATE TABLE admin_webauthn_credentials (
    id              UUID PRIMARY KEY,
    user_id         UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    credential_id   VARCHAR(1400) NOT NULL UNIQUE,
    public_key_cose BYTEA         NOT NULL CHECK (octet_length(public_key_cose) BETWEEN 1 AND 4096),
    sign_count      BIGINT        NOT NULL DEFAULT 0 CHECK (sign_count >= 0),
    transports      VARCHAR(64),
    aaguid          UUID,
    label           VARCHAR(100),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    last_used_at    TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ,
    revoked_by      UUID REFERENCES users (id) ON DELETE SET NULL,
    CHECK (revoked_by IS NULL OR revoked_at IS NOT NULL)
);

CREATE INDEX idx_admin_webauthn_credentials_active_user
    ON admin_webauthn_credentials (user_id, created_at)
    WHERE revoked_at IS NULL;
CREATE INDEX idx_admin_webauthn_credentials_user
    ON admin_webauthn_credentials (user_id);

CREATE TABLE admin_webauthn_challenges (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose         VARCHAR(16)  NOT NULL CHECK (purpose IN ('REGISTER', 'STEP_UP')),
    challenge       VARCHAR(255) NOT NULL UNIQUE,
    step_up_purpose VARCHAR(40),
    session_binding VARCHAR(128) NOT NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,
    consumed_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (expires_at > created_at),
    CHECK ((purpose = 'REGISTER' AND step_up_purpose IS NULL)
        OR (purpose = 'STEP_UP' AND step_up_purpose IS NOT NULL))
);

CREATE INDEX idx_admin_webauthn_challenges_user_purpose
    ON admin_webauthn_challenges (user_id, purpose, expires_at);
CREATE INDEX idx_admin_webauthn_challenges_expires
    ON admin_webauthn_challenges (expires_at);
