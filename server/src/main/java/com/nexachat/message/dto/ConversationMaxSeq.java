package com.nexachat.message.dto;

import java.util.UUID;

/** Batched caller-visible latest message sequence per conversation id for V1 delta sync. */
public record ConversationMaxSeq(UUID conversationId, long maxSeq) {
}
