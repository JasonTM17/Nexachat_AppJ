-- V101: admin bot governance provenance.
-- Administrators can quarantine an abusive or compromised external bot without
-- deleting owner history. The block is distinct from the owner's own enabled
-- switch so an owner cannot clear an administrative block through PATCH /bots/me.

ALTER TABLE bots
    ADD COLUMN admin_disabled_at TIMESTAMPTZ,
    ADD COLUMN admin_disabled_by UUID REFERENCES users(id),
    ADD COLUMN admin_disabled_reason VARCHAR(500);

ALTER TABLE bots ADD CONSTRAINT bots_admin_disable_fields CHECK (
    (admin_disabled_at IS NULL
        AND admin_disabled_by IS NULL
        AND admin_disabled_reason IS NULL)
    OR (admin_disabled_at IS NOT NULL
        AND admin_disabled_by IS NOT NULL
        AND admin_disabled_reason IS NOT NULL
        AND char_length(admin_disabled_reason) BETWEEN 1 AND 500)
);

CREATE INDEX idx_bots_admin_disabled
    ON bots (admin_disabled_at)
    WHERE admin_disabled_at IS NOT NULL;
