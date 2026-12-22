package com.nexachat.report.admin;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nexachat.admin.AdminAuditService;
import com.nexachat.admin.AdminGuard;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Staff triage queue for safety-domain abuse reports ({@code USER},
 * {@code MESSAGE}, {@code CONVERSATION}). The {@code ADMIN|MODERATOR} gate is
 * applied by the security filter chain; the response is {@code no-store}
 * because message reports may carry report evidence text.
 */
@RestController
@RequestMapping("/api/v1/admin/reports")
public class AdminSafetyReportController {

    private final AdminSafetyReportService service;
    private final ClientIpResolver clientIpResolver;

    public AdminSafetyReportController(AdminSafetyReportService service,
                                       ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    public record ResolveRequest(@NotBlank String status, @Size(max = 500) String reason) {
    }

    public record AssignmentRequest(@JsonProperty(required = true) UUID assigneeId,
                                    @NotNull @PositiveOrZero Long expectedRevision) {
    }

    @GetMapping
    public ResponseEntity<AdminAuditService.Page<AdminSafetyReportResponse>> reports(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String assignee,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        boolean unassigned = "UNASSIGNED".equals(assignee);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.reports(status, targetType, assigneeId(assignee, actor.userId()),
                        unassigned, page, size));
    }

    @GetMapping("/assignees")
    public List<AdminSafetyReportService.Assignee> assignees() {
        AdminGuard.requireStaff();
        return service.assignees();
    }

    @PatchMapping("/{reportId}/assignment")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assign(@PathVariable UUID reportId, @Valid @RequestBody AssignmentRequest body,
                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        service.assign(actor.userId(), AdminGuard.role(), reportId, body.assigneeId(),
                body.expectedRevision(), clientIpResolver.rateLimitClientIp(request));
    }

    @PostMapping("/{reportId}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolve(@PathVariable UUID reportId, @Valid @RequestBody ResolveRequest body,
                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        service.resolve(actor.userId(), AdminGuard.role(), reportId, body.status(), body.reason(),
                clientIpResolver.rateLimitClientIp(request));
    }

    private static UUID assigneeId(String filter, UUID actorId) {
        if (filter == null || filter.isBlank() || "UNASSIGNED".equals(filter)) {
            return null;
        }
        if ("ME".equals(filter)) {
            return actorId;
        }
        try {
            UUID id = UUID.fromString(filter);
            if (id.toString().equalsIgnoreCase(filter)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Same validation envelope for malformed and non-canonical ids.
        }
        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown assignee filter");
    }
}
