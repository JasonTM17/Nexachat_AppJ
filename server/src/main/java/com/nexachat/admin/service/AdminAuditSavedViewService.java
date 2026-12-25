package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.model.AdminAuditFilters;
import com.nexachat.admin.model.AdminLiveRole;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.AdminText;
/** Per-staff saved audit filter views (CRUD, mutations audited). */
@Service
public class AdminAuditSavedViewService {

    static final int MAX_NAME = 100;
    private static final long MUTATIONS_PER_MINUTE = 60;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final ObjectMapper objectMapper;

    public AdminAuditSavedViewService(JdbcTemplate jdbc, AdminAuditService audit,
                                      QuotaStore limits, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
        this.objectMapper = objectMapper;
    }

    public record SaveViewRequest(String name, Map<String, Object> filters) {
    }

    public record SavedView(UUID id, UUID userId, String name, Map<String, Object> filters,
                            Instant createdAt, Instant updatedAt) {
    }

    @Transactional(readOnly = true)
    public List<SavedView> list(UUID actorId) {
        AdminLiveRole.requireActiveStaff(jdbc, actorId);
        return jdbc.query("""
                SELECT id, user_id, name, filters::text AS filters, created_at, updated_at
                FROM admin_audit_saved_views
                WHERE user_id = ?
                ORDER BY updated_at DESC, name ASC
                """, this::mapView, actorId);
    }

    @Transactional
    public SavedView create(UUID actorId, SaveViewRequest request, String ip) {
        AdminLiveRole.requireActiveStaffLocked(jdbc, actorId);
        consume(actorId);
        String name = validateName(request == null ? null : request.name());
        Map<String, Object> filters = validateFilters(request == null ? null : request.filters());
        if (nameExists(actorId, name, null)) {
            throw ApiException.of(ApiErrorCode.CONFLICT,
                    "A saved view with this name already exists");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("""
                    INSERT INTO admin_audit_saved_views (id, user_id, name, filters)
                    VALUES (?, ?, ?, ?::jsonb)
                    """, id, actorId, name, toJson(filters));
        } catch (DataIntegrityViolationException duplicate) {
            throw ApiException.of(ApiErrorCode.CONFLICT,
                    "A saved view with this name already exists");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("viewId", id.toString());
        detail.put("name", name);
        detail.put("filters", filters);
        audit.record(actorId, AdminGuard.role(), "AUDIT_VIEW_CREATE", "AUDIT_VIEW",
                id.toString(), null, detail, ip);
        return requireView(actorId, id);
    }

    @Transactional
    public SavedView update(UUID actorId, UUID viewId, SaveViewRequest request, String ip) {
        AdminLiveRole.requireActiveStaffLocked(jdbc, actorId);
        consume(actorId);
        String name = validateName(request == null ? null : request.name());
        Map<String, Object> filters = validateFilters(request == null ? null : request.filters());
        List<String> existing = jdbc.queryForList("""
                SELECT name FROM admin_audit_saved_views
                WHERE id = ? AND user_id = ? FOR UPDATE
                """, String.class, viewId, actorId);
        if (existing.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Saved view not found");
        }
        if (nameExists(actorId, name, viewId)) {
            throw ApiException.of(ApiErrorCode.CONFLICT,
                    "A saved view with this name already exists");
        }
        try {
            jdbc.update("""
                    UPDATE admin_audit_saved_views
                    SET name = ?, filters = ?::jsonb, updated_at = now()
                    WHERE id = ? AND user_id = ?
                    """, name, toJson(filters), viewId, actorId);
        } catch (DataIntegrityViolationException duplicate) {
            throw ApiException.of(ApiErrorCode.CONFLICT,
                    "A saved view with this name already exists");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("viewId", viewId.toString());
        detail.put("name", name);
        detail.put("filters", filters);
        audit.record(actorId, AdminGuard.role(), "AUDIT_VIEW_UPDATE", "AUDIT_VIEW",
                viewId.toString(), null, detail, ip);
        return requireView(actorId, viewId);
    }

    @Transactional
    public void delete(UUID actorId, UUID viewId, String ip) {
        AdminLiveRole.requireActiveStaffLocked(jdbc, actorId);
        consume(actorId);
        List<String> existing = jdbc.queryForList("""
                SELECT name FROM admin_audit_saved_views
                WHERE id = ? AND user_id = ? FOR UPDATE
                """, String.class, viewId, actorId);
        if (existing.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Saved view not found");
        }
        jdbc.update("DELETE FROM admin_audit_saved_views WHERE id = ? AND user_id = ?",
                viewId, actorId);
        audit.record(actorId, AdminGuard.role(), "AUDIT_VIEW_DELETE", "AUDIT_VIEW",
                viewId.toString(), null, Map.of("viewId", viewId.toString(), "name", existing.getFirst()),
                ip);
    }

    private boolean nameExists(UUID actorId, String name, UUID excludeId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM admin_audit_saved_views
                    WHERE user_id = ? AND name = ? AND (?::uuid IS NULL OR id <> ?::uuid)
                )
                """, Boolean.class, actorId, name, excludeId, excludeId);
        return Boolean.TRUE.equals(exists);
    }

    private SavedView requireView(UUID actorId, UUID viewId) {
        List<SavedView> rows = jdbc.query("""
                SELECT id, user_id, name, filters::text AS filters, created_at, updated_at
                FROM admin_audit_saved_views
                WHERE id = ? AND user_id = ?
                """, this::mapView, viewId, actorId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Saved view not found");
        }
        return rows.getFirst();
    }

    private static String validateName(String raw) {
        if (raw == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A view name between 1 and " + MAX_NAME + " characters is required");
        }
        AdminText.rejectNul(raw, "name");
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A view name between 1 and " + MAX_NAME + " characters is required");
        }
        return trimmed;
    }

    private static Map<String, Object> validateFilters(Map<String, Object> raw) {
        return AdminAuditFilters.parseMap(raw).toMap();
    }

    private SavedView mapView(ResultSet rs, int rowNum) throws SQLException {
        return new SavedView(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("name"),
                parseFilters(rs.getString("filters")),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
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
            throw new IllegalStateException("Failed to serialize saved view filters", failure);
        }
    }

    private void consume(UUID actorId) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                "audit-views:" + actorId, MUTATIONS_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many saved-view changes",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
