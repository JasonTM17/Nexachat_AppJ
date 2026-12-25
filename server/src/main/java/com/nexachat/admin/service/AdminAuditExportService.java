package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.config.AdminAuditProperties;
import com.nexachat.admin.dto.AdminAuditRequests;
import com.nexachat.admin.model.AdminAuditFilters;
import com.nexachat.admin.model.AdminLiveRole;
/**
 * Asynchronous audit CSV exports.
 *
 * <p>Jobs are bounded to {@link AdminAuditProperties#HARD_MAX_ROWS} rows and
 * drained by {@link AdminAuditExportJob}. Creating a job returns 202 with a
 * {@code QUEUED} resource; only the requester can inspect or download it.
 */
@Service
public class AdminAuditExportService {

    private static final long REQUEST_PER_MINUTE = 10;
    private static final long DOWNLOAD_PER_MINUTE = 30;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final ObjectMapper objectMapper;
    private final AdminAuditProperties properties;

    public AdminAuditExportService(JdbcTemplate jdbc, AdminAuditService audit,
                                   QuotaStore limits, ObjectMapper objectMapper,
                                   AdminAuditProperties properties) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /** Request body for {@code POST /api/v1/admin/audit/exports}. */
    public record ExportRequest(String purpose, UUID actorId, String action, String targetType,
                                String targetId, String ip, Instant from, Instant to,
                                Integer maxRows) {
    }

    /** Job metadata; never includes the stored CSV content. */
    public record ExportJobSummary(UUID id, UUID requestedBy, Map<String, Object> filters,
                                   String purpose, String status, int rowCount, int totalRows,
                                   int processedRows, int maxRows, Long byteSize, String error,
                                   Instant createdAt, Instant startedAt, Instant finishedAt,
                                   Instant expiresAt) {
    }

    public record ExportDownload(UUID id, String filename, byte[] content) {
    }

    @Transactional
    public ExportJobSummary create(ExportRequest request, UUID actorId, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        if (request == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Request body is required");
        }
        String purpose = AdminAuditRequests.requirePurpose(request.purpose());
        AdminAuditFilters filters = AdminAuditFilters.of(request.actorId(), request.action(),
                request.targetType(), request.targetId(), request.ip(), request.from(),
                request.to());
        int maxAllowed = properties.exportMaxRows();
        int maxRows = request.maxRows() == null ? maxAllowed : request.maxRows();
        if (maxRows < 1 || maxRows > maxAllowed) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "maxRows must be between 1 and " + maxAllowed);
        }
        consume("audit-export-request:" + actorId, REQUEST_PER_MINUTE,
                "Too many audit export requests");

        Long active = jdbc.queryForObject("""
                SELECT count(*) FROM admin_audit_exports
                WHERE requested_by = ? AND status IN ('QUEUED', 'RUNNING')
                """, Long.class, actorId);
        if (active != null && active >= properties.exportMaxActivePerActor()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many active audit exports", Map.of("retryAfterSeconds", 30L));
        }

        Map<String, Object> filterMap = filters.toMap();
        String filterJson = toJson(filterMap);
        UUID id = jdbc.queryForObject("""
                INSERT INTO admin_audit_exports (requested_by, filters, purpose, status, max_rows)
                VALUES (?, ?::jsonb, ?, 'QUEUED', ?)
                RETURNING id
                """, UUID.class, actorId, filterJson, purpose, maxRows);

        Map<String, Object> detail = new LinkedHashMap<>(filterMap);
        detail.put("exportId", id.toString());
        detail.put("purpose", purpose);
        detail.put("maxRows", maxRows);
        audit.record(actorId, User.Role.ADMIN, "AUDIT_EXPORT_REQUEST", "AUDIT", null,
                purpose, detail, ip);
        return requireOwned(actorId, id);
    }

    @Transactional(readOnly = true)
    public List<ExportJobSummary> listOwn(UUID actorId, int limit) {
        AdminLiveRole.requireActiveAdmin(jdbc, actorId);
        int safeLimit = limit <= 0 ? 50 : Math.min(limit, 100);
        return jdbc.query("""
                SELECT id, requested_by, filters::text AS filters, purpose, status, row_count,
                       total_rows, processed_rows, max_rows, byte_size, error, created_at,
                       started_at, finished_at, expires_at
                FROM admin_audit_exports
                WHERE requested_by = ?
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """, this::mapSummary, actorId, safeLimit);
    }

    @Transactional(readOnly = true)
    public ExportJobSummary getOwn(UUID actorId, UUID exportId) {
        AdminLiveRole.requireActiveAdmin(jdbc, actorId);
        return requireOwned(actorId, exportId);
    }

    @Transactional
    public ExportDownload download(UUID actorId, UUID exportId, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        consume("audit-export-download:" + actorId, DOWNLOAD_PER_MINUTE,
                "Too many audit export downloads");
        List<DownloadRow> rows = jdbc.query("""
                SELECT id, purpose, status, row_count, content, expires_at
                FROM admin_audit_exports
                WHERE id = ? AND requested_by = ?
                """, (rs, rowNum) -> new DownloadRow(
                rs.getObject("id", UUID.class),
                rs.getString("purpose"),
                rs.getString("status"),
                rs.getInt("row_count"),
                rs.getString("content"),
                instant(rs, "expires_at")), exportId, actorId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Export not found");
        }
        DownloadRow row = rows.getFirst();
        Instant now = Instant.now();
        if ("EXPIRED".equals(row.status())
                || (row.expiresAt() != null && !row.expiresAt().isAfter(now))) {
            throw ApiException.of(ApiErrorCode.CONFLICT, "Export has expired");
        }
        if (!"READY".equals(row.status()) || row.content() == null) {
            throw ApiException.of(ApiErrorCode.CONFLICT, "Export is not ready");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("exportId", row.id().toString());
        detail.put("rowCount", row.rowCount());
        audit.record(actorId, User.Role.ADMIN, "AUDIT_EXPORT_DOWNLOAD", "AUDIT", null,
                row.purpose(), detail, ip);
        byte[] bytes = row.content().getBytes(StandardCharsets.UTF_8);
        return new ExportDownload(row.id(), "admin-audit-export-" + row.id() + ".csv", bytes);
    }

    private ExportJobSummary requireOwned(UUID actorId, UUID exportId) {
        List<ExportJobSummary> rows = jdbc.query("""
                SELECT id, requested_by, filters::text AS filters, purpose, status, row_count,
                       total_rows, processed_rows, max_rows, byte_size, error, created_at,
                       started_at, finished_at, expires_at
                FROM admin_audit_exports
                WHERE id = ? AND requested_by = ?
                """, this::mapSummary, exportId, actorId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Export not found");
        }
        return rows.getFirst();
    }

    private void consume(String bucket, long capacity, String message) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                bucket, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private ExportJobSummary mapSummary(ResultSet rs, int rowNum) throws SQLException {
        return new ExportJobSummary(
                rs.getObject("id", UUID.class),
                rs.getObject("requested_by", UUID.class),
                parseFilters(rs.getString("filters")),
                rs.getString("purpose"),
                rs.getString("status"),
                rs.getInt("row_count"),
                rs.getInt("total_rows"),
                rs.getInt("processed_rows"),
                rs.getInt("max_rows"),
                rs.getObject("byte_size") == null ? null : rs.getLong("byte_size"),
                rs.getString("error"),
                instant(rs, "created_at"),
                instant(rs, "started_at"),
                instant(rs, "finished_at"),
                instant(rs, "expires_at"));
    }

    private Map<String, Object> parseFilters(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() { });
        } catch (JsonProcessingException failure) {
            return Map.of();
        }
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Failed to serialize export filters", failure);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private record DownloadRow(UUID id, String purpose, String status, int rowCount,
                               String content, Instant expiresAt) {
    }
}
