package com.nexachat.conversation.dto;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/**
 * One member row of the inbox hydration query (V38+ read model). For the
 * caller it also carries the page-level projections that are constant per
 * conversation — unread count (watermark model), private label ids, the
 * caller's own AI opt-out flag — plus the either-direction block flag that
 * gates avatars and direct-peer presence, and the direct-peer presence
 * columns. All of it is read in a single statement for the whole page.
 */
public record InboxMemberHydration(
        UUID conversationId,
        Conversation.Type conversationType,
        UUID userId,
        String displayName,
        String avatarUrl,
        ConversationMember.Role role,
        long lastReadSeq,
        long lastDeliveredSeq,
        boolean showSeen,
        boolean showPresence,
        Instant lastSeenAt,
        boolean blocked,
        long unreadCount,
        List<UUID> labelIds,
        boolean aiOptOut
) {

    public InboxMemberHydration {
        labelIds = labelIds == null ? List.of() : List.copyOf(labelIds);
    }

    /** Pre-presence/blocks/labels shape used by compact fixtures. */
    public InboxMemberHydration(UUID conversationId, Conversation.Type conversationType,
                                UUID userId, String displayName, String avatarUrl,
                                ConversationMember.Role role, long lastReadSeq,
                                long lastDeliveredSeq, boolean showSeen) {
        this(conversationId, conversationType, userId, displayName, avatarUrl, role,
                lastReadSeq, lastDeliveredSeq, showSeen, false, null, false, 0L, List.of(), false);
    }
}
