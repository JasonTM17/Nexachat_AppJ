package com.nexachat.conversation.dto;

import com.nexachat.conversation.ConversationMember;

import java.util.UUID;

/**
 * Batch member read model for the inbox: like {@link ConversationMemberView}
 * but carries the owning {@code conversationId} for grouping and
 * {@code avatarUrl} for the entry rows (inbox spec needs all four fields).
 */
public record InboxMemberView(
        UUID conversationId,
        UUID userId,
        String displayName,
        String phone,
        String avatarUrl,
        ConversationMember.Role role,
        long lastReadSeq,
        long lastDeliveredSeq,
        boolean showSeen
) {

    public InboxMemberView(UUID conversationId,
                           UUID userId,
                           String displayName,
                           String phone,
                           String avatarUrl,
                           ConversationMember.Role role) {
        this(conversationId, userId, displayName, phone, avatarUrl, role, 0L, 0L, true);
    }
}
