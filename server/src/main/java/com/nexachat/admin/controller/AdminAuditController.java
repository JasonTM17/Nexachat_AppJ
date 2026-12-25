package com.nexachat.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.dto.AdminAuditRequests;
import com.nexachat.admin.model.AdminAuditCursor;
import com.nexachat.admin.model.AdminAuditFilters;
import com.nexachat.admin.model.AdminLiveRole;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminAuditCsv;
import com.nexachat.admin.support.AdminGuard;
/**
 * Read-only, filtered view over the append-only admin audit log.
 *
 * <p>Every list/export call is purpose-bound ({@code purpose} query
 * parameter), rate-limited per actor and audited. Offset pagination stays
 * compatible with the existing console while {@code cursor}/{@code afterId}
 * switch to a primary-key keyset scan and the response carries
 * {@code nextCursor}/{@code nextAfterId}.
 */
@RestController
@Validated
@RequestMapping("/api/v1/admin/audit")
public class AdminAuditController {

    private static final MediaType CSV_UTF8 = MediaType.parseMediaType("text/csv; charset=utf-8");
    private static final DateTimeFormatter FILENAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final long EXPORT_PER_MINUTE = 10;
    private static final long READ_PER_MINUTE = 60;

    private final AdminAuditService auditService;
    private final JdbcTemplate jdbc;
    private final QuotaStore limits;
    private final ClientIpResolver clientIpResolver;
    private final ObjectMapper objectMapper;

    public AdminAuditController(AdminAuditService auditService, JdbcTemplate jdbc,
                                QuotaStore limits, ClientIpResolver clientIpResolver,
                                ObjectMapper objectMapper) {
        this.auditService = auditService;
        this.jdbc = jdbc;
        this.limits = limits;
        this.clientIpResolver = clientIpResolver;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    @Transactional
    public AdminAuditService.AuditPage list(
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) @Size(max = 50) String action,
            @RequestParam(required = false) @Size(max = 50) String targetType,
            @RequestParam(required = false) @Size(max = 64) String targetId,
            @RequestParam(required = false) @Size(max = 64) String ip,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) @Size(max = 128) String cursor,
            @RequestParam(required = false) Long afterId,
            @RequestParam(required = false) @Size(max = 200) String purpose,
            HttpServletRequest request) {
        JwtPrincipal principal = AdminGuard.requireStaff();
        UUID actor = principal.userId();
        String cleanPurpose = AdminAuditRequests.requirePurpose(purpose);
        Long beforeId = resolveBeforeId(cursor, afterId);
        int safeSize = size <= 0 ? 25 : Math.min(size, 100);
        int safePage = Math.max(0, page);
        AdminAuditFilters filterShape = new AdminAuditFilters(actorId, action, targetType,
                targetId, ip, from, to);
        consume("audit-read:" + actor, READ_PER_MINUTE, "Too many audit read requests");

        AdminAuditService.AuditPage result = auditService.searchCursor(actorId, action,
                targetType, targetId, ip, from, to, safePage, safeSize, beforeId);

        // Throttle one AUDIT_READ evidence row per actor/purpose/filter/minute.
        String throttleKey = actor + "|" + cleanPurpose + "|" + filterShape.signature();
        if (auditService.claimReadAudit(throttleKey)) {
            Map<String, Object> detail = new LinkedHashMap<>();
            if (actorId != null) detail.put("actorId", actorId.toString());
            if (filterShape.action() != null) detail.put("action", filterShape.action());
            if (filterShape.targetType() != null) detail.put("targetType", filterShape.targetType());
            if (filterShape.targetId() != null) detail.put("targetId", filterShape.targetId());
            if (filterShape.ip() != null) detail.put("ip", filterShape.ip());
            if (from != null) detail.put("from", from.toString());
            if (to != null) detail.put("to", to.toString());
            detail.put("mode", beforeId == null ? "OFFSET" : "CURSOR");
            detail.put("page", safePage);
            detail.put("size", safeSize);
            if (beforeId != null) detail.put("beforeId", beforeId);
            detail.put("rowCount", result.items().size());
            detail.put("hasMore", result.hasMore());
            auditService.record(actor, AdminGuard.role(), "AUDIT_READ", "AUDIT", null,
                    cleanPurpose, detail, clientIpResolver.rateLimitClientIp(request));
        }
        return result;
    }

    /**
     * Bounded CSV export of the same filtered audit log, ADMIN-only with a
     * live database role check. Every export appends one {@code AUDIT_EXPORT}
     * row after reading the rows, so the export action itself is never part
     * of the returned CSV and cannot be skipped: the row commits with the
     * response.
     */
    @GetMapping("/export")
    @Transactional
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) @Size(max = 50) String action,
            @RequestParam(required = false) @Size(max = 50) String targetType,
            @RequestParam(required = false) @Size(max = 64) String targetId,
            @RequestParam(required = false) @Size(max = 64) String ip,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) @Size(max = 200) String purpose,
            HttpServletRequest request) {
        UUID actor = requireLiveAdmin();
        String cleanPurpose = AdminAuditRequests.requirePurpose(purpose);
        // Apply the same filter validation as the audit list (NUL bytes,
        // bounded strings, from <= to) before consuming rate-limit budget.
        AdminAuditFilters filters = AdminAuditFilters.of(actorId, action, targetType,
                targetId, ip, from, to);
        RateLimitService.Consumption consumption = limits.tryConsume(
                "audit-export:" + actor, EXPORT_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many audit exports",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        List<AdminAuditService.Entry> entries = auditService.newest(
                filters.actorId(), filters.action(), filters.targetType(), filters.targetId(),
                filters.ip(), filters.from(), filters.to(),
                AdminAuditService.EXPORT_MAX_ROWS);
        Map<String, Object> detail = new LinkedHashMap<>();
        if (filters.actorId() != null) detail.put("actorId", filters.actorId().toString());
        if (filters.action() != null) detail.put("action", filters.action());
        if (filters.targetType() != null) detail.put("targetType", filters.targetType());
        if (filters.targetId() != null) detail.put("targetId", filters.targetId());
        if (filters.ip() != null) detail.put("ip", filters.ip());
        if (filters.from() != null) detail.put("from", filters.from().toString());
        if (filters.to() != null) detail.put("to", filters.to().toString());
        detail.put("purpose", cleanPurpose);
        detail.put("rowCount", entries.size());
        detail.put("limit", AdminAuditService.EXPORT_MAX_ROWS);
        // Match the other admin mutation/audit writers: the audit row records
        // the request's IP instead of dropping attribution when a shared proxy
        // has no per-user forwarded address.
        auditService.record(actor, AdminGuard.role(), "AUDIT_EXPORT", "AUDIT", null,
                cleanPurpose, detail, clientIpResolver.rateLimitClientIp(request));
        String csv = AdminAuditCsv.render(entries, objectMapper);
        String filename = "admin-audit-" + FILENAME_TIMESTAMP.format(Instant.now()) + ".csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(CSV_UTF8);
        headers.setCacheControl(CacheControl.noStore());
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + filename + "\"");
        return new ResponseEntity<>(csv.getBytes(StandardCharsets.UTF_8), headers, HttpStatus.OK);
    }

    private void consume(String bucket, long capacity, String message) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                bucket, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static Long resolveBeforeId(String cursor, Long afterId) {
        if (cursor != null && afterId != null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Specify either cursor or afterId, not both");
        }
        if (cursor != null) {
            try {
                return AdminAuditCursor.decode(cursor);
            } catch (IllegalArgumentException failure) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid cursor");
            }
        }
        if (afterId != null) {
            if (afterId < 1) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "afterId must be positive");
            }
            return afterId;
        }
        return null;
    }

    private UUID requireLiveAdmin() {
        UUID actor = AdminGuard.requireAdmin().userId();
        // The JWT filter can cache a prior session; re-check the live role and
        // account state under a FOR SHARE row lock (the caller is @Transactional
        // and appends an AUDIT_EXPORT row) before any audit rows leave the server.
        AdminLiveRole.requireActiveAdminLocked(jdbc, actor);
        return actor;
    }
}
