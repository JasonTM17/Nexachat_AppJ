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
import com.nexachat.admin.service.AdminUserDeviceService;
import com.nexachat.admin.support.AdminGuard;
/**
 * ADMIN-only purpose-bound push-device inspection and single-device revocation
 * ({@code /api/v1/admin/users/{userId}/devices}). POST is used for reads so the
 * investigation purpose stays out of URLs and browser history. Registration
 * tokens are never returned; only row id, platform and timestamps are exposed.
 */
@RestController
@RequestMapping("/api/v1/admin/users/{userId}/devices")
public class AdminUserDeviceController {

    private final AdminUserDeviceService service;
    private final ClientIpResolver clientIpResolver;

    public AdminUserDeviceController(AdminUserDeviceService service,
                                     ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    public record ListRequest(@NotBlank @Pattern(regexp = AdminUserDeviceService.PURPOSE) String purpose) {
    }

    public record RevokeRequest(
            @NotBlank @Pattern(regexp = AdminUserDeviceService.PURPOSE) String purpose,
            @NotBlank @Size(max = 500) String reason) {
    }

    @PostMapping
    public ResponseEntity<List<AdminUserDeviceService.DeviceItem>> list(
            @PathVariable UUID userId,
            @Valid @RequestBody ListRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        List<AdminUserDeviceService.DeviceItem> items = service.list(
                actor.userId(), userId, body.purpose(),
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(items);
    }

    @PostMapping("/{deviceId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID userId, @PathVariable UUID deviceId,
                       @Valid @RequestBody RevokeRequest body,
                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        service.revoke(actor.userId(), userId, deviceId, body.purpose(), body.reason(),
                clientIpResolver.rateLimitClientIp(request));
    }
}
