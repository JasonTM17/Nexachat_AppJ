package com.nexachat.feature.chat.live.dto;

import androidx.annotation.Nullable;
/**
 * Reflective Moshi bean for one live-location session frame. {@code expiresAt}
 * stays a raw ISO-8601 string because the server owns the absolute deadline and
 * the client only compares it against its own clock.
 */
public final class LiveLocationDto {
    @Nullable private final String sessionId;
    @Nullable private final String userId;
    @Nullable private final Double lat;
    @Nullable private final Double lon;
    @Nullable private final String expiresAt;
    @Nullable private final String status;

    public LiveLocationDto() {
        this(null, null, null, null, null, null);
    }

    public LiveLocationDto(
            @Nullable String sessionId,
            @Nullable String userId,
            @Nullable Double lat,
            @Nullable Double lon,
            @Nullable String expiresAt,
            @Nullable String status) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.lat = lat;
        this.lon = lon;
        this.expiresAt = expiresAt;
        this.status = status;
    }

    @Nullable public String getSessionId() {
        return sessionId;
    }

    @Nullable public String getUserId() {
        return userId;
    }

    @Nullable public Double getLat() {
        return lat;
    }

    @Nullable public Double getLon() {
        return lon;
    }

    @Nullable public String getExpiresAt() {
        return expiresAt;
    }

    @Nullable public String getStatus() {
        return status;
    }
}
