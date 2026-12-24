package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.core.ui.components.MessageGroupPosition;
import java.util.List;
/**
 * Pure presentation rules for chat bubble state and message lookup.
 */
public final class ChatBubbleRules {

    public static final int SENDER_PALETTE_SIZE = 8;

    private ChatBubbleRules() {}

    public static BubbleContainerColorRole resolveBubbleContainerRole(DeliveryStatus status, boolean mine) {
        if (status == DeliveryStatus.FAILED) {
            return BubbleContainerColorRole.ERROR;
        }
        return mine ? BubbleContainerColorRole.MINE : BubbleContainerColorRole.PEER;
    }

    public static boolean isMessageReplyable(DeliveryStatus status) {
        return status == DeliveryStatus.SENT || status == DeliveryStatus.DELIVERED
                || status == DeliveryStatus.READ;
    }

    /**
     * Only live peer messages can be reported; own messages are managed through
     * edit, recall or delete instead.
     */
    public static boolean shouldOfferReport(@Nullable ChatMessage message) {
        return message != null
                && !message.getMine()
                && isMessageReplyable(message.getStatus())
                && !message.isDeleted()
                && !message.isDecryptFailed();
    }

    public static boolean isRetryAffordanceVisible(DeliveryStatus status) {
        return status == DeliveryStatus.FAILED;
    }

    /**
     * While the keyset pause holds, a FAILED row can only ever fail again:
     * the durable verdict refuses the resend until re-verification, so the
     * tap-to-retry affordance stays off rather than looping the same refusal.
     */
    public static boolean isRetryAffordanceVisible(
            DeliveryStatus status, boolean sendingPaused) {
        return status == DeliveryStatus.FAILED && !sendingPaused;
    }

    public static boolean isRetryAffordanceVisible(ChatMessage message, boolean sendingPaused) {
        return message.getAttachmentRejection() == null
                && isRetryAffordanceVisible(message.getStatus(), sendingPaused);
    }

    public static boolean canDiscardRejectedAttachment(@Nullable ChatMessage message) {
        return message != null && message.getMine() && message.getClientMessageId() != null
                && message.getStatus() == DeliveryStatus.FAILED && !message.isDeleted()
                && message.getAttachmentRejection() != null;
    }

    /**
     * The FAILED meta label must agree with the tap: while sends are paused
     * the retry affordance is off for every failed row, so an ordinary
     * failure wears the neutral not-sent stamp instead of promising a retry
     * that does nothing. Only the rows the pause itself failed keep the
     * paused reason.
     */
    @StringRes
    public static int failedRowLabelRes(
            DeliveryStatus status,
            boolean pausedRefusal,
            @StringRes int pausedReasonRes) {
        if (status != DeliveryStatus.FAILED) {
            return 0;
        }
        if (pausedReasonRes != 0) {
            return pausedRefusal ? pausedReasonRes : R.string.message_not_sent;
        }
        return R.string.action_retry;
    }

    @StringRes
    public static int failedRowLabelRes(ChatMessage message, @StringRes int pausedReasonRes) {
        ChatMessage.AttachmentRejection rejection = message.getAttachmentRejection();
        if (message.getStatus() == DeliveryStatus.FAILED && rejection != null) {
            return switch (rejection) {
                case FILE_TOO_LARGE -> R.string.error_staged_attachment_too_large;
                case MIME_NOT_ALLOWED -> R.string.error_attachment_mime_not_allowed;
            };
        }
        return failedRowLabelRes(message.getStatus(), message.isPausedRefusal(), pausedReasonRes);
    }

    public static int resolveSenderPaletteIndex(String senderId) {
        if (senderId == null) {
            return 0;
        }
        // Spread the hash before taking the palette slot: modulo 8 reads only
        // the low 3 bits, and UUID-shaped ids collide systematically there.
        int hash = senderId.hashCode();
        hash ^= hash >>> 16;
        return Math.floorMod(hash, SENDER_PALETTE_SIZE);
    }

    /** Outgoing meta row alpha: translucent white over the deep end of the gradient. */
    public static final float OUTGOING_META_ALPHA = 0.80f;

    public static int bubbleRowPaddingTopDp(MessageGroupPosition position) {
        // Tight 1dp + 1dp inside a sender run, generous 5dp + 5dp between groups.
        return position == MessageGroupPosition.FIRST || position == MessageGroupPosition.SINGLE ? 5 : 1;
    }

    public static int bubbleRowPaddingBottomDp(MessageGroupPosition position) {
        return position == MessageGroupPosition.LAST || position == MessageGroupPosition.SINGLE ? 5 : 1;
    }

    /** Outgoing meta alpha: subtler than body text yet still contrast-safe at the gradient end. */
    public static float outgoingMetaAlpha() {
        return OUTGOING_META_ALPHA;
    }

    /**
     * Only adjacent messages share the tighter sender-side corners. Exposed ends
     * stay fully round, including the first and last edges of a group. Order is
     * top left, top right, bottom right, bottom left (GradientDrawable).
     */
    public static boolean[] bubbleMergedCorners(MessageGroupPosition position, boolean tailOnRight) {
        boolean[] merged = new boolean[4];
        merged[tailOnRight ? 2 : 3] =
                position == MessageGroupPosition.FIRST || position == MessageGroupPosition.MIDDLE;
        merged[tailOnRight ? 1 : 0] =
                position == MessageGroupPosition.MIDDLE || position == MessageGroupPosition.LAST;
        return merged;
    }

    /**
     * The sender-side bottom corner of the last (or only) bubble in a run is
     * tucked in as the subtle tail corner. Order is top left, top right, bottom
     * right, bottom left; RTL mirrors the sender side.
     */
    public static boolean[] bubbleTailCorners(MessageGroupPosition position, boolean tailOnRight) {
        boolean[] tail = new boolean[4];
        tail[tailOnRight ? 2 : 3] =
                position == MessageGroupPosition.SINGLE || position == MessageGroupPosition.LAST;
        return tail;
    }

    /**
     * Full eight-float corner array for a bubble shape: merged joins (tight),
     * tail corner (subtler), otherwise the outer radius. RTL mirroring comes
     * from {@code tailOnRight}.
     */
    public static float[] bubbleCornerRadii(
            MessageGroupPosition position,
            boolean tailOnRight,
            float outerRadius,
            float joinRadius,
            float tailRadius
    ) {
        boolean[] merged = bubbleMergedCorners(position, tailOnRight);
        boolean[] tail = bubbleTailCorners(position, tailOnRight);
        float[] radii = new float[8];
        for (int corner = 0; corner < 4; corner++) {
            float radius = merged[corner] ? joinRadius : tail[corner] ? tailRadius : outerRadius;
            radii[corner * 2] = radius;
            radii[corner * 2 + 1] = radius;
        }
        return radii;
    }

    /** True only for an own, live, non-pulsing bubble that renders the outgoing gradient. */
    public static boolean usesOutgoingGradient(
            boolean mine, DeliveryStatus status, boolean pulsing, boolean tombstone) {
        return mine && status != DeliveryStatus.FAILED && !pulsing && !tombstone;
    }

    /** True only for a peer, live, non-pulsing bubble that carries the subtle incoming outline. */
    public static boolean usesIncomingOutline(
            boolean mine, DeliveryStatus status, boolean pulsing, boolean tombstone) {
        return !mine && status != DeliveryStatus.FAILED && !pulsing && !tombstone;
    }

    /** Failed bubbles get an error-tinted ring; pulsing and tombstones keep their own chrome. */
    public static boolean usesErrorOutline(DeliveryStatus status, boolean pulsing, boolean tombstone) {
        return status == DeliveryStatus.FAILED && !pulsing && !tombstone;
    }

    /**
     * Messenger-style identity: the sender avatar rides at the bottom of the
     * last (or only) bubble in a sender run; earlier bubbles stay hidden.
     */
    public static boolean showsSenderAvatar(MessageGroupPosition position) {
        return position == MessageGroupPosition.LAST || position == MessageGroupPosition.SINGLE;
    }

    public static boolean isSeenReceiptVisible(
            boolean isGroup,
            boolean mine,
            Long messageSeq,
            long peerReadSeq,
            boolean showSeen
    ) {
        return showSeen && !isGroup && mine && messageSeq != null && messageSeq > 0 && messageSeq <= peerReadSeq;
    }

    public static boolean isSeenReceiptVisible(
            boolean isGroup,
            boolean mine,
            Long messageSeq,
            long peerReadSeq
    ) {
        return isSeenReceiptVisible(isGroup, mine, messageSeq, peerReadSeq, true);
    }

    public static boolean isDeliveredReceiptVisible(
            boolean isGroup,
            boolean mine,
            Long messageSeq,
            long peerDeliveredSeq
    ) {
        return !isGroup && mine && messageSeq != null && messageSeq > 0 && messageSeq <= peerDeliveredSeq;
    }

    /**
     * Resolves the message a restored action sheet binds to. The retained
     * ViewModel list leads: a child sheet recreated with its host resolves
     * before the view lifecycle republishes the rendered mirror, which is
     * still the initial empty state then. The rendered list is the fallback
     * for when no ViewModel value exists yet.
     */
    @Nullable
    public static ChatMessage findActionMessage(
            @Nullable List<ChatMessage> retainedMessages,
            @NonNull List<ChatMessage> renderedMessages,
            @NonNull String messageId) {
        List<ChatMessage> source = retainedMessages != null ? retainedMessages : renderedMessages;
        for (ChatMessage message : source) {
            if (messageId.equals(message.getId())) {
                return message;
            }
        }
        return null;
    }

    public static int findMessageReversedIndex(List<ChatMessage> messages, String targetId) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getId().equals(targetId)) {
                return messages.size() - 1 - i;
            }
        }
        return -1;
    }
}
