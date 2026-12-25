package com.nexachat.call.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;
import com.nexachat.call.model.CallSignal;
public record CallEvent(
        String eventType,
        UUID callId,
        UUID conversationId,
        UUID fromUserId,
        Instant serverTs,
        Payload payload,
        Boolean e2eeEnabled,
        String callerDisplayName,
        String callerAvatarUrl) {

    public record Payload(
            String type,
            UUID callId,
            CallSignal.Sdp sdp,
            CallSignal.Candidate candidate,
            String reason,
            Long durationSeconds,
            String mediaType,
            @JsonInclude(JsonInclude.Include.NON_NULL) CallSignal.E2ee e2ee) {

        public Payload(String type, UUID callId, CallSignal.Sdp sdp, CallSignal.Candidate candidate,
                       String reason, Long durationSeconds, String mediaType) {
            this(type, callId, sdp, candidate, reason, durationSeconds, mediaType, null);
        }
    }
}
