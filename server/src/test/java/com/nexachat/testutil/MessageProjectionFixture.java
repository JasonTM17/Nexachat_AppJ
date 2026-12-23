package com.nexachat.testutil;

import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.MessageSearchProjection;

import java.time.Instant;
import java.util.UUID;

/** Exact native projection adapter for unit-test message fixtures. */
public final class MessageProjectionFixture {
    private MessageProjectionFixture() {}

    public static MessageSearchProjection projection(MessageRow row) {
        return new MessageSearchProjection() {
            @Override public UUID getId() { return row.id(); }
            @Override public UUID getConversationId() { return row.conversationId(); }
            @Override public Long getSeq() { return row.seq(); }
            @Override public UUID getSenderId() { return row.senderId(); }
            @Override public String getSenderDisplayName() { return row.senderDisplayName(); }
            @Override public String getType() { return row.type().name(); }
            @Override public String getContent() { return row.content(); }
            @Override public UUID getClientMessageId() { return row.clientMessageId(); }
            @Override public UUID getReplyToId() { return row.replyToId(); }
            @Override public Instant getCreatedAt() { return row.createdAt(); }
            @Override public Instant getEditedAt() { return row.editedAt(); }
            @Override public Instant getDeletedAt() { return row.deletedAt(); }
            @Override public Boolean getMentionAll() { return row.mentionAll(); }
            @Override public Long getChangeVersion() { return row.changeVersion(); }
            @Override public Long getGeneration() { return row.generation(); }
            @Override public Instant getExpiresAt() { return row.expiresAt(); }
        };
    }
}
