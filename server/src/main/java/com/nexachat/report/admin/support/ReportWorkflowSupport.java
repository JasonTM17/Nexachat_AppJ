package com.nexachat.report.admin.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.report.entity.Report;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.nexachat.report.admin.dto.ReportTimelineResponse;
/**
 * Shared report-workflow helpers used by both the safety and feed queues:
 * SLA normalization, bulk-id validation, staff note validation, timeline
 * reads/note writes and resolved-event appends. Target-family SQL fragments
 * are constants owned by the calling services, never caller input.
 */
public final class ReportWorkflowSupport {

    public static final int DEFAULT_SLA_HOURS = 24;
    public static final int MAX_SLA_HOURS = 720;
    public static final int MAX_BULK_IDS = 50;
    public static final int MAX_NOTE_LENGTH = 2000;

    private static final ObjectMapper JSON = new ObjectMapper();

    private ReportWorkflowSupport() {
    }

    public static int normalizeSlaHours(Integer slaHours) {
        if (slaHours == null) {
            return DEFAULT_SLA_HOURS;
        }
        if (slaHours < 1 || slaHours > MAX_SLA_HOURS) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "slaHours must be between 1 and " + MAX_SLA_HOURS);
        }
        return slaHours;
    }

    /** Validates the 1..50 non-null, duplicate-free report id batch. */
    public static List<UUID> validateBulkIds(List<UUID> reportIds) {
        if (reportIds == null || reportIds.isEmpty() || reportIds.size() > MAX_BULK_IDS) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Between 1 and " + MAX_BULK_IDS + " report ids are required");
        }
        Set<UUID> seen = new HashSet<>();
        for (UUID id : reportIds) {
            if (id == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Report ids must not contain null");
            }
            if (!seen.add(id)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Duplicate report ids are not allowed");
            }
        }
        return List.copyOf(reportIds);
    }

    public static String cleanNoteBody(String body) {
        if (body == null || body.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A note body between 1 and " + MAX_NOTE_LENGTH + " characters is required");
        }
        if (body.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "body must not contain NUL bytes");
        }
        String clean = body.strip();
        if (clean.length() > MAX_NOTE_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A note body between 1 and " + MAX_NOTE_LENGTH + " characters is required");
        }
        return clean;
    }

    public static ReportTimelineResponse timeline(JdbcTemplate jdbc, String targetTypesSql,
                                                  UUID reportId) {
        requireReportInFamily(jdbc, targetTypesSql, reportId);
        List<ReportTimelineResponse.Event> events = new ArrayList<>();
        List<ReportTimelineResponse.Note> notes = new ArrayList<>();
        jdbc.query("""
                SELECT e.id, e.kind, e.actor_id, u.display_name AS actor_name,
                       e.body, e.detail::text AS detail, e.created_at
                FROM report_events e
                LEFT JOIN users u ON u.id = e.actor_id
                WHERE e.report_id = ?
                ORDER BY e.id ASC
                """, rs -> {
            long id = rs.getLong("id");
            String kind = rs.getString("kind");
            UUID actorId = rs.getObject("actor_id", UUID.class);
            String actorName = rs.getString("actor_name");
            String body = rs.getString("body");
            Instant createdAt = instant(rs, "created_at");
            if ("NOTE".equals(kind)) {
                notes.add(new ReportTimelineResponse.Note(id, actorId, actorName, body, createdAt));
            } else {
                events.add(new ReportTimelineResponse.Event(id, kind, actorId, actorName, body,
                        parseDetail(rs.getString("detail")), createdAt));
            }
        }, reportId);
        return new ReportTimelineResponse(List.copyOf(events), List.copyOf(notes));
    }

    public static ReportTimelineResponse.Note addNote(JdbcTemplate jdbc,
                                                      AdminAuditService auditService,
                                                      String targetTypesSql, String auditAction,
                                                      UUID actorId, User.Role actorRole,
                                                      UUID reportId, String body, String ip) {
        String clean = cleanNoteBody(body);
        requireReportInFamily(jdbc, targetTypesSql, reportId);
        ReportTimelineResponse.Note note = jdbc.queryForObject("""
                INSERT INTO report_events (report_id, actor_id, kind, body)
                VALUES (?, ?, 'NOTE', ?)
                RETURNING id, created_at
                """, (rs, rowNum) -> new ReportTimelineResponse.Note(
                rs.getLong("id"), actorId, actorName(jdbc, actorId), clean,
                instant(rs, "created_at")), reportId, actorId, clean);
        if (note == null) {
            throw new IllegalStateException("Report note insert returned no row");
        }
        auditService.record(actorId, actorRole, auditAction, "REPORT", reportId.toString(), null,
                Map.of("noteId", note.id()), ip);
        return note;
    }

    public static void appendResolvedEvent(JdbcTemplate jdbc, UUID reportId, UUID actorId,
                                           String reason, Report.Status status,
                                           Report.Status previousStatus, long newRevision,
                                           long previousRevision) {
        jdbc.update("""
                INSERT INTO report_events (report_id, actor_id, kind, body, detail)
                VALUES (?, ?, 'RESOLVED', ?, jsonb_build_object(
                    'status', ?, 'previousStatus', ?, 'resolutionRevision', ?,
                    'previousRevision', ?))
                """, reportId, actorId, reason, status.name(), previousStatus.name(),
                newRevision, previousRevision);
    }

    public static void requireReportInFamily(JdbcTemplate jdbc, String targetTypesSql,
                                             UUID reportId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM reports WHERE id = ? AND target_type IN " + targetTypesSql,
                Integer.class, reportId);
        if (count == null || count == 0) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found");
        }
    }

    private static String actorName(JdbcTemplate jdbc, UUID actorId) {
        return jdbc.query("SELECT display_name FROM users WHERE id = ?",
                        (rs, rowNum) -> rs.getString(1), actorId)
                .stream().findFirst().orElse(null);
    }

    public static Map<String, Object> parseDetail(String detailText) {
        if (detailText == null) {
            return null;
        }
        try {
            return JSON.readValue(detailText, new TypeReference<Map<String, Object>>() {
            });
        } catch (JsonProcessingException failure) {
            return Map.of("unparsed", detailText);
        }
    }

    public static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
