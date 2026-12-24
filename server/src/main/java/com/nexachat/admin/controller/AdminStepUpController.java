package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Step-up re-authentication for dangerous admin console actions.
 * {@code POST /api/v1/admin/step-up} verifies the caller's current password
 * and — when TOTP is confirmed — a current TOTP or recovery code, returning a
 * single-use token for the {@code X-Admin-Step-Up} header (five minute TTL,
 * bound to actor + purpose + access token).
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminStepUpController {

    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;

    public AdminStepUpController(AdminStepUpService stepUpService, ClientIpResolver clientIpResolver) {
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
    }

    public record StepUpRequest(@NotBlank @Size(max = 40) String purpose,
                                @NotBlank @Size(max = 200) String password,
                                @Size(max = 16) String totpCode,
                                @Size(max = 32) String recoveryCode) {
    }

    @PostMapping("/step-up")
    public ResponseEntity<AdminStepUpService.StepUpResponse> stepUp(
            @Valid @RequestBody StepUpRequest body, HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        AdminStepUpService.StepUpResponse response = stepUpService.issue(
                actor, body.purpose(), body.password(), body.totpCode(), body.recoveryCode(),
                clientIpResolver.rateLimitClientIp(request), request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }
}
