package com.nexachat.conversation.dto;

import com.nexachat.message.entity.Message;
import java.time.Instant;
import java.util.UUID;
/**
 * Inbox last-message preview projection: the message fields the entry needs
 * plus the encryption flag, fetched in one batched IN query for the page
 * instead of hydrating the full {@link com.nexachat.message.dto.MessageRow}
 * and then asking for encrypted ids again.
 */
public record InboxLastMessageRow(
        UUID id,
        UUID conversationId,
        long seq,
        UUID senderId,
        Message.Type type,
        String content,
        Instant createdAt,
        Instant deletedAt,
        Instant expiresAt,
        boolean encrypted
) {
}
