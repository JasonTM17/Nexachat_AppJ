-- V85: indexes supporting admin investigation, abuse-report triage,
-- inbox ordering, user prefix search and dashboard presence KPIs.
-- Additive-only. Regular CREATE INDEX matches V82: the messages/users tables
-- are still small enough that a brief build lock is acceptable, while
-- CONCURRENTLY is not allowed inside Flyway's transactional migrations.

-- Per-account message monitoring (ORDER BY seq DESC) and activity history.
CREATE INDEX IF NOT EXISTS idx_messages_sender_seq
    ON messages (sender_id, seq DESC)
    WHERE type <> 'SYSTEM';

CREATE INDEX IF NOT EXISTS idx_messages_sender_created
    ON messages (sender_id, created_at DESC, id DESC);

-- General abuse-report queue (USER / MESSAGE / CONVERSATION) and the
-- per-user report branches of admin activity history.
CREATE INDEX IF NOT EXISTS idx_reports_target_status_created
    ON reports (target_type, status, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_reports_target_created
    ON reports (target_type, target_id, created_at DESC, id DESC);

-- Case-insensitive display-name prefix search (LOWER(display_name) LIKE ?||'%').
CREATE INDEX IF NOT EXISTS idx_users_display_name_lower
    ON users (LOWER(display_name) text_pattern_ops);

-- Admin overview active-user counts.
CREATE INDEX IF NOT EXISTS idx_users_last_seen_active
    ON users (last_seen_at)
    WHERE deleted_at IS NULL;

-- Inbox membership listing (archived + pinned ordering).
CREATE INDEX IF NOT EXISTS idx_conversation_members_inbox
    ON conversation_members (user_id, archived, pinned DESC);
