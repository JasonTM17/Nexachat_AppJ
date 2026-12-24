package com.nexachat.call.event;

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
            String mediaType) {
    }
}
