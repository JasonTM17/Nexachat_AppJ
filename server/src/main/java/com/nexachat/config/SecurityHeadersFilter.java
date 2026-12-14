package com.nexachat.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Pins the response security headers that are not already covered by the
 * endpoint contracts.
 *
 * <ul>
 *   <li>{@code X-Content-Type-Options: nosniff} — a stored upload can never be
 *       re-interpreted as HTML/JS by a browser.</li>
 *   <li>{@code X-Frame-Options: DENY} — no endpoint is meant to be framed.</li>
 *   <li>{@code Referrer-Policy: no-referrer} — the API never needs to leak its
 *       URLs to third parties.</li>
 *   <li>{@code Cache-Control: no-store} on {@code /api/v1/auth/**} — token
 *       responses (and their failures) must not be written to any cache.</li>
 *   <li>{@code Content-Security-Policy: default-src 'none'; sandbox} on every
 *       untrusted media-content route (raw files, feed/social images and videos,
 *       notes images, attachment content) — stored user bytes are never allowed
 *       to run as active content.</li>
 * </ul>
 *
 * <p>Registered after Spring Security's {@code HeaderWriterFilter} so the
 * auth-only cache policy can replace the global cache header. The bean is also
 * auto-registered as a plain servlet filter; {@link OncePerRequestFilter}'s
 * already-filtered guard makes that second registration a no-op, and the
 * in-chain execution is the one that runs before the response is committed.
 */
@Component
public class SecurityHeadersFilter extends OncePerRequestFilter {

    private static final String AUTH_PREFIX = "/api/v1/auth/";
    private static final String SOCIAL_SESSION_PREFIX = "/api/social/v1/session/";

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull jakarta.servlet.FilterChain filterChain)
            throws jakarta.servlet.ServletException, java.io.IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        String uri = RequestPaths.normalizedPath(request);
        if (uri != null) {
            // Normalize duplicate slashes so /api//v1//files/... cannot dodge the
            // prefix checks below.
            uri = uri.replaceAll("/+", "/");
        }
        if (uri != null && (uri.startsWith(AUTH_PREFIX) || uri.startsWith(SOCIAL_SESSION_PREFIX))) {
            response.setHeader("Cache-Control", "no-store");
        }
        if (uri != null && isUntrustedMediaContentUri(uri)) {
            response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isUntrustedMediaContentUri(String uri) {
        return uri.startsWith("/api/v1/files/")
                || uri.startsWith("/api/v1/feed/images/")
                || uri.startsWith("/api/v1/feed/videos/")
                || uri.startsWith("/api/social/v1/images/")
                || uri.startsWith("/api/social/v1/videos/")
                || (uri.startsWith("/api/v1/notes/") && uri.endsWith("/image"))
                || (uri.startsWith("/api/social/v1/notes/") && uri.endsWith("/image"))
                || (uri.startsWith("/api/v1/attachments/") && uri.endsWith("/content"));
    }
}
