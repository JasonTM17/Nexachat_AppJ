package com.nexachat.notification.webpush;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SSRF-hardened validator for browser Web Push endpoints. Only accepts HTTPS
 * URLs targeting known browser push service domains (or explicitly configured
 * test/operator hosts), never IP literals, localhost, or URLs with userinfo.
 */
public final class WebPushEndpointValidator {

    private static final int MAX_ENDPOINT_LENGTH = 2048;
    private static final Set<String> EXACT_ALLOWED_HOSTS = Set.of(
            "fcm.googleapis.com",
            "updates.push.services.mozilla.com",
            "web.push.apple.com",
            "android.googleapis.com"
    );
    private static final List<String> ALLOWED_SUFFIXES = List.of(
            ".push.services.mozilla.com",
            ".notify.windows.com",
            ".push.apple.com"
    );
    private static final Pattern IPV4_PATTERN = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    private WebPushEndpointValidator() {
    }

    public static URI validateAndParse(String rawEndpoint, List<String> extraAllowedHosts) {
        if (rawEndpoint == null || rawEndpoint.isBlank()) {
            throw new IllegalArgumentException("Push endpoint is required");
        }
        String trimmed = rawEndpoint.trim();
        if (trimmed.length() > MAX_ENDPOINT_LENGTH) {
            throw new IllegalArgumentException("Push endpoint is too long");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Push endpoint is not a valid URI");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            if (!isExtraAllowedHttpTestHost(uri, extraAllowedHosts)) {
                throw new IllegalArgumentException("Push endpoint must use HTTPS");
            }
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            throw new IllegalArgumentException("Push endpoint must not include userinfo");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Push endpoint host is missing");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (extraAllowedHosts != null && extraAllowedHosts.stream()
                .anyMatch(allowed -> allowed != null && lowerHost.equals(allowed.trim().toLowerCase(Locale.ROOT)))) {
            return uri;
        }
        if (isDisallowedHost(lowerHost)) {
            throw new IllegalArgumentException("Push endpoint host is not allowed");
        }
        if (!isAllowedPushHost(lowerHost)) {
            throw new IllegalArgumentException("Push endpoint host is not a supported browser push service");
        }
        return uri;
    }

    public static String extractOrigin(URI uri) {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        boolean defaultPort = port == -1
                || ("https".equals(scheme) && port == 443)
                || ("http".equals(scheme) && port == 80);
        return defaultPort ? scheme + "://" + host : scheme + "://" + host + ":" + port;
    }

    private static boolean isExtraAllowedHttpTestHost(URI uri, List<String> extraAllowedHosts) {
        if (extraAllowedHosts == null || extraAllowedHosts.isEmpty() || uri.getHost() == null) {
            return false;
        }
        if (!"http".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        String lowerHost = uri.getHost().toLowerCase(Locale.ROOT);
        return extraAllowedHosts.stream()
                .anyMatch(allowed -> allowed != null && lowerHost.equals(allowed.trim().toLowerCase(Locale.ROOT)));
    }

    private static boolean isDisallowedHost(String lowerHost) {
        return lowerHost.equals("localhost")
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")
                || lowerHost.startsWith("[")
                || lowerHost.contains(":")
                || IPV4_PATTERN.matcher(lowerHost).matches();
    }

    private static boolean isAllowedPushHost(String lowerHost) {
        if (EXACT_ALLOWED_HOSTS.contains(lowerHost)) {
            return true;
        }
        for (String suffix : ALLOWED_SUFFIXES) {
            if (lowerHost.endsWith(suffix) && lowerHost.length() > suffix.length()) {
                return true;
            }
        }
        return false;
    }
}
