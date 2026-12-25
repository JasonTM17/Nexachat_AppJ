package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.ModerationQueueService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Unified staff moderation queue ({@code /api/v1/admin/moderation/queue}).
 * Read-only projection over reports, alerts and content-safety signals. The
 * response is {@code no-store} because queue metadata is staff-only.
 */
@RestController
@RequestMapping("/api/v1/admin/moderation")
public class ModerationQueueController {

    private final ModerationQueueService service;

    public ModerationQueueController(ModerationQueueService service) {
        this.service = service;
    }

    @GetMapping("/queue")
    public ResponseEntity<AdminAuditService.Page<ModerationQueueService.QueueItem>> queue(
            @RequestParam(required = false) List<String> source,
            @RequestParam(required = false) List<String> sources,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String assignee,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "24") int slaHours,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        boolean unassigned = "UNASSIGNED".equalsIgnoreCase(safeTrim(assignee));
        UUID assigneeId = parseAssignee(assignee, actor.userId());
        List<String> selectedSources = new java.util.ArrayList<>();
        if (source != null) {
            selectedSources.addAll(source);
        }
        if (sources != null) {
            selectedSources.addAll(sources);
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.queue(selectedSources, status, assigneeId, unassigned, from, to,
                        overdue, slaHours, page, size));
    }

    public static UUID parseAssignee(String filter, UUID actorId) {
        String clean = safeTrim(filter);
        if (clean == null || clean.isEmpty() || "UNASSIGNED".equalsIgnoreCase(clean)) {
            return null;
        }
        if ("ME".equalsIgnoreCase(clean)) {
            return actorId;
        }
        try {
            UUID id = UUID.fromString(clean);
            if (id.toString().equalsIgnoreCase(clean)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Same validation envelope for malformed and non-canonical ids.
        }
        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown assignee filter");
    }

    public static boolean isUnassigned(String filter) {
        return "UNASSIGNED".equalsIgnoreCase(safeTrim(filter));
    }

    public static String safeTrim(String value) {
        return value == null ? null : value.trim();
    }
}
