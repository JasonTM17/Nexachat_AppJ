package com.nexachat.conversation.dto;

import com.nexachat.conversation.entity.Conversation;
import java.time.Instant;
import java.util.UUID;
/**
 * Internal projection for the inbox query: one row per conversation the caller
 * belongs to, carrying the caller's own read watermark, the denormalized
 * last-message pointers (plan §9.3.5 — no MAX(seq) per conversation) and the
 * caller's own mute/archive/pin preferences.
 *
 * <p>{@code muted}/{@code mutedUntil} are the raw stored values; the service
 * applies the lazy expiry before publishing them. {@code pinned} sorts ahead
 * of the activity order and {@code pinnedAt} is {@code null} exactly when the
 * row is not pinned.
 *
 * <p>{@code wallpaperKey}/{@code wallpaperDim} are the caller's own per-chat
 * wallpaper (V57): {@code null} key means the default theme.
 *
 * <p>{@code joinedAt} is the caller's admission time: the {@code lastMessage*}
 * pointers are conversation-wide, so the read model compares the resolved
 * message's {@code createdAt} against it and withholds a preview the caller
 * was not admitted for.
 */
public record InboxConversationRow(
        UUID id,
        Conversation.Type type,
        String title,
        String avatarUrl,
        UUID lastMessageId,
        Long lastMessageSeq,
        Instant createdAt,
        long lastReadSeq,
        boolean muted,
        Instant mutedUntil,
        boolean archived,
        boolean pinned,
        Instant pinnedAt,
        boolean e2eeEnabled,
        Instant joinedAt,
        Integer disappearingSeconds,
        String wallpaperKey,
        int wallpaperDim
) {

    /** Pre-wallpaper shape used by legacy tests: default theme, no scrim. */
    public InboxConversationRow(UUID id, Conversation.Type type, String title, String avatarUrl,
                                UUID lastMessageId, Long lastMessageSeq, Instant createdAt,
                                long lastReadSeq, boolean muted, Instant mutedUntil,
                                boolean archived, boolean pinned, Instant pinnedAt,
                                boolean e2eeEnabled, Instant joinedAt, Integer disappearingSeconds) {
        this(id, type, title, avatarUrl, lastMessageId, lastMessageSeq, createdAt, lastReadSeq,
                muted, mutedUntil, archived, pinned, pinnedAt, e2eeEnabled, joinedAt,
                disappearingSeconds, null, 0);
    }

    /** Pre-E2EE shape: non-encrypted conversation, member admitted before any message. */
    public InboxConversationRow(UUID id, Conversation.Type type, String title, String avatarUrl,
                                UUID lastMessageId, Long lastMessageSeq, Instant createdAt,
                                long lastReadSeq, boolean muted, Instant mutedUntil,
                                boolean archived, boolean pinned, Instant pinnedAt) {
        this(id, type, title, avatarUrl, lastMessageId, lastMessageSeq, createdAt, lastReadSeq,
                muted, mutedUntil, archived, pinned, pinnedAt, false, Instant.EPOCH, null);
    }

    /** Pre-disappearing shape: no per-conversation expiry timer. */
    public InboxConversationRow(UUID id, Conversation.Type type, String title, String avatarUrl,
                                UUID lastMessageId, Long lastMessageSeq, Instant createdAt,
                                long lastReadSeq, boolean muted, Instant mutedUntil,
                                boolean archived, boolean pinned, Instant pinnedAt,
                                boolean e2eeEnabled, Instant joinedAt) {
        this(id, type, title, avatarUrl, lastMessageId, lastMessageSeq, createdAt, lastReadSeq,
                muted, mutedUntil, archived, pinned, pinnedAt, e2eeEnabled, joinedAt, null);
    }
}
