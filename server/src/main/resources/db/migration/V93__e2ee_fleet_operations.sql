-- V93: E2EE fleet operations.
--
-- Device revocation provenance (which administrator revoked a key and why),
-- the last policy-update reason on the singleton settings row, and an
-- append-only history of every successful E2EE policy update with before/after
-- JSONB snapshots. Additive-only; no key material or message content is
-- stored here (devices remain public keys, history stores policy metadata).

ALTER TABLE e2ee_devices
    ADD COLUMN revoked_by UUID NULL,
    ADD COLUMN revoke_reason VARCHAR(500) NULL;

ALTER TABLE e2ee_devices
    ADD CONSTRAINT chk_e2ee_devices_revoke_reason_len
        CHECK (revoke_reason IS NULL OR char_length(revoke_reason) <= 500);

-- Global roster ordering: active first, then newest.
CREATE INDEX IF NOT EXISTS idx_e2ee_devices_roster
    ON e2ee_devices ((revoked_at IS NOT NULL), created_at DESC, id);

ALTER TABLE e2ee_settings
    ADD COLUMN updated_reason VARCHAR(500) NULL;

CREATE TABLE e2ee_policy_history (
    id          BIGSERIAL   PRIMARY KEY,
    revision    BIGINT      NOT NULL,
    actor_id    UUID        NOT NULL,
    actor_role  VARCHAR(32) NOT NULL,
    before      JSONB       NOT NULL,
    after       JSONB       NOT NULL,
    reason      VARCHAR(500) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_e2ee_policy_history_created
    ON e2ee_policy_history (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_e2ee_policy_history_actor
    ON e2ee_policy_history (actor_id, id DESC);
