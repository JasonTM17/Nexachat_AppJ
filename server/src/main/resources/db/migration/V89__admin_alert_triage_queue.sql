-- V89: alert triage completion and unified moderation queue support.
-- Additive-only: existing message_alerts/alert_notes rows keep their data and
-- constraints. resolution_reason records the reason of the latest triage
-- transition (cleared when an alert is re-opened); assignment_revision guards
-- optimistic PATCH /alerts/{id}/assignment updates.

ALTER TABLE message_alerts
    ADD COLUMN IF NOT EXISTS resolution_reason VARCHAR(500),
    ADD COLUMN IF NOT EXISTS assignment_revision BIGINT NOT NULL DEFAULT 0;

-- Assignee picker ("my alerts"), unassigned filtering and date-range queue reads.
CREATE INDEX IF NOT EXISTS idx_message_alerts_assignee
    ON message_alerts (assignee_id, status, created_at DESC, id DESC)
    WHERE assignee_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_message_alerts_created_id
    ON message_alerts (created_at DESC, id DESC);

-- Unified moderation queue: newest-first date range and assignee filters over
-- abuse reports (safety + feed targets share the reports table).
CREATE INDEX IF NOT EXISTS idx_reports_created_id
    ON reports (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_reports_assignee_created
    ON reports (assignee_id, created_at DESC, id DESC)
    WHERE assignee_id IS NOT NULL;
