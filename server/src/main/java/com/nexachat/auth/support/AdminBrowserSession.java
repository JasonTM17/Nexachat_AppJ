package com.nexachat.auth.support;

import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.social.support.ProtectedSocialCookie;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import com.nexachat.auth.config.JwtProperties;
/** HTTPS browser opt-in on the existing, rate-limited native endpoints. */
public final class AdminBrowserSession {
    private static final String NAME = "__Secure-nexachat_admin_rt";
    private static final String PREFIX = "cookie.";
    private final ProtectedSocialCookie codec;

    public AdminBrowserSession(JwtProperties jwt) {
        this.codec = ProtectedSocialCookie.forAdmin(jwt);
    }

    public String loginProof(HttpServletRequest request) {
        if (!"protected".equals(request.getHeader("X-NexaChat-Admin-Session"))) return null;
        requireSecure(request);
        return codec.newProof();
    }

    // A response entering the browser after tab close can still carry Set-Cookie.
    // Derive a different name for each login without exposing its proof in the name.
    public static String cookieName(String proof) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(proof.getBytes(StandardCharsets.US_ASCII));
            return NAME + "_" + HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public void retirePrevious(HttpServletRequest request, HttpServletResponse response) {
        if (request.getCookies() == null) return;
        for (Cookie cookie : request.getCookies()) {
            if (!cookie.getName().startsWith(NAME + "_")) continue;
            var previous = codec.decode(cookie.getValue());
            if (previous != null && cookieName(previous.proof()).equals(cookie.getName())) {
                setCookie(response, previous.proof(), "");
            }
        }
    }

    public AuthResponse issue(AuthResponse auth, String proof, HttpServletResponse response) {
        if (proof == null) return auth;
        // A session cookie has no persistent Max-Age. The backend enforces the refresh TTL.
        setCookie(response, proof, codec.encode(auth.refreshToken(), proof));
        return new AuthResponse(auth.user(), auth.accessToken(), auth.accessTokenExpiresIn(), null,
                auth.recallWindowSeconds(), auth.groupAdminMayRecallAfterWindow(), auth.newAccount(), proof);
    }

    public record Presented(String token, String proof) {}

    public Presented resolve(String handle, HttpServletRequest request) {
        if (!handle.startsWith(PREFIX)) return new Presented(handle, null);
        requireSecure(request);
        if (handle.length() != PREFIX.length() + 43) throw invalid();
        String expectedName = cookieName(handle.substring(PREFIX.length()));
        Cookie found = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (!expectedName.equals(cookie.getName())) continue;
                if (found != null) throw invalid();
                found = cookie;
            }
        }
        var value = found == null ? null : codec.decode(found.getValue());
        if (value == null || !ProtectedSocialCookie.matches(value.proof(), handle.substring(PREFIX.length()))) {
            throw invalid();
        }
        return new Presented(value.refreshToken(), value.proof());
    }

    public void expire(Presented session, HttpServletResponse response) {
        if (session.proof() != null) setCookie(response, session.proof(), "");
    }

    private static void setCookie(HttpServletResponse response, String proof, String value) {
        var cookie = ResponseCookie.from(cookieName(proof), value).path("/api/v1/auth")
                .secure(true).httpOnly(true).sameSite("Strict");
        if (value.isEmpty()) cookie.maxAge(Duration.ZERO);
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.build().toString());
    }

    private static void requireSecure(HttpServletRequest request) {
        if (!request.isSecure() && !"https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"))) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return ApiException.of(ApiErrorCode.UNAUTHORIZED, "Invalid browser session");
    }
}
