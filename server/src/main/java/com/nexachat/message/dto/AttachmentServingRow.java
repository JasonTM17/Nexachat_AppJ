package com.nexachat.message.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Single-query projection for the raw {@code /api/v1/files/**} attachment
 * serving path: exactly the columns the authZ rule and the response headers
 * need, fetched in one join instead of an entity load plus a lazy
 * {@code Message} initialization (and without hydrating the owner/conversation
 * entities). {@code peerSuppressed} is boxed so a {@code LEFT JOIN} miss for an
 * unbound upload projects {@code null} cleanly.
 */
public record AttachmentServingRow(
        UUID id,
        UUID ownerId,
        String storageKey,
        Instant createdAt,
        String mimeType,
        long sizeBytes,
        UUID messageId,
        Instant messageCreatedAt,
        Instant messageDeletedAt,
        Instant messageExpiresAt,
        Boolean peerSuppressed,
        UUID conversationId) {

    /** True when the upload was claimed by a message. */
    public boolean bound() {
        return messageId != null;
    }

    /** True when the bound message carries a disappearing-message deadline. */
    public boolean disappearing() {
        return messageId != null && messageExpiresAt != null;
    }

    /** Null-safe view of the bound message's peer-suppression flag. */
    public boolean peerSuppressedFlag() {
        return Boolean.TRUE.equals(peerSuppressed);
    }
}
