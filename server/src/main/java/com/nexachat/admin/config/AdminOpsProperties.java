package com.nexachat.admin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
/**
 * Operator configuration for the Admin Ops/Release dashboard ({@code nexachat.admin.ops.*}).
 *
 * <p>Peer URLs point at the three deployed tiers (primary Azure VM API, Render
 * backup API and the Vercel static site). All outbound probes are bounded by
 * {@code connectTimeoutMs}/{@code readTimeoutMs} and cached for
 * {@code probeCacheSeconds}; a peer that is down is reported in the response,
 * never raised as an endpoint failure. {@code backupDir} and
 * {@code restoreDrillFile} are optional read-only filesystem inputs.
 */
@ConfigurationProperties(prefix = "nexachat.admin.ops")
public record AdminOpsProperties(
        String azureApiUrl,
        String renderApiUrl,
        String siteUrl,
        String backupDir,
        String restoreDrillFile,
        Integer probeCacheSeconds,
        Integer connectTimeoutMs,
        Integer readTimeoutMs,
        Integer certExpiryWarnDays,
        Integer backupStaleHours,
        Integer restoreDrillMaxAgeDays) {

    public static final String DEFAULT_AZURE_API_URL = "https://api.nexachat.io.vn";
    public static final String DEFAULT_RENDER_API_URL = "https://nexachat-api-rl1v.onrender.com";
    public static final String DEFAULT_SITE_URL = "https://nexachat.io.vn";
    public static final int DEFAULT_PROBE_CACHE_SECONDS = 30;
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 3000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 4000;
    public static final int DEFAULT_CERT_EXPIRY_WARN_DAYS = 14;
    public static final int DEFAULT_BACKUP_STALE_HOURS = 24;
    public static final int DEFAULT_RESTORE_DRILL_MAX_AGE_DAYS = 90;

    public AdminOpsProperties {
        azureApiUrl = urlOrDefault(azureApiUrl, DEFAULT_AZURE_API_URL);
        renderApiUrl = urlOrDefault(renderApiUrl, DEFAULT_RENDER_API_URL);
        siteUrl = urlOrDefault(siteUrl, DEFAULT_SITE_URL);
        backupDir = trimToEmpty(backupDir);
        restoreDrillFile = trimToEmpty(restoreDrillFile);
        probeCacheSeconds = clamp(probeCacheSeconds, DEFAULT_PROBE_CACHE_SECONDS, 0, 300);
        connectTimeoutMs = clamp(connectTimeoutMs, DEFAULT_CONNECT_TIMEOUT_MS, 250, 30_000);
        readTimeoutMs = clamp(readTimeoutMs, DEFAULT_READ_TIMEOUT_MS, 250, 30_000);
        certExpiryWarnDays = clamp(certExpiryWarnDays, DEFAULT_CERT_EXPIRY_WARN_DAYS, 1, 365);
        backupStaleHours = clamp(backupStaleHours, DEFAULT_BACKUP_STALE_HOURS, 1, 24 * 90);
        restoreDrillMaxAgeDays = clamp(restoreDrillMaxAgeDays, DEFAULT_RESTORE_DRILL_MAX_AGE_DAYS, 1, 3650);
    }

    /** Convenience for tests that only need the defaults. */
    public static AdminOpsProperties defaults() {
        return new AdminOpsProperties(null, null, null, null, null, null, null, null, null, null, null);
    }

    private static String urlOrDefault(String value, String fallback) {
        String trimmed = trimToEmpty(value);
        if (trimmed.isEmpty()) {
            return fallback;
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static int clamp(Integer value, int fallback, int min, int max) {
        if (value == null || value < 0) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }
}
