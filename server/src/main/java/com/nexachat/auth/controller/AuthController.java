package com.nexachat.auth.controller;

import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailCodeRequest;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.ChangePasswordRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.LogoutRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.recovery.service.EmailSignupService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;
import java.util.UUID;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.support.AdminBrowserSession;
/**
 * Auth endpoints (plan §10.2). register/login/refresh are permitAll;
 * logout/logout-all/password require Bearer (enforced in SecurityConfig).
 * The {@code User-Agent} header is recorded as the session's device_label.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final EmailSignupService emailSignupService;

    private final AdminBrowserSession browser;

    public AuthController(AuthService authService, EmailSignupService emailSignupService, JwtProperties jwt) {
        this.browser = new AdminBrowserSession(jwt);
        this.authService = authService;
        this.emailSignupService = emailSignupService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest request,
                                 @RequestHeader(name = "User-Agent", required = false) String userAgent) {
        return authService.register(request, userAgent);
    }

    /** Mails a one-time code to the address; the account is created by {@code /register/email}. */
    @PostMapping("/register/email-code")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> requestEmailCode(@Valid @RequestBody EmailCodeRequest request) {
        emailSignupService.requestCode(request.email());
        return Map.of();
    }

    @PostMapping("/register/email")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse registerWithEmail(@Valid @RequestBody EmailRegisterRequest request,
                                          @RequestHeader(name = "User-Agent", required = false) String userAgent) {
        return authService.registerWithEmail(request, userAgent);
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request,
                              @RequestHeader(name = "User-Agent", required = false) String userAgent,
                              HttpServletRequest http, HttpServletResponse response) {
        String proof = browser.loginProof(http);
        AuthResponse result = authService.login(request, userAgent);
        if (proof != null) browser.retirePrevious(http, response);
        return browser.issue(result, proof, response);
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@Valid @RequestBody RefreshRequest request,
                                @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                                HttpServletRequest http, HttpServletResponse response) {
        var session = browser.resolve(request.refreshToken(), http);
        AuthResponse result = authService.refresh(new RefreshRequest(session.token()), userAgent,
                parseIdempotencyKey(idempotencyKey));
        return browser.issue(result, session.proof(), response);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal JwtPrincipal principal,
                       @Valid @RequestBody LogoutRequest request,
                       HttpServletRequest http, HttpServletResponse response) {
        var session = browser.resolve(request.refreshToken(), http);
        UUID userId = requireUserId(principal);
        if (session.proof() == null) {
            authService.logout(userId, session.token());
            return;
        }
        if (!authService.logoutProtectedSocialSession(userId, session.token())) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Browser session not confirmed");
        }
        browser.expire(session, response);
    }

    @PostMapping("/logout-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logoutAll(@AuthenticationPrincipal JwtPrincipal principal) {
        authService.logoutAll(requireUserId(principal));
    }

    @PatchMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@AuthenticationPrincipal JwtPrincipal principal,
                               @Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(requireUserId(principal), request);
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }

    private static UUID parseIdempotencyKey(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length() != 36) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Idempotency-Key must be a canonical UUIDv4");
        }
        try {
            UUID key = UUID.fromString(raw);
            if (key.version() != 4 || key.variant() != 2 || !key.toString().equals(raw)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Idempotency-Key must be a canonical UUIDv4");
            }
            return key;
        } catch (IllegalArgumentException exception) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Idempotency-Key must be a canonical UUIDv4");
        }
    }
}
