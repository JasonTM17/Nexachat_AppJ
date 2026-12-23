-- V88: admin report workflow.
--
-- Reports gain resolution provenance (who/when/why + an optimistic revision
-- independent from assignment_revision), an updated_at watermark, and a
-- per-report event timeline used for resolution events and staff notes.
-- account_notes gains the same hide provenance already carried by
-- public_posts/public_comments so note moderation is attributable.

ALTER TABLE reports
    ADD COLUMN IF NOT EXISTS resolved_by UUID,
    ADD COLUMN IF NOT EXISTS resolved_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS resolution_reason VARCHAR(500),
    ADD COLUMN IF NOT EXISTS resolution_revision BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

ALTER TABLE reports
    ADD CONSTRAINT reports_resolution_revision_nonnegative CHECK (resolution_revision >= 0);

CREATE TABLE report_events (
    id         BIGSERIAL    PRIMARY KEY,
    report_id  UUID         NOT NULL REFERENCES reports(id) ON DELETE CASCADE,
    actor_id   UUID,
    kind       VARCHAR(32)  NOT NULL,
    body       TEXT,
    detail     JSONB,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_report_events_report_id_id ON report_events (report_id, id);

ALTER TABLE account_notes
    ADD COLUMN IF NOT EXISTS hidden_by UUID,
    ADD COLUMN IF NOT EXISTS hidden_reason VARCHAR(500);
