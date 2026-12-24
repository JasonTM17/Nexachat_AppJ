package com.nexachat.maps.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
/**
 * Env-driven config for the read-only OSM/Nominatim proxy. Disabled by default;
 * when {@code enabled} is true a non-blank {@code userAgent} is mandatory
 * (validated by {@link MapsConfiguration}) so tile/geocode requests identify
 * the app per the upstream usage policies. No database columns back this — it
 * mirrors the {@code nexachat.google.signin} property style.
 */
@ConfigurationProperties(prefix = "nexachat.maps")
public record MapProxyProperties(
        boolean enabled,
        String tileBaseUrl,
        String nominatimBaseUrl,
        String userAgent,
        long cacheTtlSeconds,
        int maxTileBytes,
        long maxCacheBytes,
        long tileRatePerMinute,
        long geoRatePerMinute) {

    public MapProxyProperties {
        tileBaseUrl = trimTrailingSlash(tileBaseUrl, "https://tile.openstreetmap.org");
        nominatimBaseUrl = trimTrailingSlash(nominatimBaseUrl, "https://nominatim.openstreetmap.org");
        userAgent = userAgent == null ? "" : userAgent.trim();
        if (cacheTtlSeconds <= 0) cacheTtlSeconds = 3600;
        if (maxTileBytes <= 0) maxTileBytes = 320 * 1024;
        if (maxCacheBytes <= 0) maxCacheBytes = 64L * 1024 * 1024;
        if (tileRatePerMinute <= 0) tileRatePerMinute = 600;
        if (geoRatePerMinute <= 0) geoRatePerMinute = 20;
    }

    private static String trimTrailingSlash(String value, String fallback) {
        String s = (value == null || value.isBlank()) ? fallback : value.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
