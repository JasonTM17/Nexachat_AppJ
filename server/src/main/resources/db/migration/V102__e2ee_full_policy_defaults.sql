-- V102: enable the complete E2EE runtime policy by default.
--
-- The admin control plane (V84/V93) is the authoritative runtime switch for
-- E2EE rollout; clients including release builds honor its explicit overrides
-- via GET /api/v1/e2ee/policy and GET /api/v1/conversations/{id}/e2ee.
-- Fresh and existing installs therefore start with every policy control on:
--   * allow new E2EE activations (explicit DB override of the env fallback)
--   * require signed E2EE v2 for new activations
--   * show the Android encryption settings UI on compatible apps
--   * allow the maximum 20 active devices per user
--
-- This is a policy-only update: no key material, ciphertext or conversation
-- rows are read or changed. Administrators can still adjust or emergency
-- disable policy later through the audited admin endpoints.

UPDATE e2ee_settings
SET activation_enabled  = TRUE,
    require_v2          = TRUE,
    settings_ui_enabled = TRUE,
    max_active_devices  = 20,
    revision            = revision + 1,
    updated_by          = NULL,
    updated_at          = now(),
    updated_reason      = 'Enable full E2EE policy by default'
WHERE id = 1;
