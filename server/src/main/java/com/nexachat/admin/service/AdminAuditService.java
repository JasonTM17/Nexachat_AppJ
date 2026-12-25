package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.model.AdminAuditCursor;
import com.nexachat.admin.model.AdminAuditFilters;
/**
 * Append-only admin audit log.
 *
 * <p>Every admin mutation and every content reveal writes one row carrying
 * actor, action, target, reason and client IP. The {@code admin_audit_log}
 * table is guarded by an immutability trigger (V36) so rows cannot be updated
 * or deleted afterwards — including by this service, which intentionally has
 * no write path other than INSERT. Rows deliberately carry no FK to users:
 * the record must survive account deletion and user-table truncation.
 *
 * <p>Two write modes: {@link #record} joins the caller's transaction so the
 * audit row commits exactly when the audited mutation does; {@link
 * #recordAttempt} runs {@code REQUIRES_NEW} so a denied attempt (last-admin
 * guard, rate-limited reveal) is captured even though the action itself then
 * fails and rolls back. A failed insert propagates in both modes: an action
 * that cannot be audited must not commit silently.
 */
@Service
public class AdminAuditService {

    /** Hard ceiling for one CSV export; newest rows win. */
    public static final int EXPORT_MAX_ROWS = 5000;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AdminAuditService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /** One row of the audit log as returned by {@link #search}. */
    public record Entry(long id, UUID actorId, String actorName, String actorRole, String action,
                        String targetType, String targetId, String reason,
                        Map<String, Object> detail, String ip, Instant createdAt) {
    }

    /** Offset page wrapper shared by the admin list endpoints. */
    public record Page<T>(List<T> items, int page, int size, long total, boolean hasMore) {
    }

    /**
     * Audit log page with compatibility fields matching {@link Page} plus an
     * opaque keyset {@code nextCursor} (and the numeric {@code nextAfterId})
     * when more rows remain. In cursor mode {@code page} is 0.
     */
    public record AuditPage(List<Entry> items, int page, int size, long total, boolean hasMore,
                            String nextCursor, Long nextAfterId) {
    }

    private static final long READ_AUDIT_THROTTLE_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(1);
    private final java.util.concurrent.ConcurrentHashMap<String, Long> recentReadAudit =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Appends one immutable audit row inside the caller's transaction — the
     * row and the mutation it describes commit or roll back together.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void record(UUID actorId, User.Role actorRole, String action,
                       String targetType, String targetId, String reason,
                       Map<String, Object> detail, String ip) {
        insert(actorId, actorRole, action, targetType, targetId, reason, detail, ip);
    }

    /**
     * Appends an audit row for a denied or failed attempt in its own
     * transaction, so the surrounding failure cannot silently erase the
     * evidence that the attempt was made.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAttempt(UUID actorId, User.Role actorRole, String action,
                              String targetType, String targetId, String reason,
                              Map<String, Object> detail, String ip) {
        insert(actorId, actorRole, action, targetType, targetId, reason, detail, ip);
    }

    private void insert(UUID actorId, User.Role actorRole, String action,
                        String targetType, String targetId, String reason,
                        Map<String, Object> detail, String ip) {
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log
                    (actor_id, actor_role, action, target_type, target_id, reason, detail, ip)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                """,
                actorId,
                actorRole == null ? "UNKNOWN" : actorRole.name(),
                action,
                targetType,
                targetId,
                reason,
                detail == null ? null : toJson(detail),
                ip);
    }

    /** Filtered, newest-first page over the audit log. */
    @Transactional(readOnly = true)
    public Page<Entry> search(UUID actorId, String action, String targetType, String targetId,
                              Instant from, Instant to, int page, int size) {
        return search(actorId, action, targetType, targetId, null, from, to, page, size);
    }

    /**
     * Filtered page including an exact actor-IP filter. Actor display names
     * are joined for the current page only; audit rows keep no FK so deleted
     * actors still resolve to a null name and remain searchable by id.
     */
    @Transactional(readOnly = true)
    public Page<Entry> search(UUID actorId, String action, String targetType, String targetId,
                              String ip, Instant from, Instant to, int page, int size) {
        Filter filter = filter(actorId, action, targetType, targetId, ip, from, to);
        Long total = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log a" + filter.where(), Long.class,
                filter.params().toArray());
        List<Object> pageParams = new ArrayList<>(filter.params());
        pageParams.add(size);
        pageParams.add((long) page * size);
        List<Entry> items = jdbcTemplate.query("""
                        SELECT a.id, a.actor_id, u.display_name AS actor_name, a.actor_role,
                               a.action, a.target_type, a.target_id, a.reason,
                               a.detail::text AS detail, a.ip, a.created_at
                        FROM admin_audit_log a
                        LEFT JOIN users u ON u.id = a.actor_id""" + filter.where() + """
                         ORDER BY a.id DESC LIMIT ? OFFSET ?
                        """,
                this::mapEntry, pageParams.toArray());
        long totalCount = total == null ? 0 : total;
        return new Page<>(items, page, size, totalCount, (long) (page + 1) * size < totalCount);
    }

    /**
     * Filtered newest-first slice for CSV export, clamped to
     * {@link #EXPORT_MAX_ROWS}. No count query is issued because the export
     * only needs the bounded rows themselves.
     */
    @Transactional(readOnly = true)
    public List<Entry> newest(UUID actorId, String action, String targetType, String targetId,
                              String ip, Instant from, Instant to, int limit) {
        Filter filter = filter(actorId, action, targetType, targetId, ip, from, to);
        int safeLimit = Math.max(1, Math.min(limit, EXPORT_MAX_ROWS));
        List<Object> params = new ArrayList<>(filter.params());
        params.add(safeLimit);
        return jdbcTemplate.query("""
                        SELECT a.id, a.actor_id, u.display_name AS actor_name, a.actor_role,
                               a.action, a.target_type, a.target_id, a.reason,
                               a.detail::text AS detail, a.ip, a.created_at
                        FROM admin_audit_log a
                        LEFT JOIN users u ON u.id = a.actor_id""" + filter.where() + """
                         ORDER BY a.id DESC LIMIT ?
                        """,
                this::mapEntry, params.toArray());
    }

    /**
     * Offset or keyset page over the audit log. With {@code beforeId} the
     * query uses {@code a.id < ?} (primary-key range scan, no OFFSET) and
     * fetches {@code size + 1} rows to decide {@code hasMore}; without it the
     * legacy offset query is used and the returned cursor is derived from the
     * last item so clients can migrate page by page.
     */
    @Transactional(readOnly = true)
    public AuditPage searchCursor(UUID actorId, String action, String targetType, String targetId,
                                  String ip, Instant from, Instant to, int page, int size,
                                  Long beforeId) {
        if (beforeId == null) {
            Page<Entry> offset = search(actorId, action, targetType, targetId, ip, from, to,
                    page, size);
            Long lastId = offset.items().isEmpty() ? null : offset.items().getLast().id();
            boolean more = offset.hasMore() && lastId != null;
            return new AuditPage(offset.items(), offset.page(), offset.size(), offset.total(),
                    offset.hasMore(), more ? AdminAuditCursor.encode(lastId) : null,
                    more ? lastId : null);
        }
        Filter filter = filter(actorId, action, targetType, targetId, ip, from, to);
        Long total = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log a" + filter.where(), Long.class,
                filter.params().toArray());
        List<Object> params = new ArrayList<>(filter.params());
        params.add(beforeId);
        params.add(size + 1);
        List<Entry> fetched = jdbcTemplate.query("""
                        SELECT a.id, a.actor_id, u.display_name AS actor_name, a.actor_role,
                               a.action, a.target_type, a.target_id, a.reason,
                               a.detail::text AS detail, a.ip, a.created_at
                        FROM admin_audit_log a
                        LEFT JOIN users u ON u.id = a.actor_id""" + filter.where() + """
                         AND a.id < ?
                         ORDER BY a.id DESC LIMIT ?
                        """,
                this::mapEntry, params.toArray());
        boolean hasMore = fetched.size() > size;
        List<Entry> items = hasMore ? new ArrayList<>(fetched.subList(0, size)) : fetched;
        Long lastId = items.isEmpty() ? null : items.getLast().id();
        String nextCursor = hasMore && lastId != null ? AdminAuditCursor.encode(lastId) : null;
        long totalCount = total == null ? 0 : total;
        return new AuditPage(items, 0, size, totalCount, hasMore, nextCursor,
                hasMore ? lastId : null);
    }

    /** Count of audit rows matching the given filters (capped by caller). */
    @Transactional(readOnly = true)
    public long count(AdminAuditFilters filters) {
        return count(filters, jdbcTemplate);
    }

    /**
     * Count variant for the scheduled export worker: runs on the supplied
     * template so statements execute on the connection that owns the cluster
     * advisory lock instead of checking out a second pooled connection.
     */
    public long count(AdminAuditFilters filters, JdbcTemplate jdbcTemplate) {
        Filter filter = filter(filters.actorId(), filters.action(), filters.targetType(),
                filters.targetId(), filters.ip(), filters.from(), filters.to());
        Long total = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log a" + filter.where(), Long.class,
                filter.params().toArray());
        return total == null ? 0 : total;
    }

    /**
     * Chunked newest-first export read ({@code id < beforeId}), limited to at
     * most 1000 rows per query. The asynchronous export worker calls this
     * repeatedly so one job never issues an unbounded query.
     */
    @Transactional(readOnly = true)
    public List<Entry> exportChunk(AdminAuditFilters filters, Long beforeId, int limit) {
        return exportChunk(filters, beforeId, limit, jdbcTemplate);
    }

    /**
     * Chunk variant for the scheduled export worker that executes on the
     * supplied template (the advisory-lock-owning connection).
     */
    public List<Entry> exportChunk(AdminAuditFilters filters, Long beforeId, int limit,
                                   JdbcTemplate jdbcTemplate) {
        Filter filter = filter(filters.actorId(), filters.action(), filters.targetType(),
                filters.targetId(), filters.ip(), filters.from(), filters.to());
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        StringBuilder where = new StringBuilder(filter.where());
        List<Object> params = new ArrayList<>(filter.params());
        if (beforeId != null) {
            where.append(" AND a.id < ?");
            params.add(beforeId);
        }
        params.add(safeLimit);
        return jdbcTemplate.query("""
                        SELECT a.id, a.actor_id, u.display_name AS actor_name, a.actor_role,
                               a.action, a.target_type, a.target_id, a.reason,
                               a.detail::text AS detail, a.ip, a.created_at
                        FROM admin_audit_log a
                        LEFT JOIN users u ON u.id = a.actor_id""" + where + """
                         ORDER BY a.id DESC LIMIT ?
                        """,
                this::mapEntry, params.toArray());
    }

    /**
     * Oldest-first slice used by archive snapshots: rows created strictly
     * before {@code cutoff}, bounded to {@code limit}.
     */
    @Transactional(readOnly = true)
    public List<Entry> olderThan(Instant cutoff, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100_000));
        return jdbcTemplate.query("""
                        SELECT a.id, a.actor_id, u.display_name AS actor_name, a.actor_role,
                               a.action, a.target_type, a.target_id, a.reason,
                               a.detail::text AS detail, a.ip, a.created_at
                        FROM admin_audit_log a
                        LEFT JOIN users u ON u.id = a.actor_id
                        WHERE a.created_at < ?
                        ORDER BY a.id ASC LIMIT ?
                        """,
                this::mapEntry, OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC), safeLimit);
    }

    /**
     * Returns {@code true} at most once per minute for the given key so list
     * reads write a throttled {@code AUDIT_READ} row instead of one row per
     * page request. In-memory throttle (single-node deployment, same as the
     * shared {@link com.nexachat.auth.service.RateLimitService}).
     */
    public boolean claimReadAudit(String key) {
        long now = System.nanoTime();
        boolean[] record = {false};
        recentReadAudit.compute(key, (ignored, previous) -> {
            if (previous == null || now - previous >= READ_AUDIT_THROTTLE_NANOS) {
                record[0] = true;
                return now;
            }
            return previous;
        });
        if (recentReadAudit.size() > 4096) {
            recentReadAudit.entrySet().removeIf(
                    entry -> now - entry.getValue() >= READ_AUDIT_THROTTLE_NANOS * 2);
        }
        return record[0];
    }

    private record Filter(String where, List<Object> params) {
    }

    private static Filter filter(UUID actorId, String action, String targetType, String targetId,
                                 String ip, Instant from, Instant to) {
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> params = new ArrayList<>();
        if (actorId != null) {
            where.append(" AND a.actor_id = ?");
            params.add(actorId);
        }
        if (action != null && !action.isBlank()) {
            where.append(" AND a.action = ?");
            params.add(action.trim());
        }
        if (targetType != null && !targetType.isBlank()) {
            // Legacy rows mix "user" and "USER"; match case-insensitively so
            // the console filter works across both.
            where.append(" AND LOWER(a.target_type) = LOWER(?)");
            params.add(targetType.trim());
        }
        if (targetId != null && !targetId.isBlank()) {
            where.append(" AND a.target_id = ?");
            params.add(targetId.trim());
        }
        if (ip != null && !ip.isBlank()) {
            where.append(" AND a.ip = ?");
            params.add(ip.trim());
        }
        if (from != null) {
            where.append(" AND a.created_at >= ?");
            params.add(OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
        }
        if (to != null) {
            where.append(" AND a.created_at <= ?");
            params.add(OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        }
        return new Filter(where.toString(), params);
    }

    private Entry mapEntry(ResultSet rs, int rowNum) throws SQLException {
        String detailText = rs.getString("detail");
        Map<String, Object> detail = null;
        if (detailText != null) {
            try {
                detail = objectMapper.readValue(detailText, Map.class);
            } catch (JsonProcessingException e) {
                detail = Map.of("unparsed", detailText);
            }
        }
        return new Entry(rs.getLong("id"),
                rs.getObject("actor_id", UUID.class),
                rs.getString("actor_name"),
                rs.getString("actor_role"),
                rs.getString("action"),
                rs.getString("target_type"),
                rs.getString("target_id"),
                rs.getString("reason"),
                detail,
                rs.getString("ip"),
                rs.getTimestamp("created_at").toInstant());
    }

    private String toJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            // Fail closed: silently writing "{}" would lose the audit evidence
            // while still letting the audited mutation commit.
            throw new IllegalStateException("Failed to serialize audit detail", e);
        }
    }
}
