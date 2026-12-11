package com.nexachat.message.dto;

import java.util.UUID;

/** Batched sync fence snapshot keyed by conversation id for V2 delta sync. */
public record ConversationSyncFence(
        UUID conversationId,
        long changeUpperBound,
        long generation,
        long maxSeq
) {
    public SyncFence toSyncFence() {
        return new SyncFence(changeUpperBound, generation, maxSeq);
    }
}
