package com.nexachat.location.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
/**
 * Env-driven config for ephemeral live-location sessions. Disabled by default
 * (privacy surface); start calls are rate-limited, position updates throttled by
 * a minimum interval, and each user capped so a leaked/buggy client cannot flood
 * a conversation. Sessions are in-memory only; a restart ends them.
 */
@ConfigurationProperties(prefix = "nexachat.location-live")
public record LiveLocationProperties(
        boolean enabled,
        long updateMinIntervalMs,
        int maxActivePerUser,
        long startRatePerMinute) {

    public LiveLocationProperties {
        if (updateMinIntervalMs <= 0) updateMinIntervalMs = 3000;
        if (maxActivePerUser <= 0) maxActivePerUser = 3;
        if (startRatePerMinute <= 0) startRatePerMinute = 10;
    }
}
