package com.nexachat.report.admin.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nexachat.admin.controller.ModerationQueueController;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.AdminText;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
import com.nexachat.report.admin.dto.AdminReportPage;
import com.nexachat.report.admin.dto.AdminSafetyReportResponse;
import com.nexachat.report.admin.dto.ReportBulkResult;
import com.nexachat.report.admin.dto.ReportTimelineResponse;
import com.nexachat.report.admin.service.AdminReportEvidenceService;
import com.nexachat.report.admin.service.AdminSafetyReportService;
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
    private final AdminReportEvidenceService evidenceService;
    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;

    public AdminSafetyReportController(AdminSafetyReportService service,
                                       AdminReportEvidenceService evidenceService,
                                       AdminStepUpService stepUpService,
                                       ClientIpResolver clientIpResolver) {
        this.service = service;
        this.evidenceService = evidenceService;
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
    }

    public record ResolveRequest(@NotBlank String status, @Size(max = 500) String reason,
                                 @PositiveOrZero Long expectedRevision, String expectedStatus) {
    }

    public record AssignmentRequest(@JsonProperty(required = true) UUID assigneeId,
                                    @NotNull @PositiveOrZero Long expectedRevision) {
    }

    public record NoteRequest(@NotBlank @Size(max = 2000) String body) {
    }

    public record BulkAssignRequest(@NotEmpty @Size(max = 50) List<@NotNull UUID> reportIds,
                                    UUID assigneeId, boolean release,
                                    @PositiveOrZero Long expectedRevision) {
    }

    public record BulkResolveRequest(@NotEmpty @Size(max = 50) List<@NotNull UUID> reportIds,
                                     @NotBlank String status, @Size(max = 500) String reason,
                                     @PositiveOrZero Long expectedRevision, String expectedStatus) {
    }

    public record EvidenceRequest(
            @NotBlank @Pattern(regexp = "FRAUD|IMPERSONATION|HARASSMENT|SECURITY") String purpose,
            @NotBlank @Size(max = 500) String reason) {
    }

    @GetMapping
    public ResponseEntity<AdminReportPage<AdminSafetyReportResponse>> reports(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String assignee,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(required = false) Integer slaHours,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        boolean unassigned = ModerationQueueController.isUnassigned(assignee);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.reports(status, targetType,
                        ModerationQueueController.parseAssignee(assignee, actor.userId()),
                        unassigned, overdue, slaHours, page, size));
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
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.assign(actor.userId(), AdminGuard.role(), reportId, body.assigneeId(),
                body.expectedRevision(), clientIpResolver.rateLimitClientIp(request));
    }

    @PostMapping("/{reportId}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolve(@PathVariable UUID reportId, @Valid @RequestBody ResolveRequest body,
                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.resolve(actor.userId(), AdminGuard.role(), reportId, body.status(), body.reason(),
                body.expectedRevision(), body.expectedStatus(),
                clientIpResolver.rateLimitClientIp(request));
    }

    @GetMapping("/{reportId}/timeline")
    public ResponseEntity<ReportTimelineResponse> timeline(@PathVariable UUID reportId) {
        AdminGuard.requireStaff();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.timeline(reportId));
    }

    @PostMapping("/{reportId}/notes")
    public ResponseEntity<ReportTimelineResponse.Note> addNote(@PathVariable UUID reportId,
                                                               @Valid @RequestBody NoteRequest body,
                                                               HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        ReportTimelineResponse.Note note = service.addNote(actor.userId(), AdminGuard.role(),
                reportId, body.body(), clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(note);
    }

    @PostMapping("/bulk/assign")
    public ResponseEntity<ReportBulkResult> bulkAssign(@Valid @RequestBody BulkAssignRequest body,
                                                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        if (body.release() && body.assigneeId() != null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "release cannot be combined with assigneeId");
        }
        UUID targetAssignee = body.release()
                ? null
                : (body.assigneeId() == null ? actor.userId() : body.assigneeId());
        ReportBulkResult result = service.bulkAssign(actor.userId(), AdminGuard.role(),
                body.reportIds(), targetAssignee, body.expectedRevision(),
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping("/bulk/resolve")
    public ResponseEntity<ReportBulkResult> bulkResolve(@Valid @RequestBody BulkResolveRequest body,
                                                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        ReportBulkResult result = service.bulkResolve(actor.userId(), AdminGuard.role(),
                body.reportIds(), body.status(), body.reason(), body.expectedRevision(),
                body.expectedStatus(), clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    /**
     * Audited plaintext evidence view for a MESSAGE report. ADMIN-only with
     * live re-check, same disclosure protections as message monitoring, and
     * no-store response.
     */
    @PostMapping("/{reportId}/evidence")
    public ResponseEntity<AdminReportEvidenceService.Evidence> evidence(
            @PathVariable UUID reportId, @Valid @RequestBody EvidenceRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        validateEvidenceRequest(body);
        if (AdminGuard.role() == User.Role.ADMIN) {
            stepUpService.require(request, actor, AdminStepUpService.PURPOSE_CONTENT_REVEAL);
        }
        AdminReportEvidenceService.Evidence evidence = evidenceService.viewEvidence(actor,
                AdminGuard.role(), reportId, body.purpose(), body.reason(),
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(evidence);
    }

    private static void validateEvidenceRequest(EvidenceRequest body) {
        if (body == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Request body is required");
        }
        AdminText.rejectNul(body.purpose(), "purpose");
        AdminText.rejectNul(body.reason(), "reason");
        if (body.purpose() == null || !java.util.Set.of(
                "FRAUD", "IMPERSONATION", "HARASSMENT", "SECURITY").contains(body.purpose())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown evidence purpose");
        }
        String cleanReason = body.reason() == null ? "" : body.reason().strip();
        if (cleanReason.isEmpty() || cleanReason.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
    }
}
