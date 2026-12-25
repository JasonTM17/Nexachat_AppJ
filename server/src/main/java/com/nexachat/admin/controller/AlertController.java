package com.nexachat.admin.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.repository.ContentSafetySignalRepository;
import com.nexachat.admin.repository.SafetySignalRepository;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AlertService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.AdminText;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
/**
 * Alert queue and analyst workflow ({@code /api/v1/admin/alerts**}). The
 * alert reveal endpoint is separate from per-account investigations.
 * It is rate-limited, reason-required and audited both ways.
 */
@RestController
@RequestMapping("/api/v1/admin/alerts")
public class AlertController {

    private final AlertService alertService;
    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;
    private final AdminProperties properties;

    private final SafetySignalRepository signals;
    private final ContentSafetySignalRepository contentSignals;

    public AlertController(AlertService alertService, AdminStepUpService stepUpService,
                           ClientIpResolver clientIpResolver,
                           SafetySignalRepository signals,
                           ContentSafetySignalRepository contentSignals,
                           AdminProperties properties) {
        this.signals = signals;
        this.contentSignals = contentSignals;
        this.alertService = alertService;
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
        this.properties = properties;
    }

    public record UpdateRequest(String status, UUID assigneeId,
                                @Size(max = 500) String reason) {
    }

    public record AssignmentRequest(@JsonProperty(required = true) UUID assigneeId,
                                    @NotNull @PositiveOrZero Long expectedRevision,
                                    @Size(max = 500) String reason) {
    }

    public record NoteRequest(@NotBlank @Size(max = 1000) String body) {
    }

    public record ActionRequest(@NotBlank String action,
                                @NotBlank @Size(max = 500) String reason) {
    }

    public record BulkDismissRequest(@NotEmpty @Size(max = 200) List<@NotNull UUID> ids,
                                     @NotBlank @Size(max = 500) String reason) {
    }

    public record RevealRequest(@NotBlank @Size(max = 500) String reason) {
    }

    public record AlertPage(List<AlertService.AlertSummary> items, int page, int size, long total,
                            boolean hasMore, List<SafetySignalRepository.Signal> safetySignals,
                            List<ContentSafetySignalRepository.ContentSignal> contentSignals,
                            boolean legacyRevealEnabled) {}

    @GetMapping
    public AlertPage list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String assignee,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        boolean unassigned = ModerationQueueController.isUnassigned(assignee);
        UUID assigneeId = ModerationQueueController.parseAssignee(assignee, actor.userId());
        var history = alertService.list(status, severity, category, assigneeId, unassigned,
                from, to, page, size);
        boolean admin = AdminGuard.role() == com.nexachat.user.entity.User.Role.ADMIN;
        return new AlertPage(history.items(), history.page(), history.size(), history.total(),
                history.hasMore(), admin ? signals.recent() : List.of(),
                admin ? contentSignals.recent() : List.of(),
                !properties.alerts().referenceOnly());
    }

    @GetMapping("/assignees")
    public List<AlertService.Assignee> assignees() {
        AdminGuard.requireStaff();
        return alertService.assignees();
    }

    @GetMapping("/{alertId}")
    public AlertService.AlertDetail detail(@PathVariable UUID alertId) {
        AdminGuard.requireStaff();
        return alertService.detail(alertId);
    }

    @PatchMapping("/{alertId}")
    public AlertService.AlertDetail update(@PathVariable UUID alertId,
                                           @Valid @RequestBody UpdateRequest body,
                                           HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        return alertService.update(alertId, body.status(), body.assigneeId(), body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PatchMapping("/{alertId}/assignment")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assign(@PathVariable UUID alertId,
                       @Valid @RequestBody AssignmentRequest body,
                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        alertService.assign(alertId, body.assigneeId(), body.expectedRevision(),
                body.reason(), actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/{alertId}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    public void addNote(@PathVariable UUID alertId,
                        @Valid @RequestBody NoteRequest body,
                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        alertService.addNote(alertId, body.body(), actor.userId(), AdminGuard.role(),
                clientIp(request));
    }

    @PostMapping("/{alertId}/actions")
    public AlertService.AlertDetail action(@PathVariable UUID alertId,
                                           @Valid @RequestBody ActionRequest body,
                                           HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        return alertService.action(alertId, body.action(), body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/{alertId}/reveal")
    public AlertService.RevealResult reveal(@PathVariable UUID alertId,
                                            @Valid @RequestBody RevealRequest body,
                                            HttpServletRequest request) {
        // Plaintext reveal is ADMIN-only, matching message monitoring and
        // login/activity investigation. The service enforces the live ADMIN
        // check and audits not-admin refusals, so a moderator's 403 leaves an
        // ALERT_REVEAL denial row instead of being rejected silently here.
        // A request-scoped ADMIN authority must also present a fresh step-up
        // token; non-admin callers fall through to the audited NOT_ADMIN denial.
        JwtPrincipal actor = AdminGuard.requireStaff();
        AdminText.rejectNul(body == null ? null : body.reason(), "reason");
        String cleanReason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (cleanReason.isEmpty() || cleanReason.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reveal reason between 1 and 500 characters is required");
        }
        if (AdminGuard.role() == com.nexachat.user.entity.User.Role.ADMIN) {
            // Cheap non-sensitive target pre-check before the step-up token is
            // redeemed: a missing alert (404) must not burn a fresh ceremony.
            // Content-eligibility refusals stay in the service after redemption
            // and intentionally leave the single-use token consumed.
            alertService.requireRevealTarget(alertId, body.reason(), actor.userId(),
                    AdminGuard.role(), clientIp(request));
            stepUpService.require(request, actor, AdminStepUpService.PURPOSE_CONTENT_REVEAL);
        }
        return alertService.reveal(alertId, body.reason(), actor.userId(), AdminGuard.role(),
                clientIp(request));
    }

    @PostMapping("/bulk-dismiss")
    public Map<String, Integer> bulkDismiss(@Valid @RequestBody BulkDismissRequest body,
                                            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        int dismissed = alertService.bulkDismiss(body.ids(), body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
        return Map.of("dismissed", dismissed);
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }
}
