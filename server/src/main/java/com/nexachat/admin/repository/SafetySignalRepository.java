package com.nexachat.admin.repository;

import com.nexachat.summary.support.SafetyConsentLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.model.AlertCategory;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
@Repository
public class SafetySignalRepository {
    public record Signal(String category, UUID reference) {}

    /** Paged ADMIN-only projection: never carries message text, sender or message id. */
    public record SignalView(UUID reference, String category, Instant createdAt, Instant expiresAt) {}

    public record SignalPage(List<SignalView> items, int page, int size, long total, boolean hasMore) {}

    static final int DEFAULT_PAGE_SIZE = 25;
    static final int MAX_PAGE_SIZE = 100;

    private static final String ELIGIBLE = """
             AND m.deleted_at IS NULL AND NOT m.peer_suppressed AND m.encryption IS NULL
             AND m.type = 'TEXT' AND m.content IS NOT NULL
             AND (m.expires_at IS NULL OR m.expires_at > now())
             AND NOT EXISTS (SELECT 1 FROM conversations c WHERE c.id = m.conversation_id AND c.e2ee_enabled)
             AND NOT EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                             WHERE o.conversation_id = m.conversation_id AND o.user_id = m.sender_id)
            """;
    private final JdbcTemplate jdbc;

    public SafetySignalRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Recheck the exact message revision at write time. A retry cannot refresh the TTL. */
    @Transactional
    public int record(AlertScanQueue.ScanTask task, String category) {
        if (!SafetyConsentLock.tryScan(jdbc, task.conversationId(), task.senderId())) return 0;
        return jdbc.update("""
                INSERT INTO safety_signals(message_id, category, edited_at)
                SELECT m.id, ?, m.edited_at FROM messages m
                WHERE m.id = ? AND m.conversation_id = ? AND m.sender_id = ? AND m.content = ?
                """ + ELIGIBLE + """
                ON CONFLICT (message_id) DO UPDATE
                SET category = excluded.category, edited_at = excluded.edited_at,
                    created_at = now(), reference = excluded.reference
                WHERE safety_signals.edited_at IS DISTINCT FROM excluded.edited_at
                """, category, task.messageId(), task.conversationId(), task.senderId(), task.content());
    }

    public List<Signal> recent() {
        return jdbc.query("""
                SELECT s.category, s.reference FROM safety_signals s JOIN messages m ON s.message_id = m.id
                WHERE s.created_at > now() - interval '7 days'
                  AND s.edited_at IS NOT DISTINCT FROM m.edited_at
                """ + ELIGIBLE + """
                ORDER BY s.created_at DESC, s.reference LIMIT 50
                """, (rs, row) -> new Signal(rs.getString(1), rs.getObject(2, UUID.class)));
    }

    /**
     * Newest-first page over the same active reference-only signals the alert
     * page previews, with optional category and created-at bounds. Only the
     * opaque reference, closed category and visibility window cross the API;
     * message id, sender and content are never selected.
     */
    @Transactional(readOnly = true)
    public SignalPage page(String rawCategory, Instant from, Instant to, int page, int size) {
        AlertCategory category = parseCategory(rawCategory);
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "from must not be after to");
        }
        int pageNumber = Math.max(page, 0);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        StringBuilder where = new StringBuilder();
        List<Object> params = new ArrayList<>();
        if (category != null) {
            where.append(" AND s.category = ?");
            params.add(category.name());
        }
        if (from != null) {
            where.append(" AND s.created_at >= ?");
            params.add(utc(from));
        }
        if (to != null) {
            where.append(" AND s.created_at <= ?");
            params.add(utc(to));
        }
        String selection = """
                FROM safety_signals s JOIN messages m ON s.message_id = m.id
                WHERE s.created_at > now() - interval '7 days'
                  AND s.edited_at IS NOT DISTINCT FROM m.edited_at
                """ + ELIGIBLE + where;
        Long total = jdbc.queryForObject("SELECT count(*) " + selection, Long.class,
                params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(pageSize);
        pageParams.add((long) pageNumber * pageSize);
        List<SignalView> items = jdbc.query("""
                SELECT s.reference, s.category, s.created_at,
                       s.created_at + interval '7 days' AS expires_at
                """ + selection + "\n"
                + """
                ORDER BY s.created_at DESC, s.reference DESC
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> new SignalView(
                rs.getObject("reference", UUID.class),
                rs.getString("category"),
                instant(rs, "created_at"),
                instant(rs, "expires_at")), pageParams.toArray());
        long totalCount = total == null ? 0 : total;
        return new SignalPage(List.copyOf(items), pageNumber, pageSize, totalCount,
                ((long) pageNumber + 1) * pageSize < totalCount);
    }

    private static AlertCategory parseCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return AlertCategory.parse(raw);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    @Scheduled(initialDelay = 3600000, fixedDelay = 3600000)
    public void expire() {
        jdbc.update("DELETE FROM safety_signals WHERE created_at <= now() - interval '7 days'");
    }
}
