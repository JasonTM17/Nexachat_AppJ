package com.nexachat.location;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Env-driven config for ephemeral live-location sessions. Disabled by default
 * (privacy surface); updates are throttled by a minimum interval and each user
 * is capped so a leaked/buggy client cannot flood a conversation. Sessions are
 * in-memory only — a restart ends them, which is documented as a limitation.
 */
@ConfigurationProperties(prefix = "nexachat.location-live")
public record LiveLocationProperties(
        boolean enabled,
        long updateMinIntervalMs,
        int maxActivePerUser) {

    public LiveLocationProperties {
        if (updateMinIntervalMs <= 0) updateMinIntervalMs = 3000;
        if (maxActivePerUser <= 0) maxActivePerUser = 3;
    }
}
