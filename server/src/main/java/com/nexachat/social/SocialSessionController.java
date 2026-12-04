package com.nexachat.social;

import com.nexachat.auth.AuthService;
import com.nexachat.auth.JwtProperties;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.LogoutRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.auth.google.GoogleSignInResult;
import com.nexachat.auth.google.GoogleSignInService;
import com.nexachat.auth.google.dto.GoogleSignInRequest;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

/**
 * Same-origin browser session endpoints for NexaChat Social.
 *
 * <p>Issues and rotates the refresh token in an {@code HttpOnly; SameSite=Strict}
 * cookie scoped strictly to {@code /api/social/v1/session} so browser full-page
 * reloads and navigation back to the site preserve sign-in state without storing
 * any token in JS-accessible web storage or {@code document.cookie}.</p>
 */
@RestController
@RequestMapping("/api/social/v1/session")
public class SocialSessionController {

    public static final String REFRESH_COOKIE_NAME = "nexachat_social_rt";
    public static final String COOKIE_PATH = "/api/social/v1/session";
    public static final String CLIENT_HEADER = "X-NexaChat-Social-Client";
    public static final String CLIENT_HEADER_VALUE = "web";

    private final AuthService authService;
    private final GoogleSignInService googleSignInService;
    private final JwtProperties jwtProperties;

    public SocialSessionController(AuthService authService,
                                   GoogleSignInService googleSignInService,
                                   JwtProperties jwtProperties) {
        this.authService = authService;
        this.googleSignInService = googleSignInService;
        this.jwtProperties = jwtProperties;
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                              @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                              HttpServletRequest httpRequest) {
        AuthResponse response = authService.login(request, userAgent);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(response.refreshToken(), httpRequest).toString())
                .body(response);
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request,
                                                 @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                                 HttpServletRequest httpRequest) {
        AuthResponse response = authService.register(request, userAgent);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(response.refreshToken(), httpRequest).toString())
                .body(response);
    }

    @PostMapping("/register/email")
    public ResponseEntity<AuthResponse> registerWithEmail(
            @Valid @RequestBody EmailRegisterRequest request,
            @RequestHeader(name = "User-Agent", required = false) String userAgent,
            HttpServletRequest httpRequest) {
        AuthResponse response = authService.registerWithEmail(request, userAgent);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(response.refreshToken(), httpRequest).toString())
                .body(response);
    }

    @PostMapping("/google")
    public ResponseEntity<AuthResponse> googleSignIn(
            @Valid @RequestBody GoogleSignInRequest request,
            @RequestHeader(name = "User-Agent", required = false) String userAgent,
            HttpServletRequest httpRequest) {
        GoogleSignInResult result = googleSignInService.signIn(request, userAgent);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        AuthResponse response = result.response();
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(response.refreshToken(), httpRequest).toString())
                .body(response);
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@RequestBody(required = false) RefreshRequest body,
                                @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                                HttpServletRequest httpRequest,
                                HttpServletResponse httpResponse) {
        String refreshToken = (body != null && body.refreshToken() != null && !body.refreshToken().isBlank())
                ? body.refreshToken()
                : readCookieIfClientHeaderPresent(httpRequest);
        if (refreshToken == null || refreshToken.isBlank()) {
            httpResponse.addHeader(HttpHeaders.SET_COOKIE, clearRefreshCookie(httpRequest).toString());
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "refreshToken is required");
        }
        try {
            AuthResponse refreshed = authService.refresh(
                    new RefreshRequest(refreshToken), userAgent, parseIdempotencyKey(idempotencyKey));
            httpResponse.addHeader(HttpHeaders.SET_COOKIE, buildRefreshCookie(refreshed.refreshToken(), httpRequest).toString());
            return refreshed;
        } catch (ApiException exception) {
            if (isInvalidSessionError(exception.getCode())) {
                httpResponse.addHeader(HttpHeaders.SET_COOKIE, clearRefreshCookie(httpRequest).toString());
            }
            throw exception;
        }
    }

    /**
     * Silently restores an active browser session from the scoped {@code HttpOnly}
     * refresh cookie. Returns {@code 204 No Content} when no valid session cookie
     * is present so anonymous visitors never see failed auth network errors.
     */
    @PostMapping("/restore")
    public ResponseEntity<AuthResponse> restore(
            @RequestHeader(name = "User-Agent", required = false) String userAgent,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest) {
        requireSocialClientHeader(httpRequest);
        String cookieToken = readRefreshCookie(httpRequest);
        if (cookieToken == null || cookieToken.isBlank()) {
            return ResponseEntity.noContent().build();
        }
        try {
            AuthResponse restored = authService.refresh(
                    new RefreshRequest(cookieToken), userAgent, parseIdempotencyKey(idempotencyKey));
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(restored.refreshToken(), httpRequest).toString())
                    .body(restored);
        } catch (ApiException exception) {
            if (isInvalidSessionError(exception.getCode())) {
                return ResponseEntity.noContent()
                        .header(HttpHeaders.SET_COOKIE, clearRefreshCookie(httpRequest).toString())
                        .build();
            }
            throw exception;
        }
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal JwtPrincipal principal,
                       @RequestBody(required = false) LogoutRequest body,
                       HttpServletRequest httpRequest,
                       HttpServletResponse httpResponse) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        String cookieToken = readCookieIfClientHeaderPresent(httpRequest);
        String refreshToken = (body != null && body.refreshToken() != null && !body.refreshToken().isBlank())
                ? body.refreshToken()
                : cookieToken;
        if (refreshToken == null || refreshToken.isBlank()
                || !authService.logoutSocialSession(principal.userId(), refreshToken)) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Session could not be confirmed");
        }
        if (refreshToken.equals(cookieToken)) {
            httpResponse.setHeader(HttpHeaders.SET_COOKIE, clearRefreshCookieHeader(httpRequest));
        }
    }

    /** Builds the Set-Cookie header value that clears the Social refresh cookie immediately. */
    public static String clearRefreshCookieHeader(HttpServletRequest request) {
        return clearRefreshCookie(request).toString();
    }

    private ResponseCookie buildRefreshCookie(String refreshToken, HttpServletRequest request) {
        long maxAgeDays = jwtProperties != null && jwtProperties.refreshTtlDays() > 0
                ? jwtProperties.refreshTtlDays()
                : 14L;
        return ResponseCookie.from(REFRESH_COOKIE_NAME, refreshToken)
                .httpOnly(true)
                .secure(isSecureRequest(request))
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(Duration.ofDays(maxAgeDays))
                .build();
    }

    private static ResponseCookie clearRefreshCookie(HttpServletRequest request) {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, "")
                .httpOnly(true)
                .secure(isSecureRequest(request))
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(Duration.ZERO)
                .build();
    }

    private static void requireSocialClientHeader(HttpServletRequest request) {
        if (!CLIENT_HEADER_VALUE.equals(request.getHeader(CLIENT_HEADER))) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Missing required social client header");
        }
    }

    private static String readCookieIfClientHeaderPresent(HttpServletRequest request) {
        if (!CLIENT_HEADER_VALUE.equals(request.getHeader(CLIENT_HEADER))) {
            return null;
        }
        return readRefreshCookie(request);
    }

    private static String readRefreshCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (REFRESH_COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static boolean isSecureRequest(HttpServletRequest request) {
        return request.isSecure() || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"));
    }

    private static boolean isInvalidSessionError(ApiErrorCode code) {
        return code == ApiErrorCode.TOKEN_INVALID
                || code == ApiErrorCode.TOKEN_EXPIRED
                || code == ApiErrorCode.TOKEN_REUSED
                || code == ApiErrorCode.UNAUTHORIZED
                || code == ApiErrorCode.ACCOUNT_SUSPENDED;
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
