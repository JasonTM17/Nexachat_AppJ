package com.nexachat.feature.chat.live.dto;

/** Reflective Moshi bean for ending a live-location session. */
public final class LiveLocationStopRequest {
    private final String sessionId;

    public LiveLocationStopRequest() {
        this("");
    }

    public LiveLocationStopRequest(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getSessionId() {
        return sessionId;
    }
}
