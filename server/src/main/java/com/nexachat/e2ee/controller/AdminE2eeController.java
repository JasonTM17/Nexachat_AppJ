package com.nexachat.e2ee.controller;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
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
import com.nexachat.e2ee.service.E2eeSettingsService;
/**
 * ADMIN-only control plane for end-to-end encryption policy, aggregate stats,
 * public device-key metadata/revocation, and emergency conversation disablement.
 * Every route — reads included — requires {@code ADMIN}; message content and
 * private keys are never exposed.
 */
@RestController
@Profile("!test")
@Validated
@RequestMapping("/api/v1/admin/e2ee")
public class AdminE2eeController {

    public record UpdateSettingsRequest(
            @NotNull Long expectedRevision,
            Boolean activationEnabled,
            @NotNull Boolean requireV2,
            Boolean settingsUiEnabled,
            @NotNull @Min(1) @Max(20) Integer maxActiveDevices,
            @NotBlank @Size(max = 500) String reason) {
    }

    public record ReasonRequest(@NotBlank @Size(max = 500) String reason) {
    }

    private final E2eeSettingsService settingsService;
    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;

    public AdminE2eeController(E2eeSettingsService settingsService, AdminStepUpService stepUpService,
                               ClientIpResolver clientIpResolver) {
        this.settingsService = settingsService;
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping
    public E2eeSettingsService.AdminSnapshot snapshot() {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return settingsService.adminSnapshot();
    }

    @PatchMapping("/settings")
    public E2eeSettingsService.AdminSnapshot updateSettings(
            @Valid @RequestBody UpdateSettingsRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        if (body == null || body.expectedRevision() == null || body.requireV2() == null
                || body.maxActiveDevices() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "expectedRevision, requireV2 and maxActiveDevices are required");
        }
        String reason = E2eeSettingsService.requireReason(body.reason());
        if (body.maxActiveDevices() < E2eeSettingsService.MIN_MAX_ACTIVE_DEVICES
                || body.maxActiveDevices() > E2eeSettingsService.MAX_CONFIGURABLE_DEVICES) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "maxActiveDevices must be between " + E2eeSettingsService.MIN_MAX_ACTIVE_DEVICES
                            + " and " + E2eeSettingsService.MAX_CONFIGURABLE_DEVICES);
        }
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_E2EE_ADMIN);
        return settingsService.updatePolicy(
                body.expectedRevision(),
                body.activationEnabled(),
                body.requireV2(),
                body.settingsUiEnabled(),
                body.maxActiveDevices(),
                reason,
                actor.userId(),
                AdminGuard.role(),
                clientIp(request));
    }

    @GetMapping("/conversations")
    public AdminAuditService.Page<E2eeSettingsService.ConversationSummary> conversations(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "ENABLED") String state,
            @RequestParam(required = false) Integer version,
            @RequestParam(required = false) @Size(max = E2eeSettingsService.MAX_SEARCH_LENGTH) String q) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return settingsService.listConversations(page, size, state, version, q);
    }

    @GetMapping("/conversations/{conversationId}")
    public ResponseEntity<E2eeSettingsService.ConversationDetail> conversationDetail(
            @PathVariable UUID conversationId) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.conversationDetail(conversationId));
    }

    @GetMapping("/devices")
    public ResponseEntity<AdminAuditService.Page<E2eeSettingsService.DeviceRosterEntry>> devices(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "ACTIVE") String status,
            @RequestParam(required = false) Boolean supportsV2,
            @RequestParam(required = false) UUID userId,
            @RequestParam(required = false) UUID deviceId,
            @RequestParam(required = false) @Size(max = E2eeSettingsService.MAX_SEARCH_LENGTH) String q) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.listDevices(page, size, status, supportsV2, userId,
                        deviceId, q));
    }

    @GetMapping("/over-cap")
    public ResponseEntity<E2eeSettingsService.OverCapPage> overCap(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) @Size(max = E2eeSettingsService.MAX_SEARCH_LENGTH) String q) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.listOverCap(page, size, q));
    }

    @GetMapping("/policy/history")
    public ResponseEntity<AdminAuditService.Page<E2eeSettingsService.PolicyHistoryEntry>> policyHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.listPolicyHistory(page, size));
    }

    @PostMapping("/conversations/{conversationId}/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disableConversation(
            @PathVariable UUID conversationId,
            @Valid @RequestBody ReasonRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String reason = E2eeSettingsService.requireReason(body == null ? null : body.reason());
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_E2EE_ADMIN);
        settingsService.adminDisableConversationE2ee(
                conversationId, reason, actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @GetMapping("/users/{userId}/devices")
    public List<E2eeSettingsService.DeviceMetadata> userDevices(@PathVariable UUID userId) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settingsService.requireLiveAdmin(actor.userId());
        return settingsService.listUserDevices(userId);
    }

    @PostMapping("/users/{userId}/revoke-all")
    public ResponseEntity<E2eeSettingsService.RevokeAllResult> revokeAllDevices(
            @PathVariable UUID userId,
            @Valid @RequestBody ReasonRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String reason = E2eeSettingsService.requireReason(body == null ? null : body.reason());
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_E2EE_ADMIN);
        E2eeSettingsService.RevokeAllResult result = settingsService.adminRevokeAllDevices(
                userId, reason, actor.userId(), AdminGuard.role(), clientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(result);
    }

    @PostMapping("/devices/{deviceId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeDevice(
            @PathVariable UUID deviceId,
            @Valid @RequestBody ReasonRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String reason = E2eeSettingsService.requireReason(body == null ? null : body.reason());
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_E2EE_ADMIN);
        settingsService.adminRevokeDevice(
                deviceId, reason, actor.userId(), AdminGuard.role(), clientIp(request));
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }
}
