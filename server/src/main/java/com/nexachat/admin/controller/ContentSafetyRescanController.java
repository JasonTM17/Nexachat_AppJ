package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.admin.service.ContentSafetyRescanService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Staff-triggered content-safety rescan ({@code /api/v1/admin/content-safety/rescan}).
 * ADMIN and MODERATOR may request a rescan; the service re-checks the live
 * role under lock, applies a durable per-actor quota and audits every accepted
 * request.
 */
@RestController
@RequestMapping("/api/v1/admin/content-safety")
public class ContentSafetyRescanController {

    private final ContentSafetyRescanService service;
    private final ClientIpResolver clientIpResolver;

    public ContentSafetyRescanController(ContentSafetyRescanService service,
                                         ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    public record RescanRequest(@NotBlank String targetType, @NotNull UUID targetId,
                                @NotBlank @Size(max = 500) String reason) {
    }

    @PostMapping("/rescan")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ContentSafetyRescanService.RescanResponse rescan(@Valid @RequestBody RescanRequest body,
                                                            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        return service.rescan(body.targetType(), body.targetId(), body.reason(),
                actor.userId(), AdminGuard.role(), clientIpResolver.rateLimitClientIp(request));
    }
}
