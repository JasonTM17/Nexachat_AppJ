-- V92: admin runtime settings for the Ops/Release dashboard.
--
-- A generic key/value table keyed by a short setting name. Each row carries
-- its own optimistic-concurrency revision and audit metadata (updated_by,
-- updated_at). Known keys:
--   alert_pipeline  {"enabled": bool, "dryRun": bool, "referenceOnly": bool}
--   expected_release {"sha": string|null, "version": string|null, "tag": string|null}
--
-- Rows are intentionally not seeded: an absent key means "inherit the
-- AdminProperties / app environment default" (revision 0), preserving the
-- existing env-driven behavior until an ADMIN explicitly overrides it.

CREATE TABLE admin_runtime_settings (
    key         VARCHAR(64)  PRIMARY KEY,
    value       JSONB        NOT NULL,
    revision    BIGINT       NOT NULL DEFAULT 1 CHECK (revision >= 0),
    updated_by  UUID         NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
