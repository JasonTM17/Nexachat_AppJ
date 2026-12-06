package com.nexachat.message.dto;

import java.time.Instant;
import java.util.UUID;

/** Lightweight native projection of a legacy recall page and its continuation witness. */
public interface MessageDeletionChange {
    UUID getMessageId();
    Instant getDeletedAt();
}
