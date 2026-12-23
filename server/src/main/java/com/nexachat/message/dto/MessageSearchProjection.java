package com.nexachat.message.dto;

import java.time.Instant;
import java.util.UUID;

/** Shared native message projection for search and legacy edit paging. */
public interface MessageSearchProjection {
    UUID getId();
    UUID getConversationId();
    Long getSeq();
    UUID getSenderId();
    String getSenderDisplayName();
    String getType();
    String getContent();
    UUID getClientMessageId();
    UUID getReplyToId();
    Instant getCreatedAt();
    Instant getEditedAt();
    Instant getDeletedAt();
    Boolean getMentionAll();
    Long getChangeVersion();
    Long getGeneration();
    Instant getExpiresAt();
}
