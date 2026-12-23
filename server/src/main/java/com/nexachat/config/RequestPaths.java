package com.nexachat.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

/**
 * Canonical application-relative request path for security decisions.
 *
 * <p>Spring MVC routes on the decoded path, while servlet
 * {@link HttpServletRequest#getRequestURI()} keeps percent-encoded octets and
 * any context path. Comparing raw URIs against route strings therefore lets an
 * encoded path such as {@code /api/v1/auth/%6cogin} reach the login handler
 * without matching a {@code /api/v1/auth/login} rule. Use this helper for every
 * path-based security check so matching follows the same decoding and
 * normalization as routing.
 */
public final class RequestPaths {

    private RequestPaths() {
    }

    /** Decoded path within the application context, without query or fragment. */
    public static String normalizedPath(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path == null ? "" : path;
    }
}
