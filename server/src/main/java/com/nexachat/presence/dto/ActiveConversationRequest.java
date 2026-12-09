package com.nexachat.presence.dto;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * Report body for the conversation a member is actively viewing. A
 * {@code null} conversationId is accepted on the POST path and simply clears
 * the record, mirroring the DELETE.
 */
public record ActiveConversationRequest(UUID conversationId) {

    public ActiveConversationRequest {
        // Bean validation runs on the record; the shape stays open on purpose
        // so clients can clear the focus without a second endpoint.
    }

    @NotNull
    public UUID conversationIdOrNull() {
        return conversationId;
    }
}
