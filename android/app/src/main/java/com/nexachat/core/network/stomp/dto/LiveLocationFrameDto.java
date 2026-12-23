package com.nexachat.core.network.stomp.dto;

import androidx.annotation.Nullable;

/**
 * Reflective Moshi bean for a {@code LOCATION_LIVE_UPDATED} frame payload. The
 * server owns the absolute {@code expiresAt}, so it stays a raw string and the
 * client compares it against its own clock instead of trusting a duration.
 */
public final class LiveLocationFrameDto {
    @Nullable private final String sessionId;
    @Nullable private final String userId;
    @Nullable private final Double lat;
    @Nullable private final Double lon;
    @Nullable private final String expiresAt;
    @Nullable private final String status;

    public LiveLocationFrameDto() {
        this(null, null, null, null, null, null);
    }

    public LiveLocationFrameDto(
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
