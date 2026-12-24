package com.nexachat.admin.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import com.nexachat.admin.model.AlertCategory;
import com.nexachat.admin.model.AlertSeverity;
import com.nexachat.admin.model.AlertStatus;
import com.nexachat.admin.service.AdminAuditService;
/**
 * {@code message_alerts} and {@code alert_notes} access. One alert per
 * (message, category); the UNIQUE constraint is the dedup contract — a
 * replayed send event can never produce a second row.
 */
@Repository
public class AlertRepository {

    private final JdbcTemplate jdbcTemplate;

    public AlertRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record AlertRow(UUID id, UUID messageId, UUID conversationId, UUID senderId,
                           long messageSeq, String category, String severity,
                           List<UUID> matchedRuleIds, String snippet, boolean snippetTombstoned,
                           String status, UUID assigneeId, Instant assignedAt,
                           UUID resolvedBy, Instant resolvedAt, boolean escalated,
                           boolean dryRun, Instant createdAt, Instant updatedAt,
                           String resolutionReason, long assignmentRevision, String assigneeName) {
        /** Legacy shape for callers/tests that predate triage metadata. */
        public AlertRow(UUID id, UUID messageId, UUID conversationId, UUID senderId,
                        long messageSeq, String category, String severity,
                        List<UUID> matchedRuleIds, String snippet, boolean snippetTombstoned,
                        String status, UUID assigneeId, Instant assignedAt,
                        UUID resolvedBy, Instant resolvedAt, boolean escalated,
                        boolean dryRun, Instant createdAt, Instant updatedAt) {
            this(id, messageId, conversationId, senderId, messageSeq, category, severity,
                    matchedRuleIds, snippet, snippetTombstoned, status, assigneeId, assignedAt,
                    resolvedBy, resolvedAt, escalated, dryRun, createdAt, updatedAt,
                    null, 0L, null);
        }
    }

    public record NoteRow(long id, UUID alertId, UUID authorId, String authorName,
                          String body, Instant createdAt) {
        /** Legacy shape without the joined author display name. */
        public NoteRow(long id, UUID alertId, UUID authorId, String body, Instant createdAt) {
            this(id, alertId, authorId, null, body, createdAt);
        }
    }

    /**
     * Re-checks privacy and liveness at drain time: the message must still be
     * a live, non-suppressed, non-E2EE text row and its sender must not have
     * opted the conversation out of analysis.
     */
    public boolean isMessageScannable(UUID messageId, UUID conversationId, UUID senderId) {
        Boolean scannable = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM messages m
                    WHERE m.id = ? AND m.conversation_id = ? AND m.sender_id = ?
                      AND m.deleted_at IS NULL
                      AND (m.expires_at IS NULL OR m.expires_at > now())
                      AND m.encryption IS NULL AND NOT m.peer_suppressed
                      AND NOT EXISTS (SELECT 1 FROM conversations c WHERE c.id = m.conversation_id AND c.e2ee_enabled)
                      AND m.type = 'TEXT' AND m.content IS NOT NULL
                      AND NOT EXISTS (
                          SELECT 1 FROM conversation_ai_opt_outs o
                          WHERE o.conversation_id = m.conversation_id
                            AND o.user_id = m.sender_id)
                )
                """, Boolean.class, messageId, conversationId, senderId);
        return Boolean.TRUE.equals(scannable);
    }

    /**
     * Inserts one alert for a category match. {@code rescan=false} (fresh
     * send) uses {@code DO NOTHING} so a replayed event is a strict no-op;
     * {@code rescan=true} (edited message) refreshes the stored match data
     * and re-opens a previously closed alert, since the content changed.
     *
     * <p>The INSERT is conditional on the message still being scannable at
     * write time (live non-suppressed non-E2EE TEXT, sender not opted out) so
     * a delete, recall, suppression or opt-out racing the queue drain can
     * never persist an alert snippet.
     *
     * @return true when a row was inserted or refreshed
     */
    public boolean insertAlert(UUID messageId, UUID conversationId, UUID senderId, long seq,
                               String category, String severity, List<UUID> ruleIds,
                               String snippet, boolean dryRun, boolean rescan) {
        String ruleIdArray = ruleIds.stream().map(UUID::toString)
                .collect(Collectors.joining(",", "{", "}"));
        String guard = """
                WHERE EXISTS (
                    SELECT 1 FROM messages m
                    WHERE m.id = ? AND m.conversation_id = ? AND m.sender_id = ?
                      AND m.deleted_at IS NULL
                      AND (m.expires_at IS NULL OR m.expires_at > now())
                      AND m.encryption IS NULL AND NOT m.peer_suppressed
                      AND m.type = 'TEXT' AND m.content IS NOT NULL
                      AND NOT EXISTS (
                          SELECT 1 FROM conversation_ai_opt_outs o
                          WHERE o.conversation_id = m.conversation_id
                            AND o.user_id = m.sender_id)
                )
                """;
        int changed;
        if (rescan) {
            changed = jdbcTemplate.update("""
                    INSERT INTO message_alerts
                        (message_id, conversation_id, sender_id, message_seq, category, severity,
                         matched_rule_ids, snippet, status, dry_run)
                    SELECT ?, ?, ?, ?, ?, ?, ?::uuid[], ?, 'OPEN', ?
                    """ + guard + """
                    ON CONFLICT (message_id, category) DO UPDATE SET
                        severity = EXCLUDED.severity,
                        matched_rule_ids = EXCLUDED.matched_rule_ids,
                        snippet = EXCLUDED.snippet,
                        snippet_tombstoned = FALSE,
                        status = CASE WHEN message_alerts.status IN ('RESOLVED', 'DISMISSED')
                                      THEN 'OPEN' ELSE message_alerts.status END,
                        resolved_by = CASE WHEN message_alerts.status IN ('RESOLVED', 'DISMISSED')
                                           THEN NULL ELSE message_alerts.resolved_by END,
                        resolved_at = CASE WHEN message_alerts.status IN ('RESOLVED', 'DISMISSED')
                                           THEN NULL ELSE message_alerts.resolved_at END,
                        resolution_reason = CASE WHEN message_alerts.status IN ('RESOLVED', 'DISMISSED')
                                                 THEN NULL ELSE message_alerts.resolution_reason END,
                        updated_at = now()
                    """,
                    messageId, conversationId, senderId, seq, category, severity,
                    ruleIdArray, snippet, dryRun,
                    messageId, conversationId, senderId);
        } else {
            changed = jdbcTemplate.update("""
                    INSERT INTO message_alerts
                        (message_id, conversation_id, sender_id, message_seq, category, severity,
                         matched_rule_ids, snippet, status, dry_run)
                    SELECT ?, ?, ?, ?, ?, ?, ?::uuid[], ?, 'OPEN', ?
                    """ + guard + """
                    ON CONFLICT (message_id, category) DO NOTHING
                    """,
                    messageId, conversationId, senderId, seq, category, severity,
                    ruleIdArray, snippet, dryRun,
                    messageId, conversationId, senderId);
        }
        return changed > 0;
    }

    public Optional<AlertRow> findById(UUID alertId) {
        return jdbcTemplate.query(SELECT + " WHERE a.id = ?",
                this::map, alertId).stream().findFirst();
    }

    /** Filtered queue page: worst severity first, then newest. */
    public AdminAuditService.Page<AlertRow> search(String status, String severity, String category,
                                                 UUID assigneeId, boolean unassigned,
                                                 Instant from, Instant to, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            // Parsed against the enum so a typo is a 400, not an empty page.
            where.append(" AND a.status = ?");
            params.add(AlertStatus.parse(status).name());
        }
        if (severity != null && !severity.isBlank()) {
            where.append(" AND a.severity = ?");
            params.add(AlertSeverity.parse(severity).name());
        }
        if (category != null && !category.isBlank()) {
            where.append(" AND a.category = ?");
            params.add(AlertCategory.parse(category).name());
        }
        if (unassigned) {
            where.append(" AND a.assignee_id IS NULL");
        } else if (assigneeId != null) {
            where.append(" AND a.assignee_id = ?");
            params.add(assigneeId);
        }
        if (from != null) {
            where.append(" AND a.created_at >= ?");
            params.add(utc(from));
        }
        if (to != null) {
            where.append(" AND a.created_at <= ?");
            params.add(utc(to));
        }
        Long total = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_alerts a" + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add((long) page * size);
        List<AlertRow> items = jdbcTemplate.query(SELECT + where + """
                 ORDER BY CASE a.severity
                              WHEN 'CRITICAL' THEN 4 WHEN 'HIGH' THEN 3
                              WHEN 'MEDIUM' THEN 2 ELSE 1 END DESC,
                          a.created_at DESC, a.id
                 LIMIT ? OFFSET ?
                """, this::map, pageParams.toArray());
        long totalCount = total == null ? 0 : total;
        return new AdminAuditService.Page<>(items, page, size, totalCount,
                (long) (page + 1) * size < totalCount);
    }

    public List<NoteRow> notes(UUID alertId) {
        return jdbcTemplate.query("""
                SELECT n.id, n.alert_id, n.author_id, u.display_name AS author_name,
                       n.body, n.created_at
                FROM alert_notes n
                LEFT JOIN users u ON u.id = n.author_id
                WHERE n.alert_id = ? ORDER BY n.id
                """,
                (rs, rowNum) -> new NoteRow(rs.getLong("id"),
                        rs.getObject("alert_id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("author_name"),
                        rs.getString("body"),
                        rs.getTimestamp("created_at").toInstant()),
                alertId);
    }

    public void addNote(UUID alertId, UUID authorId, String body) {
        jdbcTemplate.update(
                "INSERT INTO alert_notes (alert_id, author_id, body) VALUES (?, ?, ?)",
                alertId, authorId, body);
    }

    public void updateStatus(UUID alertId, String status, UUID actorId, boolean resolved,
                             String resolutionReason) {
        // Moving away from RESOLVED/DISMISSED clears the resolution evidence:
        // a reopened alert must not keep a resolver it no longer has. A reason
        // for ACKNOWLEDGED/RESOLVED/DISMISSED is persisted on the row; reopening
        // clears it alongside resolved_by/resolved_at.
        jdbcTemplate.update("""
                UPDATE message_alerts
                SET status = ?,
                    resolved_by = CASE WHEN ? THEN ? ELSE NULL END,
                    resolved_at = CASE WHEN ? THEN now() ELSE NULL END,
                    resolution_reason = CASE WHEN ? = 'OPEN' THEN NULL ELSE ? END,
                    updated_at = now()
                WHERE id = ?
                """, status, resolved, actorId, resolved, status, resolutionReason, alertId);
    }

    public void updateStatus(UUID alertId, String status, UUID actorId, boolean resolved) {
        updateStatus(alertId, status, actorId, resolved, null);
    }

    public void assign(UUID alertId, UUID assigneeId) {
        jdbcTemplate.update("""
                UPDATE message_alerts
                SET assignee_id = CAST(? AS UUID),
                    assigned_at = CASE WHEN CAST(? AS UUID) IS NULL THEN NULL ELSE now() END,
                    assignment_revision = assignment_revision + 1,
                    updated_at = now()
                WHERE id = ?
                """, assigneeId, assigneeId, alertId);
    }

    /**
     * Optimistic assignment write: succeeds only while the alert still carries
     * {@code expectedRevision}. Returns false when another actor moved it.
     */
    public boolean assignIfRevision(UUID alertId, UUID assigneeId, long expectedRevision) {
        int updated = jdbcTemplate.update("""
                UPDATE message_alerts
                SET assignee_id = CAST(? AS UUID),
                    assigned_at = CASE WHEN CAST(? AS UUID) IS NULL THEN NULL ELSE now() END,
                    assignment_revision = assignment_revision + 1,
                    updated_at = now()
                WHERE id = ? AND assignment_revision = ?
                """, assigneeId, assigneeId, alertId, expectedRevision);
        return updated == 1;
    }

    public void escalate(UUID alertId, boolean toAcknowledged, String reason) {
        jdbcTemplate.update("""
                UPDATE message_alerts
                SET escalated = TRUE,
                    status = CASE WHEN ? AND status = 'OPEN' THEN 'ACKNOWLEDGED' ELSE status END,
                    resolution_reason = CASE WHEN ? AND status = 'OPEN' THEN ? ELSE resolution_reason END,
                    updated_at = now()
                WHERE id = ?
                """, toAcknowledged, toAcknowledged, reason, alertId);
    }

    public void escalate(UUID alertId, boolean toAcknowledged) {
        escalate(alertId, toAcknowledged, null);
    }

    /** Bulk dismiss open/acknowledged alerts in deterministic id order; returns count actually closed. */
    public int bulkDismiss(List<UUID> ids, UUID actorId, String reason) {
        String idArray = ids.stream().map(UUID::toString)
                .collect(Collectors.joining(",", "{", "}"));
        return jdbcTemplate.update("""
                WITH targets AS (
                    SELECT id FROM message_alerts
                    WHERE id = ANY (?::uuid[]) AND status IN ('OPEN', 'ACKNOWLEDGED')
                    ORDER BY id
                    FOR UPDATE
                )
                UPDATE message_alerts a
                SET status = 'DISMISSED', resolved_by = ?, resolved_at = now(),
                    resolution_reason = ?, updated_at = now()
                FROM targets t
                WHERE a.id = t.id
                """, idArray, actorId, reason);
    }

    public int bulkDismiss(List<UUID> ids, UUID actorId) {
        return bulkDismiss(ids, actorId, null);
    }

    /** Tombstones stored snippets when the source message is deleted. */
    public void tombstoneSnippetForMessage(UUID messageId) {
        jdbcTemplate.update("DELETE FROM safety_signals WHERE message_id = ?", messageId);
        jdbcTemplate.update("""
                UPDATE message_alerts
                SET snippet = NULL, snippet_tombstoned = TRUE, updated_at = now()
                WHERE message_id = ? AND snippet_tombstoned = FALSE
                """, messageId);
    }

    /** Tombstones one sender's snippets in a conversation (post-hoc AI opt-out). */
    public void tombstoneSnippetsForSender(UUID conversationId, UUID senderId) {
        jdbcTemplate.update("""
                UPDATE message_alerts
                SET snippet = NULL, snippet_tombstoned = TRUE, updated_at = now()
                WHERE conversation_id = ? AND sender_id = ? AND snippet_tombstoned = FALSE
                """, conversationId, senderId);
    }

    /**
     * Deletes a bounded batch of closed alerts whose close time is older than
     * the cutoff. Close time keys on {@code resolved_at} — every close path
     * stamps it — falling back to {@code updated_at} (the last mutation, for a
     * closed row almost always the close write) and finally {@code created_at}
     * for legacy rows missing the stamp. Keying on {@code created_at} alone
     * would delete an old alert the moment it is resolved, losing evidence
     * staff just produced.
     */
    public int purgeClosed(Instant cutoff, int batchSize) {
        return jdbcTemplate.update("""
                WITH targets AS (
                    SELECT id FROM message_alerts
                    WHERE status IN ('RESOLVED', 'DISMISSED')
                      AND COALESCE(resolved_at, updated_at, created_at) <= ?
                    ORDER BY COALESCE(resolved_at, updated_at, created_at), id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                DELETE FROM message_alerts a
                USING targets t
                WHERE a.id = t.id
                """, utc(cutoff), batchSize);
    }

    /** Dry-run counterpart of {@link #purgeClosed}: same close-time filter. */
    public long countClosedOlderThan(Instant cutoff) {
        Long value = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM message_alerts
                WHERE status IN ('RESOLVED', 'DISMISSED')
                  AND COALESCE(resolved_at, updated_at, created_at) <= ?
                """, Long.class, utc(cutoff));
        return value == null ? 0 : value;
    }

    private static final String SELECT = """
            SELECT a.id, a.message_id, a.conversation_id, a.sender_id, a.message_seq,
                   a.category, a.severity, a.matched_rule_ids, a.snippet,
                   a.snippet_tombstoned, a.status, a.assignee_id, a.assigned_at,
                   a.resolved_by, a.resolved_at, a.escalated, a.dry_run,
                   a.created_at, a.updated_at, a.resolution_reason,
                   a.assignment_revision, assignee.display_name AS assignee_name
            FROM message_alerts a
            LEFT JOIN users assignee ON assignee.id = a.assignee_id
            """;

    private AlertRow map(ResultSet rs, int rowNum) throws SQLException {
        Array array = rs.getArray("matched_rule_ids");
        List<UUID> ruleIds = new ArrayList<>();
        if (array != null) {
            Object[] raw = (Object[]) array.getArray();
            for (Object item : raw) {
                ruleIds.add((UUID) item);
            }
        }
        return new AlertRow(
                rs.getObject("id", UUID.class),
                rs.getObject("message_id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("sender_id", UUID.class),
                rs.getLong("message_seq"),
                rs.getString("category"),
                rs.getString("severity"),
                List.copyOf(ruleIds),
                rs.getString("snippet"),
                rs.getBoolean("snippet_tombstoned"),
                rs.getString("status"),
                rs.getObject("assignee_id", UUID.class),
                instant(rs, "assigned_at"),
                rs.getObject("resolved_by", UUID.class),
                instant(rs, "resolved_at"),
                rs.getBoolean("escalated"),
                rs.getBoolean("dry_run"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"),
                rs.getString("resolution_reason"),
                rs.getLong("assignment_revision"),
                rs.getString("assignee_name"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    /**
     * pgjdbc cannot bind {@link Instant} ({@code setObject} throws "can't infer
     * the SQL type"); {@link OffsetDateTime} binds as a typed timestamptz
     * literal and keeps the exact instant under any session timezone.
     */
    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
