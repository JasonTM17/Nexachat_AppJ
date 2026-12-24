package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import com.nexachat.admin.service.AdminMfaService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Self-service TOTP enrollment for staff accounts ({@code /api/v1/admin/mfa}).
 * Secrets and recovery codes are returned once with {@code no-store}; nothing
 * secret is logged or written to the audit log.
 *
 * <p>Staff passkey (WebAuthn) enrollment and passkey step-up live in
 * {@link AdminPasskeyController} under the same {@code /api/v1/admin/mfa}
 * and {@code /api/v1/admin/step-up} staff self-service surface; TOTP and
 * recovery-code behavior is unchanged.
 */
@RestController
@RequestMapping("/api/v1/admin/mfa")
public class AdminMfaController {

    private final AdminMfaService mfaService;
    private final ClientIpResolver clientIpResolver;

    public AdminMfaController(AdminMfaService mfaService, ClientIpResolver clientIpResolver) {
        this.mfaService = mfaService;
        this.clientIpResolver = clientIpResolver;
    }

    public record ConfirmRequest(@NotBlank @Size(max = 16) String code) {
    }

    public record DisableRequest(@NotBlank @Size(max = 200) String password,
                                 @Size(max = 16) String totpCode,
                                 @Size(max = 32) String recoveryCode) {
    }

    public record ConfirmResponse(List<String> recoveryCodes) {
    }

    @GetMapping("/status")
    public ResponseEntity<AdminMfaService.MfaStatus> status() {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(mfaService.status(actor.userId()));
    }

    /** POST alias for clients that avoid caching GET credential-status reads. */
    @PostMapping("/status")
    public ResponseEntity<AdminMfaService.MfaStatus> statusPost() {
        return status();
    }

    @PostMapping("/totp/setup")
    public ResponseEntity<AdminMfaService.TotpSetup> setup(HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(mfaService.setupTotp(actor.userId(), clientIpResolver.rateLimitClientIp(request)));
    }

    @PostMapping("/totp/confirm")
    public ResponseEntity<ConfirmResponse> confirm(@Valid @RequestBody ConfirmRequest body,
                                                   HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        List<String> codes = mfaService.confirmTotp(actor.userId(), body.code(),
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ConfirmResponse(codes));
    }

    @PostMapping("/totp/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@Valid @RequestBody DisableRequest body, HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        mfaService.disableTotp(actor.userId(), body.password(), body.totpCode(), body.recoveryCode(),
                clientIpResolver.rateLimitClientIp(request));
    }
}
