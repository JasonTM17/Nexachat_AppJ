package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.service.AdminOpsStatusService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Admin Ops/Release dashboard backend:
 * <ul>
 *   <li>{@code GET /api/v1/admin/ops/status} — staff snapshot (release,
 *       Flyway/DB, alert pipeline, queue, peers/TLS, backup freshness, drift).</li>
 *   <li>{@code GET|PUT /api/v1/admin/ops/alert-pipeline} — ADMIN-only runtime
 *       alert pipeline controls with optimistic revision guard, mandatory
 *       reason and before/after audit.</li>
 *   <li>{@code GET|PUT /api/v1/admin/ops/release-expectation} — expected
 *       release override for deploy drift detection; PUT is ADMIN-only and
 *       audited.</li>
 * </ul>
 * Every route returns {@code Cache-Control: no-store}; {@code /api/v1/admin/**}
 * already requires a staff role and adds no-store in the security filter chain.
 */
@RestController
@RequestMapping("/api/v1/admin/ops")
public class AdminOpsController {

    public record AlertPipelineRequest(
            @NotNull Boolean enabled,
            @NotNull Boolean dryRun,
            @NotNull Boolean referenceOnly,
            @NotNull @Min(0) Long expectedRevision,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record ReleaseExpectationRequest(
            @Size(max = 64) String sha,
            @Size(max = 64) String version,
            @Size(max = 64) String tag,
            @NotNull @Min(0) Long expectedRevision,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record ResetSettingsRequest(
            @NotNull @Min(0) Long expectedRevision,
            @NotBlank @Size(max = 500) String reason) {
    }

    private final AdminOpsStatusService statusService;
    private final AdminOpsSettingsService settingsService;
    private final ClientIpResolver clientIpResolver;

    public AdminOpsController(AdminOpsStatusService statusService,
                              AdminOpsSettingsService settingsService,
                              ClientIpResolver clientIpResolver) {
        this.statusService = statusService;
        this.settingsService = settingsService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping("/status")
    public ResponseEntity<AdminOpsStatusService.OpsStatus> status() {
        AdminGuard.requireStaff();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(statusService.status());
    }

    @GetMapping("/alert-pipeline")
    public ResponseEntity<AdminOpsSettingsService.AlertPipelineSettings> alertPipeline() {
        AdminGuard.requireAdmin();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.effectiveAlertPipeline());
    }

    @PutMapping("/alert-pipeline")
    public ResponseEntity<AdminOpsSettingsService.AlertPipelineSettings> updateAlertPipeline(
            @Valid @RequestBody AlertPipelineRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        AdminOpsSettingsService.AlertPipelineSettings updated = settingsService.updateAlertPipeline(
                body.expectedRevision(),
                body.enabled(),
                body.dryRun(),
                body.referenceOnly(),
                body.reason(),
                actor.userId(),
                AdminGuard.role(),
                clientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(updated);
    }

    @DeleteMapping("/alert-pipeline")
    public ResponseEntity<AdminOpsSettingsService.AlertPipelineSettings> resetAlertPipeline(
            @Valid @RequestBody ResetSettingsRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.resetAlertPipeline(
                        body.expectedRevision(),
                        body.reason(),
                        actor.userId(),
                        AdminGuard.role(),
                        clientIp(request)));
    }

    @GetMapping("/release-expectation")
    public ResponseEntity<AdminOpsSettingsService.ReleaseExpectationView> releaseExpectation() {
        AdminGuard.requireStaff();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.effectiveReleaseExpectation());
    }

    @PutMapping("/release-expectation")
    public ResponseEntity<AdminOpsSettingsService.ReleaseExpectationView> updateReleaseExpectation(
            @Valid @RequestBody ReleaseExpectationRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        AdminOpsSettingsService.ReleaseExpectationView updated =
                settingsService.updateReleaseExpectation(
                        body.sha(),
                        body.version(),
                        body.tag(),
                        body.expectedRevision(),
                        body.reason(),
                        actor.userId(),
                        AdminGuard.role(),
                        clientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(updated);
    }

    @DeleteMapping("/release-expectation")
    public ResponseEntity<AdminOpsSettingsService.ReleaseExpectationView> resetReleaseExpectation(
            @Valid @RequestBody ResetSettingsRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.resetReleaseExpectation(
                        body.expectedRevision(),
                        body.reason(),
                        actor.userId(),
                        AdminGuard.role(),
                        clientIp(request)));
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }
}
