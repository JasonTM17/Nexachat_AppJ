package com.nexachat.core.network.stomp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.nexachat.core.network.stomp.dto.LiveLocationFrameDto;
import java.util.List;

/** Typed realtime events decoded from the STOMP envelope. */
public sealed interface ChatEvent
        permits ChatEvent.MessageCreated,
                ChatEvent.MessageUpdated,
                ChatEvent.MessageDeleted,
                ChatEvent.Presence,
                ChatEvent.UserTyping,
                ChatEvent.MessageRead,
                ChatEvent.MessageDelivered,
                ChatEvent.ConversationUpdated,
                ChatEvent.ReactionUpdated,
                ChatEvent.PinUpdated,
                ChatEvent.LocationLiveUpdated,
                ChatEvent.ScheduledMessageUpdated,
                ChatEvent.ActivityCreated,
                ChatEvent.GroupCallUpdated,
                ChatEvent.SendRejected,
                ChatEvent.Unknown {

    @Nullable
    String conversationId();

    /** Bean-style accessor for code holding the base event type. */
    @Nullable
    default String getConversationId() {
        return conversationId();
    }

    record MessageCreated(
            @NonNull MessageDto message,
            @Nullable String conversationId,
            @Nullable String serverTs) implements ChatEvent {

        @NonNull
        public MessageDto getMessage() {
            return message;
        }

        @Nullable
        public String getServerTs() {
            return serverTs;
        }
    }

    /** {@code MESSAGE_UPDATED}: the full hydrated message after an edit. */
    record MessageUpdated(
            @NonNull MessageDto message,
            @Nullable String conversationId,
            @Nullable String serverTs) implements ChatEvent {

        @NonNull
        public MessageDto getMessage() {
            return message;
        }

        @Nullable
        public String getServerTs() {
            return serverTs;
        }
    }

    /** {@code MESSAGE_DELETED}: a soft delete. */
    record MessageDeleted(
            @Nullable String conversationId,
            @Nullable String messageId,
            @Nullable String deletedAt,
            @Nullable Long changeVersion,
            @Nullable Long generation) implements ChatEvent {

        public MessageDeleted(String conversationId, String messageId, String deletedAt) {
            this(conversationId, messageId, deletedAt, null, null);
        }

        @Nullable public Long getChangeVersion() { return changeVersion; }
        @Nullable public Long getGeneration() { return generation; }

        @Nullable
        public String getMessageId() {
            return messageId;
        }

        @Nullable
        public String getDeletedAt() {
            return deletedAt;
        }
    }

    /** {@code USER_ONLINE}/{@code USER_OFFLINE} on {@code /user/queue/presence}. */
    record Presence(
            @Nullable String userId,
            boolean online,
            @Nullable String lastSeenAt,
            @Nullable String serverTs) implements ChatEvent {

        public Presence(
                @Nullable String userId,
                boolean online,
                @Nullable String lastSeenAt) {
            this(userId, online, lastSeenAt, null);
        }

        @Nullable
        public String getUserId() {
            return userId;
        }

        public boolean getOnline() {
            return online;
        }

        @Nullable
        public String getLastSeenAt() {
            return lastSeenAt;
        }

        @Nullable
        public String getServerTs() {
            return serverTs;
        }

        @Override
        public String conversationId() {
            return null;
        }
    }

    record UserTyping(
            @Nullable String conversationId,
            @Nullable String userId,
            @Nullable String displayName) implements ChatEvent {

        @Nullable
        public String getUserId() {
            return userId;
        }

        @Nullable
        public String getDisplayName() {
            return displayName;
        }
    }

    record MessageRead(
            @Nullable String conversationId,
            @Nullable String userId,
            @Nullable Long upToSeq) implements ChatEvent {

        @Nullable
        public String getUserId() {
            return userId;
        }

        @Nullable
        public Long getUpToSeq() {
            return upToSeq;
        }
    }

    record MessageDelivered(
            @Nullable String conversationId,
            @Nullable String userId,
            @Nullable Long upToSeq) implements ChatEvent {

        @Nullable
        public String getUserId() {
            return userId;
        }

        @Nullable
        public Long getUpToSeq() {
            return upToSeq;
        }
    }

    record ConversationUpdated(
            @Nullable String conversationId,
            @Nullable String change,
            @NonNull List<String> memberIds,
            @Nullable Boolean e2eeEnabled,
            @Nullable String title,
            @Nullable Integer disappearingSeconds,
            @Nullable String wallpaperKey,
            @Nullable Integer wallpaperDim) implements ChatEvent {

        public ConversationUpdated(@Nullable String conversationId) {
            this(conversationId, null, List.of());
        }

        public ConversationUpdated(
                @Nullable String conversationId, @Nullable String change) {
            this(conversationId, change, List.of());
        }

        public ConversationUpdated(
                @Nullable String conversationId, @Nullable String change,
                @NonNull List<String> memberIds) {
            this(conversationId, change, memberIds, null);
        }

        public ConversationUpdated(
                @Nullable String conversationId, @Nullable String change,
                @NonNull List<String> memberIds, @Nullable Boolean e2eeEnabled) {
            this(conversationId, change, memberIds, e2eeEnabled, null);
        }

        public ConversationUpdated(
                @Nullable String conversationId, @Nullable String change,
                @NonNull List<String> memberIds, @Nullable Boolean e2eeEnabled,
                @Nullable String title) {
            this(conversationId, change, memberIds, e2eeEnabled, title, null);
        }

        public ConversationUpdated(
                @Nullable String conversationId, @Nullable String change,
                @NonNull List<String> memberIds, @Nullable Boolean e2eeEnabled,
                @Nullable String title, @Nullable Integer disappearingSeconds) {
            this(conversationId, change, memberIds, e2eeEnabled, title, disappearingSeconds,
                    null, null);
        }

        /** Group title carried by the update payload; null when absent. */
        @Nullable
        public String getTitle() {
            return title;
        }

        /** E2EE flag sent on the conversation-updated frame; null when absent. */
        @Nullable
        public Boolean getE2eeEnabled() {
            return e2eeEnabled;
        }

        /** Disappearing timer in seconds; null when the frame does not carry it. */
        @Nullable
        public Integer getDisappearingSeconds() {
            return disappearingSeconds;
        }

        /** Shared wallpaper key ({@code aurora} or {@code photo:<token>}); null when default/omitted. */
        @Nullable
        public String getWallpaperKey() {
            return wallpaperKey;
        }

        /** Shared wallpaper scrim dim (0..100); null when omitted. */
        @Nullable
        public Integer getWallpaperDim() {
            return wallpaperDim;
        }

        @Nullable
        public String getChange() {
            return change;
        }

        @NonNull
        public List<String> getMemberIds() {
            return memberIds;
        }

        /** Whether this frame announces that somebody left or was removed. */
        public boolean isRemovalEvent() {
            return "MEMBER_REMOVED".equals(change) || "MEMBER_LEFT".equals(change);
        }

        /**
         * True only when a removal frame's authoritative member snapshot no
         * longer contains the current user. Another member leaving leaves the
         * caller in the snapshot, so the conversation is retained.
         */
        public boolean isSelfRemoval(@Nullable String myUserId) {
            return myUserId != null && isRemovalEvent() && !memberIds.contains(myUserId);
        }
    }

    /** Full reaction summary set; an empty list clears the stored set. */
    record ReactionUpdated(
            @Nullable String conversationId,
            @Nullable String messageId,
            @NonNull List<ReactionSummaryDto> reactions) implements ChatEvent {

        @Nullable
        public String getMessageId() {
            return messageId;
        }

        @NonNull
        public List<ReactionSummaryDto> getReactions() {
            return reactions;
        }
    }

    /** {@code PIN_UPDATED}: add or remove a pin. */
    record PinUpdated(
            @Nullable String conversationId,
            @Nullable String messageId,
            @Nullable Boolean pinned) implements ChatEvent {

        @Nullable
        public String getMessageId() {
            return messageId;
        }

        @Nullable
        public Boolean getPinned() {
            return pinned;
        }
    }

    /**
     * {@code SCHEDULED_MESSAGE_UPDATED} on {@code /user/queue/inbox}: a scheduled
     * row reached a terminal status. Carries the payload fields only; the open
     * scheduled list refetches rather than trusting the push.
     */
    record ScheduledMessageUpdated(
            @Nullable String conversationId,
            @Nullable String scheduledId,
            @Nullable String clientMessageId,
            @Nullable String status,
            @Nullable String failureCode,
            @Nullable String sendAt,
            @Nullable String sentMessageId) implements ChatEvent {

        @Nullable
        public String getScheduledId() {
            return scheduledId;
        }

        @Nullable
        public String getClientMessageId() {
            return clientMessageId;
        }

        @Nullable
        public String getStatus() {
            return status;
        }

        @Nullable
        public String getFailureCode() {
            return failureCode;
        }

        @Nullable
        public String getSendAt() {
            return sendAt;
        }

        @Nullable
        public String getSentMessageId() {
            return sentMessageId;
        }
    }

    /** A {@code /user/queue/errors} response to a rejected SEND. */
    record SendRejected(
            @Nullable String code,
            @Nullable String clientMessageId,
            @Nullable String callId,
            @Nullable String conversationId) implements ChatEvent {

        public SendRejected(@Nullable String code, @Nullable String clientMessageId) {
            this(code, clientMessageId, null, null);
        }

        /** Java bean accessor retained for the call-signaling client. */
        @Nullable
        public String getCode() {
            return code;
        }

        /** Java bean accessor retained for Java call sites. */
        @Nullable
        public String getClientMessageId() {
            return clientMessageId;
        }

        /** Java bean accessor retained for the call-signaling client. */
        @Nullable
        public String getCallId() {
            return callId;
        }

        /** Java bean accessor retained for the call-signaling client. */
        @Nullable
        public String getConversationId() {
            return conversationId;
        }
    }

    /**
     * A peer's ephemeral live position. Nothing is persisted: the absolute
     * expiry in the frame lets the UI retire the marker on its own clock, which
     * is what makes a server restart harmless.
     */
    record LocationLiveUpdated(
            @Nullable LiveLocationFrameDto frame,
            @Nullable String conversationId,
            @Nullable String serverTs) implements ChatEvent {

        @Nullable
        public LiveLocationFrameDto getFrame() {
            return frame;
        }

        @Nullable
        public String getServerTs() {
            return serverTs;
        }
    }

    /**
     * {@code ACTIVITY_CREATED} on {@code /user/queue/activity}: a social
     * activity row (for example a friend request) was created for this account.
     * {@code id} matches the FCM notification id used for cross-channel dedupe.
     */
    record ActivityCreated(
            @Nullable String id,
            @Nullable String kind,
            @Nullable String actorId,
            @Nullable String actorName,
            @Nullable String actorAvatarUrl,
            @Nullable String targetId,
            @Nullable String createdAt,
            @Nullable String serverTs) implements ChatEvent {

        @Override
        @Nullable
        public String conversationId() {
            return null;
        }

        @Nullable
        public String getId() {
            return id;
        }

        @Nullable
        public String getKind() {
            return kind;
        }

        @Nullable
        public String getActorId() {
            return actorId;
        }

        @Nullable
        public String getActorName() {
            return actorName;
        }

        @Nullable
        public String getActorAvatarUrl() {
            return actorAvatarUrl;
        }

        @Nullable
        public String getTargetId() {
            return targetId;
        }

        @Nullable
        public String getCreatedAt() {
            return createdAt;
        }

        @Nullable
        public String getServerTs() {
            return serverTs;
        }
    }

    record GroupCallUpdated(
            @Nullable String conversationId,
            boolean active,
            int participants,
            boolean video,
            boolean started,
            boolean ended,
            @Nullable String starterUserId,
            @Nullable String starterName,
            @Nullable String groupName,
            long startedAtMs,
            @Nullable String serverTs) implements ChatEvent {
    }

    record Unknown(
            @Nullable String eventType,
            @Nullable String conversationId) implements ChatEvent {

        @Nullable
        public String getEventType() {
            return eventType;
        }
    }
}
