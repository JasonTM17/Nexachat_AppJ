package com.nexachat.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the HMAC-SHA256 authenticated GitHub Release webhook that
 * updates live Android app-update metadata without restarting backend replicas.
 * Disabled (fail-closed, HTTP 503) when {@code secret} is blank.
 */
@ConfigurationProperties(prefix = "nexachat.social.app-update.webhook")
public record AppUpdateWebhookProperties(
        String secret,
        String allowedApkUrlPrefix,
        long maxClockSkewSeconds) {

    public static final String DEFAULT_ALLOWED_APK_URL_PREFIX =
            "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/";
    public static final long DEFAULT_MAX_CLOCK_SKEW_SECONDS = 300L;

    public AppUpdateWebhookProperties {
        secret = secret == null ? "" : secret.trim();
        allowedApkUrlPrefix = (allowedApkUrlPrefix == null || allowedApkUrlPrefix.isBlank())
                ? DEFAULT_ALLOWED_APK_URL_PREFIX
                : allowedApkUrlPrefix.trim();
        maxClockSkewSeconds = maxClockSkewSeconds <= 0 ? DEFAULT_MAX_CLOCK_SKEW_SECONDS : maxClockSkewSeconds;
    }

    public boolean isConfigured() {
        return !secret.isEmpty();
    }
}
