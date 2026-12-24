package com.nexachat.feature.chat.live.dto;

import com.nexachat.feature.chat.live.model.LiveLocationRules;
/** Reflective Moshi bean for starting a live-location session. */
public final class LiveLocationStartRequest {
    private final Long durationSeconds;
    private final Double lat;
    private final Double lon;

    public LiveLocationStartRequest() {
        this(LiveLocationRules.DEFAULT_DURATION_SECONDS, 0.0, 0.0);
    }

    public LiveLocationStartRequest(long durationSeconds, double lat, double lon) {
        this.durationSeconds = durationSeconds;
        this.lat = lat;
        this.lon = lon;
    }

    public Long getDurationSeconds() {
        return durationSeconds;
    }

    public Double getLat() {
        return lat;
    }

    public Double getLon() {
        return lon;
    }
}
