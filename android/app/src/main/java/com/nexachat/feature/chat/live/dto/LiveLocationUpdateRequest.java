package com.nexachat.feature.chat.live.dto;

/** Reflective Moshi bean for a live-position update. */
public final class LiveLocationUpdateRequest {
    private final String sessionId;
    private final Double lat;
    private final Double lon;

    public LiveLocationUpdateRequest() {
        this("", 0.0, 0.0);
    }

    public LiveLocationUpdateRequest(String sessionId, double lat, double lon) {
        this.sessionId = sessionId;
        this.lat = lat;
        this.lon = lon;
    }

    public String getSessionId() {
        return sessionId;
    }

    public Double getLat() {
        return lat;
    }

    public Double getLon() {
        return lon;
    }
}
