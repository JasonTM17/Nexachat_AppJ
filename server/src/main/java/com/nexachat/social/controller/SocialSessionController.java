package com.nexachat.social.controller;

import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.LogoutRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.auth.google.model.GoogleSignInResult;
import com.nexachat.auth.google.service.GoogleSignInService;
import com.nexachat.auth.google.dto.GoogleSignInRequest;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.RequestPaths;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import com.nexachat.social.support.ProtectedSocialCookie;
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
    public static final String PROTECTED_COOKIE_NAME = "__Secure-nexachat_social_rt_v2";
    public static final String COOKIE_PATH = "/api/social/v1/session";
    public static final String CLIENT_HEADER = "X-NexaChat-Social-Client";
    public static final String CLIENT_HEADER_VALUE = "web";
    public static final String SESSION_MODE_HEADER = "X-NexaChat-Social-Session";
    public static final String PROTECTED_MODE_VALUE = "protected";
    public static final String LOGOUT_PROOF_HEADER = "X-NexaChat-Social-Logout-Proof";

    private final AuthService authService;
    private final GoogleSignInService googleSignInService;
    private final JwtProperties jwtProperties;
    private final ProtectedSocialCookie protectedCookie;
    private final boolean protectedCookieIssuance;

    public SocialSessionController(AuthService authService,
                                   GoogleSignInService googleSignInService,
                                   JwtProperties jwtProperties,
                                   ProtectedSocialCookie protectedCookie,
                                   @Value("${nexachat.social.protected-cookie-issuance:false}")
                                   boolean protectedCookieIssuance) {
        this.authService = authService;
        this.googleSignInService = googleSignInService;
        this.jwtProperties = jwtProperties;
        this.protectedCookie = protectedCookie;
        this.protectedCookieIssuance = protectedCookieIssuance;
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                              @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                              HttpServletRequest httpRequest) {
        CookieMode mode = freshSessionMode(httpRequest);
        return sessionResponse(HttpStatus.OK, authService.login(request, userAgent), mode, httpRequest);
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request,
                                                 @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                                 HttpServletRequest httpRequest) {
        CookieMode mode = freshSessionMode(httpRequest);
        return sessionResponse(HttpStatus.CREATED, authService.register(request, userAgent), mode, httpRequest);
    }

    @PostMapping("/register/email")
    public ResponseEntity<AuthResponse> registerWithEmail(
            @Valid @RequestBody EmailRegisterRequest request,
            @RequestHeader(name = "User-Agent", required = false) String userAgent,
            HttpServletRequest httpRequest) {
        CookieMode mode = freshSessionMode(httpRequest);
        return sessionResponse(HttpStatus.CREATED, authService.registerWithEmail(request, userAgent), mode, httpRequest);
    }

    @PostMapping("/google")
    public ResponseEntity<AuthResponse> googleSignIn(
            @Valid @RequestBody GoogleSignInRequest request,
            @RequestHeader(name = "User-Agent", required = false) String userAgent,
            HttpServletRequest httpRequest) {
        CookieMode mode = freshSessionMode(httpRequest);
        GoogleSignInResult result = googleSignInService.signIn(request, userAgent);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return sessionResponse(status, result.response(), mode, httpRequest);
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@RequestBody(required = false) RefreshRequest body,
                                @RequestHeader(name = "User-Agent", required = false) String userAgent,
                                @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                                HttpServletRequest httpRequest,
                                HttpServletResponse httpResponse) {
        PresentedSession session = presentedSession(httpRequest, body == null ? null : body.refreshToken());
        Consumer<String> setCookie = value -> httpResponse.addHeader(HttpHeaders.SET_COOKIE, value);
        if (!hasToken(session.token())) {
            clearSessionCookies(session.mode(), httpRequest, setCookie);
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "refreshToken is required");
        }
        requireSessionProof(session, httpRequest);
        try {
            AuthResponse refreshed = authService.refresh(
                    new RefreshRequest(session.token()), userAgent, parseIdempotencyKey(idempotencyKey));
            return writeSession(refreshed, session.mode(), session.proof(), httpRequest, httpResponse::addHeader);
        } catch (ApiException exception) {
            if (isInvalidSessionError(exception.getCode())) {
                clearSessionCookies(session.mode(), httpRequest, setCookie);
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
        PresentedSession session = presentedSession(httpRequest, null);
        if (!hasToken(session.token())) {
            return session.mode() == CookieMode.PROTECTED ? expiredSessionResponse(session.mode(), httpRequest)
                    : ResponseEntity.noContent().build();
        }
        try {
            AuthResponse restored = authService.refresh(
                    new RefreshRequest(session.token()), userAgent, parseIdempotencyKey(idempotencyKey));
            return sessionResponse(HttpStatus.OK, restored, session.mode(), session.proof(), httpRequest);
        } catch (ApiException exception) {
            if (isInvalidSessionError(exception.getCode())) {
                return expiredSessionResponse(session.mode(), httpRequest);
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
        PresentedSession session = presentedSession(httpRequest, body == null ? null : body.refreshToken());
        requireSessionProof(session, httpRequest);
        if (session.mode() == CookieMode.PROTECTED) {
            UUID authenticatedUserId = principal == null ? null : principal.userId();
            if (!isProtectedLogout(httpRequest) || !authService.logoutProtectedSocialSession(authenticatedUserId, session.token())) {
                throw unconfirmedSession();
            }
            clearSessionCookies(CookieMode.PROTECTED, httpRequest,
                    value -> httpResponse.addHeader(HttpHeaders.SET_COOKIE, value));
            return;
        }
        if (principal == null || !hasToken(session.token()) || !authService.logoutSocialSession(principal.userId(), session.token())) {
            throw unconfirmedSession();
        }
        if (session.token().equals(readLegacyBrowserCookie(httpRequest))) {
            clearSessionCookies(session.mode(), httpRequest,
                    value -> httpResponse.addHeader(HttpHeaders.SET_COOKIE, value));
        }
    }

    private static void requireSessionProof(PresentedSession session, HttpServletRequest request) {
        var values = request.getHeaders(LOGOUT_PROOF_HEADER);
        String proof = values.hasMoreElements() ? values.nextElement() : null;
        boolean matches = session.mode() == CookieMode.PROTECTED
                ? ProtectedSocialCookie.matches(session.proof(), proof)
                : proof == null;
        if (!matches || values.hasMoreElements()) {
            throw unconfirmedSession();
        }
    }

    private static ApiException unconfirmedSession() {
        return ApiException.of(ApiErrorCode.UNAUTHORIZED, "Session could not be confirmed");
    }

    public static boolean isProtectedLogout(HttpServletRequest request) {
        return "POST".equals(request.getMethod())
                && (COOKIE_PATH + "/logout").equals(RequestPaths.normalizedPath(request))
                && ProtectedSocialCookie.isProof(request.getHeader(LOGOUT_PROOF_HEADER))
                && CLIENT_HEADER_VALUE.equals(request.getHeader(CLIENT_HEADER))
                && isSecureRequest(request) && hasProtectedRefreshCookie(request);
    }

    /** Legacy cookie expiry used by the expired-bearer compatibility response. */
    public static String clearRefreshCookieHeader(HttpServletRequest request) {
        return cookieHeader(CookieMode.LEGACY, "", Duration.ZERO, request);
    }

    public static boolean hasProtectedRefreshCookie(HttpServletRequest request) {
        return findCookie(request, PROTECTED_COOKIE_NAME) != null;
    }

    private CookieMode freshSessionMode(HttpServletRequest request) {
        if (!protectedCookieIssuance || !PROTECTED_MODE_VALUE.equals(request.getHeader(SESSION_MODE_HEADER))) {
            return CookieMode.LEGACY;
        }
        requireProtectedBrowser(request);
        return CookieMode.PROTECTED;
    }

    private PresentedSession presentedSession(HttpServletRequest request, String bodyToken) {
        Cookie browserCookie = readProtectedBrowserCookie(request);
        if (browserCookie != null) {
            if (hasToken(bodyToken)) {
                throw ApiException.of(ApiErrorCode.FORBIDDEN, "A protected session uses its browser cookie");
            }
            ProtectedSocialCookie.Value verified = protectedCookie.decode(browserCookie.getValue());
            return verified == null ? new PresentedSession(CookieMode.PROTECTED, null, null)
                    : new PresentedSession(CookieMode.PROTECTED, verified.refreshToken(), verified.proof());
        }
        return new PresentedSession(CookieMode.LEGACY, hasToken(bodyToken) ? bodyToken : readLegacyBrowserCookie(request), null);
    }

    private ResponseEntity<AuthResponse> sessionResponse(HttpStatus status, AuthResponse response,
                                                         CookieMode mode, HttpServletRequest request) {
        return sessionResponse(status, response, mode, mode == CookieMode.PROTECTED ? protectedCookie.newProof() : null, request);
    }

    private ResponseEntity<AuthResponse> sessionResponse(HttpStatus status, AuthResponse response,
                                                         CookieMode mode, String proof, HttpServletRequest request) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        return builder.body(writeSession(response, mode, proof, request, (name, value) -> builder.header(name, value)));
    }

    private static ResponseEntity<AuthResponse> expiredSessionResponse(CookieMode mode, HttpServletRequest request) {
        ResponseEntity.HeadersBuilder<?> builder = ResponseEntity.noContent();
        clearSessionCookies(mode, request, value -> builder.header(HttpHeaders.SET_COOKIE, value));
        return builder.build();
    }

    private AuthResponse writeSession(AuthResponse response, CookieMode mode, String proof, HttpServletRequest request,
                                      BiConsumer<String, String> header) {
        long maxAgeDays = jwtProperties != null && jwtProperties.refreshTtlDays() > 0
                ? jwtProperties.refreshTtlDays()
                : 14L;
        String value = mode == CookieMode.PROTECTED ? protectedCookie.encode(response.refreshToken(), proof) : response.refreshToken();
        header.accept(HttpHeaders.SET_COOKIE, cookieHeader(mode, value, Duration.ofDays(maxAgeDays), request));
        if (mode == CookieMode.PROTECTED) {
            header.accept(LOGOUT_PROOF_HEADER, proof);
            header.accept(HttpHeaders.SET_COOKIE, clearRefreshCookieHeader(request));
            return new AuthResponse(response.user(), response.accessToken(), response.accessTokenExpiresIn(), null,
                    response.recallWindowSeconds(), response.groupAdminMayRecallAfterWindow(), response.newAccount());
        }
        if (hasProtectedRefreshCookie(request)) {
            header.accept(HttpHeaders.SET_COOKIE, cookieHeader(CookieMode.PROTECTED, "", Duration.ZERO, request));
        }
        return response;
    }

    private static void clearSessionCookies(CookieMode mode, HttpServletRequest request, Consumer<String> setCookie) {
        if (mode == CookieMode.PROTECTED) {
            setCookie.accept(cookieHeader(mode, "", Duration.ZERO, request));
        }
        setCookie.accept(clearRefreshCookieHeader(request));
    }

    private static String cookieHeader(CookieMode mode, String token, Duration maxAge, HttpServletRequest request) {
        return ResponseCookie.from(mode.cookieName, token)
                .httpOnly(true)
                .secure(mode == CookieMode.PROTECTED || isSecureRequest(request))
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build().toString();
    }

    private enum CookieMode {
        LEGACY(REFRESH_COOKIE_NAME), PROTECTED(PROTECTED_COOKIE_NAME);

        private final String cookieName;

        CookieMode(String cookieName) {
            this.cookieName = cookieName;
        }
    }

    private record PresentedSession(CookieMode mode, String token, String proof) {}

    private static void requireSocialClientHeader(HttpServletRequest request) {
        if (!CLIENT_HEADER_VALUE.equals(request.getHeader(CLIENT_HEADER))) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Missing required social client header");
        }
    }

    private static void requireProtectedBrowser(HttpServletRequest request) {
        requireSocialClientHeader(request);
        if (!isSecureRequest(request)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "A secure connection is required for a protected session");
        }
    }

    private static Cookie readProtectedBrowserCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        Cookie protectedCookie = null;
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (PROTECTED_COOKIE_NAME.equals(cookie.getName())) {
                    if (protectedCookie != null) {
                        throw ApiException.of(ApiErrorCode.FORBIDDEN, "Multiple protected session cookies");
                    }
                    protectedCookie = cookie;
                }
            }
        }
        if (protectedCookie != null) {
            requireProtectedBrowser(request);
        }
        return protectedCookie;
    }

    private static String readLegacyBrowserCookie(HttpServletRequest request) {
        if (!CLIENT_HEADER_VALUE.equals(request.getHeader(CLIENT_HEADER))) {
            return null;
        }
        Cookie cookie = findCookie(request, REFRESH_COOKIE_NAME);
        return cookie == null ? null : cookie.getValue();
    }

    /** Presented legacy refresh-cookie value, or null when absent/not a web request. */
    public static String legacyRefreshCookieValue(HttpServletRequest request) {
        return readLegacyBrowserCookie(request);
    }

    private static Cookie findCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie;
            }
        }
        return null;
    }

    private static boolean hasToken(String token) {
        return token != null && !token.isBlank();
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
