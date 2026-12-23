package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.ClientIpResolver;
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

/** Read-only, filtered view over the append-only admin audit log. */
@RestController
@Validated
@RequestMapping("/api/v1/admin/audit")
public class AdminAuditController {

    private static final MediaType CSV_UTF8 = MediaType.parseMediaType("text/csv; charset=utf-8");
    private static final DateTimeFormatter FILENAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final long EXPORT_PER_MINUTE = 10;

    private final AdminAuditService auditService;
    private final JdbcTemplate jdbc;
    private final RateLimitService limits;
    private final ClientIpResolver clientIpResolver;
    private final ObjectMapper objectMapper;

    public AdminAuditController(AdminAuditService auditService, JdbcTemplate jdbc,
                                RateLimitService limits, ClientIpResolver clientIpResolver,
                                ObjectMapper objectMapper) {
        this.auditService = auditService;
        this.jdbc = jdbc;
        this.limits = limits;
        this.clientIpResolver = clientIpResolver;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public AdminAuditService.Page<AdminAuditService.Entry> list(
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) @Size(max = 50) String action,
            @RequestParam(required = false) @Size(max = 50) String targetType,
            @RequestParam(required = false) @Size(max = 64) String targetId,
            @RequestParam(required = false) @Size(max = 64) String ip,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        AdminGuard.requireStaff();
        int safeSize = size <= 0 ? 25 : Math.min(size, 100);
        int safePage = Math.max(0, page);
        return auditService.search(actorId, action, targetType, targetId, ip, from, to,
                safePage, safeSize);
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
            HttpServletRequest request) {
        UUID actor = requireLiveAdmin();
        RateLimitService.Consumption consumption = limits.tryConsume(
                "audit-export:" + actor, EXPORT_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many audit exports",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        List<AdminAuditService.Entry> entries = auditService.newest(
                actorId, action, targetType, targetId, ip, from, to,
                AdminAuditService.EXPORT_MAX_ROWS);
        Map<String, Object> detail = new LinkedHashMap<>();
        if (actorId != null) detail.put("actorId", actorId.toString());
        if (action != null && !action.isBlank()) detail.put("action", action.trim());
        if (targetType != null && !targetType.isBlank()) detail.put("targetType", targetType.trim());
        if (targetId != null && !targetId.isBlank()) detail.put("targetId", targetId.trim());
        if (ip != null && !ip.isBlank()) detail.put("ip", ip.trim());
        if (from != null) detail.put("from", from.toString());
        if (to != null) detail.put("to", to.toString());
        detail.put("rowCount", entries.size());
        detail.put("limit", AdminAuditService.EXPORT_MAX_ROWS);
        // Match the other admin mutation/audit writers: the audit row records
        // the request's IP instead of dropping attribution when a shared proxy
        // has no per-user forwarded address.
        auditService.record(actor, AdminGuard.role(), "AUDIT_EXPORT", "AUDIT", null, null,
                detail, clientIpResolver.rateLimitClientIp(request));
        String csv = AdminAuditCsv.render(entries, objectMapper);
        String filename = "admin-audit-" + FILENAME_TIMESTAMP.format(Instant.now()) + ".csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(CSV_UTF8);
        headers.setCacheControl(CacheControl.noStore());
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + filename + "\"");
        return new ResponseEntity<>(csv.getBytes(StandardCharsets.UTF_8), headers, HttpStatus.OK);
    }

    private UUID requireLiveAdmin() {
        UUID actor = AdminGuard.requireAdmin().userId();
        // The JWT filter can cache a prior session; re-check the live role and
        // account state under a row lock before any audit rows leave the server.
        List<UUID> active = jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role = 'ADMIN'
                    AND suspended_at IS NULL AND deleted_at IS NULL FOR SHARE
                """, UUID.class, actor);
        if (active.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        return actor;
    }
}
