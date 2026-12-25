package com.nexachat.call.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
public record CallSignal(@NotNull Type type, @NotNull UUID callId,
                         @Valid Sdp sdp, @Valid Candidate candidate, CallMediaType mediaType,
                         @Valid @JsonInclude(JsonInclude.Include.NON_NULL) E2ee e2ee) {

    // Frames from clients that predate the mediaType field still deserialize
    // through this shape; a null mediaType means AUDIO on INVITE.
    public CallSignal(Type type, UUID callId, Sdp sdp, Candidate candidate) {
        this(type, callId, sdp, candidate, null, null);
    }

    // Frames from clients that predate the call E2EE field still deserialize
    // through this shape; a null e2ee means no E2EE offer/selection.
    public CallSignal(Type type, UUID callId, Sdp sdp, Candidate candidate, CallMediaType mediaType) {
        this(type, callId, sdp, candidate, mediaType, null);
    }

    public enum Type {
        INVITE,
        ACCEPT,
        REJECT,
        CANCEL,
        END,
        SDP,
        ICE
    }

    public record Sdp(String type, String description) {
    }

    public record Candidate(String sdpMid, Integer sdpMLineIndex, String candidate) {
    }

    /**
     * Optional call media E2EE signaling. INVITE carries
     * {@code {v, modes, pub, required}}; ACCEPT carries {@code {v, mode, pub}}.
     * Null fields are omitted on the wire.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record E2ee(Integer v, List<String> modes, String mode, String pub, Boolean required) {
    }
}
