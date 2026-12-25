package com.nexachat.admin.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
/**
 * Read-only unified moderation queue across safety reports, feed reports,
 * message alerts and public content-safety signals. Each source is projected
 * into one normalized shape and filtered/paged in SQL; summaries contain only
 * metadata (target kind, category, severity) and never raw message or post
 * bodies.
 */
@Service
public class ModerationQueueService {

    public static final int DEFAULT_PAGE_SIZE = 25;
    public static final int MAX_PAGE_SIZE = 100;
    public static final int DEFAULT_SLA_HOURS = 24;
    public static final int MAX_SLA_HOURS = 720;

    private static final Set<String> STATUSES =
            Set.of("OPEN", "ACKNOWLEDGED", "REVIEWED", "RESOLVED", "DISMISSED");

    public enum Source {
        SAFETY_REPORT,
        FEED_REPORT,
        ALERT,
        CONTENT_SAFETY
    }

    public record QueueItem(String source, UUID id, String kind, String status, String severity,
                            String category, Instant createdAt, Instant updatedAt,
                            UUID assigneeId, String assigneeName, boolean overdue,
                            String summary) {
    }

    private final NamedParameterJdbcTemplate named;

    public ModerationQueueService(JdbcTemplate jdbc) {
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    @Transactional(readOnly = true)
    public AdminAuditService.Page<QueueItem> queue(List<String> rawSources, String rawStatus,
                                                    UUID assigneeId, boolean unassigned,
                                                    Instant from, Instant to, Boolean overdue,
                                                    int slaHours, int page, int size) {
        List<Source> sources = parseSources(rawSources);
        String status = parseStatus(rawStatus);
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "from must not be after to");
        }
        int pageNumber = Math.max(0, page);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        int safeSla = slaHours <= 0 ? DEFAULT_SLA_HOURS : Math.min(slaHours, MAX_SLA_HOURS);
        Instant cutoff = Instant.now().minusSeconds(safeSla * 3600L);

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("cutoff", utc(cutoff))
                .addValue("limit", pageSize)
                .addValue("offset", (long) pageNumber * pageSize);
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Source> selected = sources.isEmpty() ? List.of(Source.values()) : sources;
        if (!sources.isEmpty()) {
            where.append(" AND u.source IN (:sources)");
            params.addValue("sources", selected.stream().map(Enum::name).toList());
        }
        if (status != null) {
            where.append(" AND u.status = :status");
            params.addValue("status", status);
        }
        if (unassigned) {
            where.append(" AND u.assignee_id IS NULL");
        } else if (assigneeId != null) {
            where.append(" AND u.assignee_id = :assignee");
            params.addValue("assignee", assigneeId);
        }
        if (from != null) {
            where.append(" AND u.created_at >= :from");
            params.addValue("from", utc(from));
        }
        if (to != null) {
            where.append(" AND u.created_at <= :to");
            params.addValue("to", utc(to));
        }
        if (overdue != null) {
            if (overdue) {
                where.append(" AND u.status IN ('OPEN', 'ACKNOWLEDGED') AND u.created_at < :cutoff");
            } else {
                where.append(" AND (u.status NOT IN ('OPEN', 'ACKNOWLEDGED') OR u.created_at >= :cutoff)");
            }
        }

        String unified = unifiedSql(selected);
        Long total = named.queryForObject(
                "SELECT count(*) FROM (" + unified + ") u" + where, params, Long.class);
        String selection = """
                SELECT u.source, u.id, u.kind, u.status, u.severity, u.category,
                       u.created_at, u.updated_at, u.assignee_id,
                       assignee.display_name AS assignee_name,
                       (u.status IN ('OPEN', 'ACKNOWLEDGED') AND u.created_at < :cutoff) AS overdue
                FROM (""" + unified + ") u\n"
                + "LEFT JOIN users assignee ON assignee.id = u.assignee_id"
                + where
                + " ORDER BY u.created_at DESC, u.source ASC, u.id DESC LIMIT :limit OFFSET :offset";
        List<QueueItem> items = named.query(selection, params, (rs, rowNum) -> {
            String source = rs.getString("source");
            String kind = rs.getString("kind");
            String severity = rs.getString("severity");
            String category = rs.getString("category");
            return new QueueItem(
                    source,
                    rs.getObject("id", UUID.class),
                    kind,
                    rs.getString("status"),
                    severity,
                    category,
                    instant(rs, "created_at"),
                    instant(rs, "updated_at"),
                    rs.getObject("assignee_id", UUID.class),
                    rs.getString("assignee_name"),
                    rs.getBoolean("overdue"),
                    summary(source, kind, category, severity));
        });
        long totalCount = total == null ? 0 : total;
        return new AdminAuditService.Page<>(items, pageNumber, pageSize, totalCount,
                ((long) pageNumber + 1) * pageSize < totalCount);
    }

    private static String unifiedSql(List<Source> selected) {
        List<String> branches = new ArrayList<>();
        for (Source source : selected) {
            branches.add(switch (source) {
                case SAFETY_REPORT -> """
                        SELECT 'SAFETY_REPORT'::text AS source, r.id AS id, r.target_type::text AS kind,
                               r.status::text AS status, NULL::text AS severity, r.reason::text AS category,
                               r.created_at AS created_at, r.created_at AS updated_at,
                               r.assignee_id AS assignee_id
                        FROM reports r
                        WHERE r.target_type IN ('USER', 'MESSAGE', 'CONVERSATION')
                        """;
                case FEED_REPORT -> """
                        SELECT 'FEED_REPORT'::text AS source, r.id AS id, r.target_type::text AS kind,
                               r.status::text AS status, NULL::text AS severity, r.reason::text AS category,
                               r.created_at AS created_at, r.created_at AS updated_at,
                               r.assignee_id AS assignee_id
                        FROM reports r
                        WHERE r.target_type IN ('POST', 'COMMENT', 'NOTE')
                        """;
                case ALERT -> """
                        SELECT 'ALERT'::text AS source, a.id AS id, 'MESSAGE'::text AS kind,
                               a.status::text AS status, a.severity::text AS severity,
                               a.category::text AS category, a.created_at AS created_at,
                               a.updated_at AS updated_at, a.assignee_id AS assignee_id
                        FROM message_alerts a
                        """;
                case CONTENT_SAFETY -> """
                        SELECT 'CONTENT_SAFETY'::text AS source, s.reference AS id,
                               s.source_type::text AS kind, 'OPEN'::text AS status,
                               NULL::text AS severity, s.category::text AS category,
                               s.created_at AS created_at, s.created_at AS updated_at,
                               NULL::uuid AS assignee_id
                        FROM content_safety_signals s
                        LEFT JOIN public_posts p ON s.source_type = 'POST' AND p.id = s.source_id
                        LEFT JOIN public_comments c ON s.source_type = 'COMMENT' AND c.id = s.source_id
                        LEFT JOIN public_posts cp ON s.source_type = 'COMMENT' AND cp.id = c.post_id
                        WHERE (s.source_type = 'POST' AND p.id IS NOT NULL
                               AND p.deleted_at IS NULL AND p.hidden_at IS NULL)
                           OR (s.source_type = 'COMMENT' AND c.id IS NOT NULL
                               AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                               AND cp.id IS NOT NULL AND cp.deleted_at IS NULL AND cp.hidden_at IS NULL)
                        """;
            });
        }
        return String.join("\nUNION ALL\n", branches);
    }

    private static List<Source> parseSources(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Source> parsed = new LinkedHashSet<>();
        for (String entry : raw) {
            if (entry == null) {
                continue;
            }
            for (String token : entry.split(",")) {
                String clean = token.trim().toUpperCase(Locale.ROOT);
                if (clean.isEmpty()) {
                    continue;
                }
                try {
                    parsed.add(Source.valueOf(clean));
                } catch (IllegalArgumentException failure) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown source filter");
                }
            }
        }
        return List.copyOf(parsed);
    }

    private static String parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String clean = raw.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(clean)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown status filter");
        }
        return clean;
    }

    /** Summary is built from metadata only — no raw message/post/report body. */
    private static String summary(String source, String kind, String category, String severity) {
        String target = kind == null || kind.isBlank() ? "ITEM" : kind;
        String label = category == null || category.isBlank() ? "UNKNOWN" : category;
        return switch (source) {
            case "SAFETY_REPORT", "FEED_REPORT" -> target + " report: " + label;
            case "ALERT" -> "Alert: " + label
                    + (severity == null || severity.isBlank() ? "" : " (" + severity + ")");
            case "CONTENT_SAFETY" -> target + " content signal: " + label;
            default -> target;
        };
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
