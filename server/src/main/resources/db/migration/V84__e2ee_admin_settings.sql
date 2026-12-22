-- V84: runtime admin-controlled E2EE policy settings.
--
-- A single row lets ADMIN operators manage E2EE rollout, signed-v2
-- enforcement, Android UI visibility and the per-user active device limit
-- without restarting servers or rebuilding clients.
--
-- NULL on activation_enabled means "inherit nexachat.e2ee.v1-activation-enabled"
-- so fresh deployments and existing default-off / opted-in tests keep their
-- exact env-driven behavior until an administrator explicitly overrides it.
-- NULL on settings_ui_enabled keeps the client settings entry hidden by
-- default until an administrator turns it on.

CREATE TABLE e2ee_settings (
    id                    SMALLINT    PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    revision              BIGINT      NOT NULL DEFAULT 1 CHECK (revision >= 0),
    activation_enabled    BOOLEAN     NULL,
    require_v2            BOOLEAN     NOT NULL DEFAULT FALSE,
    settings_ui_enabled   BOOLEAN     NULL,
    max_active_devices    INTEGER     NOT NULL DEFAULT 10 CHECK (max_active_devices BETWEEN 1 AND 20),
    updated_by            UUID        NULL,
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO e2ee_settings
    (id, revision, activation_enabled, require_v2, settings_ui_enabled, max_active_devices)
VALUES
    (1, 1, NULL, FALSE, NULL, 10);
