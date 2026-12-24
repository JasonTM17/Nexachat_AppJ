package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.service.AdminUserSessionService;
import com.nexachat.admin.support.AdminGuard;
/**
 * ADMIN-only purpose-bound session inspection and single-session revocation
 * ({@code /api/v1/admin/users/{userId}/sessions}). POST is used for reads so
 * the investigation purpose stays out of URLs and browser history.
 */
@RestController
@RequestMapping("/api/v1/admin/users/{userId}/sessions")
public class AdminUserSessionController {

    private final AdminUserSessionService service;
    private final ClientIpResolver clientIpResolver;

    public AdminUserSessionController(AdminUserSessionService service,
                                      ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    public record ListRequest(@NotBlank @Pattern(regexp = AdminUserSessionService.PURPOSE) String purpose) {
    }

    public record RevokeRequest(
            @NotBlank @Pattern(regexp = AdminUserSessionService.PURPOSE) String purpose,
            @NotBlank @Size(max = 500) String reason) {
    }

    @PostMapping
    public ResponseEntity<List<AdminUserSessionService.SessionItem>> list(
            @PathVariable UUID userId,
            @Valid @RequestBody ListRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        List<AdminUserSessionService.SessionItem> items = service.list(
                actor.userId(), userId, body.purpose(), clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(items);
    }

    @PostMapping("/{sessionId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID userId, @PathVariable UUID sessionId,
                       @Valid @RequestBody RevokeRequest body,
                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        service.revoke(actor.userId(), userId, sessionId, body.purpose(), body.reason(),
                clientIpResolver.rateLimitClientIp(request));
    }
}
