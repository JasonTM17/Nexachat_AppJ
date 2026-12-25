package com.nexachat.admin.controller;


import com.nexachat.admin.service.AdminBotService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * ADMIN-only bot governance surface ({@code /api/v1/admin/bots}).
 *
 * <p>Every read and mutation re-checks the live ADMIN role. Mutations also
 * require a fresh step-up token bound to {@code BOT_GOVERNANCE} and record an
 * immutable audit row in the same transaction. Responses are {@code no-store}.</p>
 */
@RestController
@RequestMapping("/api/v1/admin/bots")
public class AdminBotController {

    private final AdminBotService service;
    private final AdminStepUpService stepUp;
    private final ClientIpResolver clientIpResolver;

    public AdminBotController(AdminBotService service, AdminStepUpService stepUp,
                              ClientIpResolver clientIpResolver) {
        this.service = service;
        this.stepUp = stepUp;
        this.clientIpResolver = clientIpResolver;
    }

    public record ReasonRequest(@NotBlank @Size(max = AdminBotService.MAX_REASON_LENGTH) String reason) {
    }

    @GetMapping
    public ResponseEntity<AdminBotService.Page> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String delivery,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        return noStore(service.list(actor.userId(), q, kind, status, delivery, page, size));
    }

    @GetMapping("/{botId}")
    public ResponseEntity<AdminBotService.Detail> detail(@PathVariable UUID botId) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        return noStore(service.detail(actor.userId(), botId));
    }

    @PostMapping("/{botId}/disable")
    public ResponseEntity<AdminBotService.Detail> disable(
            @PathVariable UUID botId, @Valid @RequestBody ReasonRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String reason = AdminBotService.requireReason(body == null ? null : body.reason());
        stepUp.require(request, actor, AdminStepUpService.PURPOSE_BOT_GOVERNANCE);
        return noStore(service.disable(actor.userId(), botId, reason,
                clientIpResolver.rateLimitClientIp(request)));
    }

    @PostMapping("/{botId}/enable")
    public ResponseEntity<AdminBotService.Detail> enable(
            @PathVariable UUID botId, @Valid @RequestBody ReasonRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String reason = AdminBotService.requireReason(body == null ? null : body.reason());
        stepUp.require(request, actor, AdminStepUpService.PURPOSE_BOT_GOVERNANCE);
        return noStore(service.enable(actor.userId(), botId, reason,
                clientIpResolver.rateLimitClientIp(request)));
    }

    @PostMapping("/{botId}/revoke-credentials")
    public ResponseEntity<AdminBotService.Detail> revokeCredentials(
            @PathVariable UUID botId, @Valid @RequestBody ReasonRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String reason = AdminBotService.requireReason(body == null ? null : body.reason());
        stepUp.require(request, actor, AdminStepUpService.PURPOSE_BOT_GOVERNANCE);
        return noStore(service.revokeCredentials(actor.userId(), botId, reason,
                clientIpResolver.rateLimitClientIp(request)));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
