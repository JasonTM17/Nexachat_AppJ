package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.admin.service.AdminPasskeyService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Self-service staff passkey (WebAuthn) management and passkey step-up
 * endpoints, all {@code Cache-Control: no-store} and restricted to live staff
 * roles (ADMIN, MODERATOR, AUDITOR, SUPPORT).
 *
 * <p>Binary WebAuthn fields in requests and responses use canonical base64url
 * without padding. Registration options carry no secret; verification
 * responses and listings expose only safe credential metadata (never COSE
 * public keys or signatures).
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminPasskeyController {

    private final AdminPasskeyService passkeyService;
    private final ClientIpResolver clientIpResolver;

    public AdminPasskeyController(AdminPasskeyService passkeyService, ClientIpResolver clientIpResolver) {
        this.passkeyService = passkeyService;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/mfa/passkeys/registration/options")
    public ResponseEntity<AdminPasskeyService.RegistrationOptions> registrationOptions(
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(passkeyService.registrationOptions(actor,
                        clientIpResolver.rateLimitClientIp(request), request));
    }

    @PostMapping("/mfa/passkeys/registration/verify")
    public ResponseEntity<AdminPasskeyService.PasskeySummary> verifyRegistration(
            @Valid @RequestBody AdminPasskeyService.RegistrationVerifyRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(passkeyService.verifyRegistration(actor, body,
                        clientIpResolver.rateLimitClientIp(request), request));
    }

    @GetMapping("/mfa/passkeys")
    public ResponseEntity<AdminPasskeyService.PasskeyList> list(HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(passkeyService.listPasskeys(actor,
                        clientIpResolver.rateLimitClientIp(request)));
    }

    @DeleteMapping("/mfa/passkeys/{id}")
    public ResponseEntity<Void> revoke(@PathVariable UUID id,
                                       @Valid @RequestBody AdminPasskeyService.RevokeRequest body,
                                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        passkeyService.revoke(actor, id, body.password(),
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/step-up/passkey/options")
    public ResponseEntity<AdminPasskeyService.StepUpOptions> stepUpOptions(
            @Valid @RequestBody AdminPasskeyService.StepUpOptionsRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(passkeyService.stepUpOptions(actor, body.purpose(),
                        clientIpResolver.rateLimitClientIp(request), request));
    }

    @PostMapping("/step-up/passkey/verify")
    public ResponseEntity<AdminStepUpService.StepUpResponse> verifyStepUp(
            @Valid @RequestBody AdminPasskeyService.StepUpVerifyRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(passkeyService.verifyStepUp(actor, body.purpose(), body.credential(),
                        clientIpResolver.rateLimitClientIp(request), request));
    }
}
