ALTER TABLE account_notes
    ADD COLUMN hidden_at TIMESTAMPTZ,
    ADD COLUMN report_version UUID NOT NULL DEFAULT gen_random_uuid();

-- Bind a report to the note the reader saw, including edits by the outgoing app version.
CREATE FUNCTION rotate_note_report_version() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    NEW.report_version := gen_random_uuid();
    RETURN NEW;
END;
$$;
CREATE TRIGGER rotate_note_report_version BEFORE UPDATE ON account_notes
    FOR EACH ROW WHEN (OLD.id IS DISTINCT FROM NEW.id OR OLD.revision IS DISTINCT FROM NEW.revision)
    EXECUTE FUNCTION rotate_note_report_version();

ALTER TABLE social_settings
    ADD COLUMN short_videos_visible BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE reports DROP CONSTRAINT reports_target_type_check;
ALTER TABLE reports ADD CONSTRAINT reports_target_type_check
    CHECK (target_type IN ('USER', 'MESSAGE', 'CONVERSATION', 'POST', 'COMMENT', 'NOTE'));

ALTER TABLE reports
    ALTER COLUMN message_snapshot TYPE VARCHAR(1024),
    ADD COLUMN note_author_id UUID,
    ADD COLUMN note_revision INTEGER,
    ADD COLUMN short_video BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN assignee_id UUID REFERENCES users (id) ON DELETE SET NULL,
    ADD COLUMN assignment_revision BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT reports_note_evidence_check CHECK (
        (target_type = 'NOTE' AND note_author_id IS NOT NULL AND note_revision IS NOT NULL AND note_revision > 0)
        OR (target_type <> 'NOTE' AND note_author_id IS NULL AND note_revision IS NULL));

DROP INDEX idx_reports_open_dedupe;
CREATE UNIQUE INDEX idx_reports_open_dedupe ON reports (reporter_id, target_type, target_id)
    WHERE status = 'OPEN' AND target_type <> 'NOTE';
CREATE UNIQUE INDEX idx_reports_note_open_dedupe ON reports (reporter_id, target_id, note_revision)
    WHERE status = 'OPEN' AND target_type = 'NOTE';

-- Classify existing reports, including reported comments under a short clip.
-- Uploads without a verified duration stay in the normal feed.
UPDATE reports report SET short_video = TRUE
FROM reports source
LEFT JOIN public_comments comment ON source.target_type = 'COMMENT' AND comment.id = source.target_id
JOIN public_posts post ON post.id = CASE WHEN source.target_type = 'POST' THEN source.target_id ELSE comment.post_id END
JOIN public_images video ON video.id = post.image_id
WHERE report.id = source.id AND video.mime_type = 'video/mp4'
  AND video.video_duration_ms BETWEEN 1 AND 90000;

-- Classify future inserts, including V54 application instances still serving during rollout.
CREATE FUNCTION classify_short_video_report() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.target_type IN ('POST', 'COMMENT') THEN
        SELECT EXISTS (
            SELECT 1 FROM public_posts post
            JOIN public_images video ON video.id = post.image_id
            WHERE post.id = CASE WHEN NEW.target_type = 'POST' THEN NEW.target_id ELSE
                                      (SELECT post_id FROM public_comments WHERE id = NEW.target_id) END
              AND video.mime_type = 'video/mp4' AND video.video_duration_ms BETWEEN 1 AND 90000
        ) INTO NEW.short_video;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER classify_short_video_report BEFORE INSERT ON reports
    FOR EACH ROW EXECUTE FUNCTION classify_short_video_report();

CREATE INDEX idx_reports_short_video ON reports (status, created_at DESC, id DESC) WHERE short_video;
CREATE INDEX idx_reports_social_assignee ON reports (assignee_id, status, created_at DESC, id DESC)
    WHERE target_type IN ('POST', 'COMMENT', 'NOTE');
