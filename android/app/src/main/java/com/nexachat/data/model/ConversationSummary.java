package com.nexachat.data.model;

import androidx.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import com.nexachat.data.support.PeerPresence;
/**
 * Inbox row as the feature layer sees it. The group title or direct peer name
 * is already resolved, so a bare {@code [OTHER]} value never reaches the UI.
 */
public final class ConversationSummary {

    private static final String TYPE_GROUP = "GROUP";

    private final String id;
    private final String type;
    /** Group title; null for direct rows. */
    @Nullable private final String title;
    @Nullable private final String lastMessageContent;
    @Nullable private final String lastMessageSenderName;
    /**
     * Sender id of the last message when the inbox payload or a live event
     * exposed it; used to distinguish the caller's own preview from a peer's.
     */
    @Nullable private final String lastMessageSenderId;
    @Nullable private final Long lastMessageAtEpochMs;
    private final long lastMessageSeq;
    private final int unreadCount;
    /** Caller's own read watermark from the last inbox or delta payload (0 when unknown). */
    private final long myLastReadSeq;
    @Nullable private final String otherUserName;
    @Nullable private final String otherUserAvatar;
    /** Group avatar set by an admin; null for direct rows and unstyled groups. */
    @Nullable private final String avatarUrl;
    /** Highest other-member read watermark, used for direct seen receipts. */
    private final long peerReadSeq;
    /** Highest other-member delivered watermark, used for 2-tick delivered receipts. */
    private final long peerDeliveredSeq;
    /** Caller member role from the inbox payload, used for group affordances. */
    private final String myRole;
    /** Direct peer user id, used as the presence lookup key. */
    @Nullable private final String otherUserId;
    /** Soft-deleted last message, rendered as a neutral inbox snippet. */
    private final boolean lastMessageDeleted;
    /** Live or seeded direct-peer presence; null for groups or hidden peers. */
    @Nullable private final PeerPresence peerPresence;
    /** Caller's own mute flag as returned by the server. */
    private final boolean muted;
    /** Timed-mute expiry; null when the mute is forever or absent. */
    @Nullable private final Long mutedUntilEpochMs;
    /** Caller's own archive flag. */
    private final boolean archived;
    /** Caller's own per-conversation AI opt-out flag. */
    private final boolean aiOptOut;
    /** True if the conversation is pinned by the caller. */
    private final boolean pinned;
    /** Epoch milliseconds when pinned; null while not pinned. */
    @Nullable private final Long pinnedAtEpochMs;
    /** Caller-owned labels assigned to this conversation. */
    private final List<String> labelIds;
    /** Server flag: E2EE enabled on this direct conversation. */
    private final boolean e2eeEnabled;
    /** The last-message preview is ciphertext; the inbox shows a neutral tag. */
    private final boolean lastMessageEncrypted;
    /** Server type of the last message; SYSTEM lines localize through the event formatter. */
    @Nullable private final String lastMessageType;
    /** Disappearing-message timer in seconds; 0 = off. */
    private final int disappearingSeconds;
    /** Direct-chat streak length; 0 when none. */
    private final int streakCount;
    /** The streak is alive but the caller has not completed today. */
    private final boolean streakAtRisk;
    /** Synced per-member wallpaper preset key (V57, R3); null = default theme. */
    @Nullable private final String wallpaperKey;
    /** 0..100 scrim strength drawn over the wallpaper for bubble legibility. */
    private final int wallpaperDim;

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, 0L, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, pinned,
                pinnedAtEpochMs, List.of(), false, false, null);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs,
            List<String> labelIds) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, 0L, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, pinned,
                pinnedAtEpochMs, labelIds, false, false, null);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            long myLastReadSeq,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs,
            List<String> labelIds,
            boolean e2eeEnabled,
            boolean lastMessageEncrypted,
            @Nullable String lastMessageType) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, myLastReadSeq, otherUserName, otherUserAvatar,
                avatarUrl, peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, pinned, pinnedAtEpochMs,
                labelIds, e2eeEnabled, lastMessageEncrypted, lastMessageType, 0);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            long myLastReadSeq,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs,
            List<String> labelIds,
            boolean e2eeEnabled,
            boolean lastMessageEncrypted,
            @Nullable String lastMessageType,
            int disappearingSeconds) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, myLastReadSeq, otherUserName, otherUserAvatar,
                avatarUrl, peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, pinned,
                pinnedAtEpochMs, labelIds, e2eeEnabled, lastMessageEncrypted, lastMessageType,
                disappearingSeconds, 0, false);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            long myLastReadSeq,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs,
            List<String> labelIds,
            boolean e2eeEnabled,
            boolean lastMessageEncrypted,
            @Nullable String lastMessageType,
            int disappearingSeconds,
            int streakCount,
            boolean streakAtRisk) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, myLastReadSeq, otherUserName, otherUserAvatar,
                avatarUrl, peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, pinned,
                pinnedAtEpochMs, labelIds, e2eeEnabled, lastMessageEncrypted, lastMessageType,
                disappearingSeconds, streakCount, streakAtRisk, null, 0);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            long myLastReadSeq,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs,
            List<String> labelIds,
            boolean e2eeEnabled,
            boolean lastMessageEncrypted,
            @Nullable String lastMessageType,
            int disappearingSeconds,
            int streakCount,
            boolean streakAtRisk,
            @Nullable String wallpaperKey,
            int wallpaperDim) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, myLastReadSeq, otherUserName, otherUserAvatar,
                avatarUrl, peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, pinned,
                pinnedAtEpochMs, labelIds, e2eeEnabled, lastMessageEncrypted, lastMessageType,
                disappearingSeconds, streakCount, streakAtRisk, wallpaperKey, wallpaperDim, null);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            long myLastReadSeq,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs,
            List<String> labelIds,
            boolean e2eeEnabled,
            boolean lastMessageEncrypted,
            @Nullable String lastMessageType,
            int disappearingSeconds,
            int streakCount,
            boolean streakAtRisk,
            @Nullable String wallpaperKey,
            int wallpaperDim,
            @Nullable String lastMessageSenderId) {
        this.wallpaperKey = wallpaperKey == null || wallpaperKey.isBlank() ? null : wallpaperKey;
        this.wallpaperDim = Math.max(0, Math.min(100, wallpaperDim));
        this.streakCount = Math.max(0, streakCount);
        this.streakAtRisk = streakAtRisk;
        this.disappearingSeconds = disappearingSeconds;
        this.e2eeEnabled = e2eeEnabled;
        this.lastMessageEncrypted = lastMessageEncrypted;
        this.lastMessageType = lastMessageType;
        this.id = Objects.requireNonNull(id, "id");
        this.type = Objects.requireNonNull(type, "type");
        this.title = title;
        this.lastMessageContent = lastMessageContent;
        this.lastMessageSenderName = lastMessageSenderName;
        this.lastMessageSenderId = lastMessageSenderId == null || lastMessageSenderId.isBlank()
                ? null : lastMessageSenderId;
        this.lastMessageAtEpochMs = lastMessageAtEpochMs;
        this.lastMessageSeq = lastMessageSeq;
        this.unreadCount = unreadCount;
        this.myLastReadSeq = Math.max(0L, myLastReadSeq);
        this.otherUserName = otherUserName;
        this.otherUserAvatar = otherUserAvatar;
        this.avatarUrl = avatarUrl;
        this.peerReadSeq = peerReadSeq;
        this.peerDeliveredSeq = peerDeliveredSeq;
        this.myRole = myRole;
        this.otherUserId = otherUserId;
        this.lastMessageDeleted = lastMessageDeleted;
        this.peerPresence = peerPresence;
        this.muted = muted;
        this.mutedUntilEpochMs = mutedUntilEpochMs;
        this.archived = archived;
        this.aiOptOut = aiOptOut;
        this.pinned = pinned;
        this.pinnedAtEpochMs = pinnedAtEpochMs;
        this.labelIds = List.copyOf(Objects.requireNonNull(labelIds, "labelIds"));
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut, false, null);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            boolean pinned,
            @Nullable Long pinnedAtEpochMs) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, false, null, false, false, pinned, pinnedAtEpochMs);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, false, null, false, false, false, null);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, 0L, myRole, otherUserId, lastMessageDeleted, peerPresence,
                false, null, false, false, false, null);
    }

    public ConversationSummary(
            String id,
            String type,
            @Nullable String title,
            @Nullable String lastMessageContent,
            @Nullable String lastMessageSenderName,
            @Nullable Long lastMessageAtEpochMs,
            long lastMessageSeq,
            int unreadCount,
            @Nullable String otherUserName,
            @Nullable String otherUserAvatar,
            @Nullable String avatarUrl,
            long peerReadSeq,
            long peerDeliveredSeq,
            @Nullable String myRole,
            @Nullable String otherUserId,
            boolean lastMessageDeleted,
            @Nullable PeerPresence peerPresence,
            List<String> labelIds) {
        this(id, type, title, lastMessageContent, lastMessageSenderName, lastMessageAtEpochMs,
                lastMessageSeq, unreadCount, otherUserName, otherUserAvatar, avatarUrl,
                peerReadSeq, peerDeliveredSeq, myRole, otherUserId, lastMessageDeleted,
                peerPresence, false, null, false, false, false, null, labelIds);
    }

    public String getId() { return id; }
    public String getType() { return type; }
    @Nullable public String getTitle() { return title; }
    @Nullable public String getLastMessageContent() { return lastMessageContent; }
    @Nullable public String getLastMessageSenderName() { return lastMessageSenderName; }
    @Nullable public String getLastMessageSenderId() { return lastMessageSenderId; }
    @Nullable public Long getLastMessageAtEpochMs() { return lastMessageAtEpochMs; }
    public long getLastMessageSeq() { return lastMessageSeq; }
    public int getUnreadCount() { return unreadCount; }
    public long getMyLastReadSeq() { return myLastReadSeq; }
    @Nullable public String getOtherUserName() { return otherUserName; }
    @Nullable public String getOtherUserAvatar() { return otherUserAvatar; }
    @Nullable public String getAvatarUrl() { return avatarUrl; }
    public long getPeerReadSeq() { return peerReadSeq; }
    public long getPeerDeliveredSeq() { return peerDeliveredSeq; }
    @Nullable public String getMyRole() { return myRole; }
    @Nullable public String getOtherUserId() { return otherUserId; }
    public boolean getLastMessageDeleted() { return lastMessageDeleted; }
    @Nullable public PeerPresence getPeerPresence() { return peerPresence; }
    public boolean isMuted() { return muted; }
    @Nullable public Long getMutedUntilEpochMs() { return mutedUntilEpochMs; }
    public boolean isArchived() { return archived; }
    public boolean isAiOptOut() { return aiOptOut; }
    public boolean isPinned() { return pinned; }
    @Nullable public Long getPinnedAtEpochMs() { return pinnedAtEpochMs; }
    public List<String> getLabelIds() { return labelIds; }
    public boolean isE2eeEnabled() { return e2eeEnabled; }
    public boolean isLastMessageEncrypted() { return lastMessageEncrypted; }
    @Nullable public String getLastMessageType() { return lastMessageType; }
    /** Disappearing-message timer in seconds; 0 = off. */
    public int getDisappearingSeconds() { return disappearingSeconds; }
    public int getStreakCount() { return streakCount; }
    public boolean isStreakAtRisk() { return streakAtRisk; }
    @Nullable public String getWallpaperKey() { return wallpaperKey; }
    public int getWallpaperDim() { return wallpaperDim; }

    /** Copy carrying the last-message sender identity resolved outside Room. */
    public ConversationSummary withLastMessageSenderId(@Nullable String senderId) {
        if (Objects.equals(lastMessageSenderId, senderId)) {
            return this;
        }
        return new ConversationSummary(id, type, title, lastMessageContent, lastMessageSenderName,
                lastMessageAtEpochMs, lastMessageSeq, unreadCount, myLastReadSeq, otherUserName,
                otherUserAvatar, avatarUrl, peerReadSeq, peerDeliveredSeq, myRole, otherUserId,
                lastMessageDeleted, peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut,
                pinned, pinnedAtEpochMs, labelIds, e2eeEnabled, lastMessageEncrypted,
                lastMessageType, disappearingSeconds, streakCount, streakAtRisk, wallpaperKey,
                wallpaperDim, senderId);
    }

    /**
     * A timed mute expires lazily: the stored flag stays true while the expiry
     * is in the past, so UI reads must combine both values with the clock.
     */
    public boolean isMutedAt(long nowEpochMs) {
        return muted && (mutedUntilEpochMs == null || mutedUntilEpochMs > nowEpochMs);
    }

    /**
     * Deterministic inbox ordering: pinned conversations first (by pinnedAt desc).
     * Ties among pinned and all unpinned conversations sort by activity (lastMessageAt desc),
     * broken by id.
     */
    public static final java.util.Comparator<ConversationSummary> INBOX_COMPARATOR = (a, b) -> {
        if (a.isPinned() != b.isPinned()) {
            return a.isPinned() ? -1 : 1;
        }
        if (a.isPinned()) {
            long aPin = a.getPinnedAtEpochMs() != null ? a.getPinnedAtEpochMs() : 0L;
            long bPin = b.getPinnedAtEpochMs() != null ? b.getPinnedAtEpochMs() : 0L;
            if (aPin != bPin) {
                return Long.compare(bPin, aPin);
            }
        }
        long aAt = a.getLastMessageAtEpochMs() != null ? a.getLastMessageAtEpochMs() : 0L;
        long bAt = b.getLastMessageAtEpochMs() != null ? b.getLastMessageAtEpochMs() : 0L;
        if (aAt != bAt) {
            return Long.compare(bAt, aAt);
        }
        return a.getId().compareTo(b.getId());
    };

    /** The group title wins over the direct peer name. */
    public String getDisplayName() {
        return title != null ? title : otherUserName != null ? otherUserName : "";
    }

    @Nullable
    /** The group image wins; direct rows fall back to the peer avatar. */
    public String getDisplayAvatar() {
        return avatarUrl != null ? avatarUrl : otherUserAvatar;
    }

    public boolean isGroup() {
        return TYPE_GROUP.equals(type);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ConversationSummary that)) return false;
        return lastMessageSeq == that.lastMessageSeq
                && unreadCount == that.unreadCount
                && myLastReadSeq == that.myLastReadSeq
                && peerReadSeq == that.peerReadSeq
                && peerDeliveredSeq == that.peerDeliveredSeq
                && lastMessageDeleted == that.lastMessageDeleted
                && e2eeEnabled == that.e2eeEnabled
                && lastMessageEncrypted == that.lastMessageEncrypted
                && muted == that.muted
                && archived == that.archived
                && aiOptOut == that.aiOptOut
                && pinned == that.pinned
                && Objects.equals(pinnedAtEpochMs, that.pinnedAtEpochMs)
                && Objects.equals(labelIds, that.labelIds)
                && id.equals(that.id)
                && type.equals(that.type)
                && Objects.equals(title, that.title)
                && Objects.equals(lastMessageContent, that.lastMessageContent)
                && Objects.equals(lastMessageSenderName, that.lastMessageSenderName)
                && Objects.equals(lastMessageSenderId, that.lastMessageSenderId)
                && Objects.equals(lastMessageAtEpochMs, that.lastMessageAtEpochMs)
                && Objects.equals(otherUserName, that.otherUserName)
                && Objects.equals(otherUserAvatar, that.otherUserAvatar)
                && Objects.equals(avatarUrl, that.avatarUrl)
                && Objects.equals(myRole, that.myRole)
                && Objects.equals(otherUserId, that.otherUserId)
                && Objects.equals(peerPresence, that.peerPresence)
                && Objects.equals(mutedUntilEpochMs, that.mutedUntilEpochMs)
                && Objects.equals(lastMessageType, that.lastMessageType)
                && disappearingSeconds == that.disappearingSeconds
                && streakCount == that.streakCount
                && streakAtRisk == that.streakAtRisk
                && Objects.equals(wallpaperKey, that.wallpaperKey)
                && wallpaperDim == that.wallpaperDim;
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, type, title, lastMessageContent, lastMessageSenderName,
                lastMessageSenderId,
                lastMessageAtEpochMs, lastMessageSeq, unreadCount, myLastReadSeq, otherUserName,
                otherUserAvatar, avatarUrl, peerReadSeq, peerDeliveredSeq, myRole, otherUserId,
                lastMessageDeleted, peerPresence, muted, mutedUntilEpochMs, archived, aiOptOut,
                pinned, pinnedAtEpochMs, labelIds, lastMessageType, e2eeEnabled, lastMessageEncrypted,
                disappearingSeconds, streakCount, streakAtRisk, wallpaperKey, wallpaperDim);
    }
}
