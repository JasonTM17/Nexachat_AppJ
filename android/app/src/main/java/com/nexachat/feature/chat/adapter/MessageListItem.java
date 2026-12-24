package com.nexachat.feature.chat.adapter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.feature.chat.model.ReceiptSummary;
import java.util.Objects;
/**
 * RecyclerView row model for {@link MessageListAdapter} (message bubble or date pill).
 */
public final class MessageListItem {

    public enum Kind {
        DATE_SEPARATOR,
        UNREAD_DIVIDER,
        MESSAGE
    }

    @NonNull
    private final Kind kind;
    @NonNull
    private final String stableId;
    @Nullable
    private final String dateSeparatorLabel;
    private final int unreadDividerCount;
    @Nullable
    private final ChatMessage message;
    @Nullable
    private final MessageGroupPosition groupPosition;
    private final boolean showSenderName;
    private final boolean seenReceipt;
    private final boolean deliveredReceipt;
    private final boolean pulsing;
    private final boolean starred;
    private final boolean sharedTimestamp;
    @Nullable
    private final ReceiptSummary receiptSummary;

    private MessageListItem(
            @NonNull Kind kind,
            @NonNull String stableId,
            @Nullable String dateSeparatorLabel,
            int unreadDividerCount,
            @Nullable ChatMessage message,
            @Nullable MessageGroupPosition groupPosition,
            boolean showSenderName,
            boolean seenReceipt,
            boolean deliveredReceipt,
            boolean pulsing,
            boolean starred,
            boolean sharedTimestamp,
            @Nullable ReceiptSummary receiptSummary
    ) {
        this.kind = kind;
        this.stableId = stableId;
        this.dateSeparatorLabel = dateSeparatorLabel;
        this.unreadDividerCount = unreadDividerCount;
        this.message = message;
        this.groupPosition = groupPosition;
        this.showSenderName = showSenderName;
        this.seenReceipt = seenReceipt;
        this.deliveredReceipt = deliveredReceipt;
        this.pulsing = pulsing;
        this.starred = starred;
        this.sharedTimestamp = sharedTimestamp;
        this.receiptSummary = receiptSummary;
    }

    public static MessageListItem dateSeparator(@NonNull String label, long epochMs) {
        String id = "date-" + epochMs;
        return new MessageListItem(
                Kind.DATE_SEPARATOR,
                id,
                label,
                0,
                null,
                null,
                false,
                false,
                false,
                false,
                false,
                false,
                null
        );
    }

    public static MessageListItem unreadDivider(int unreadCount) {
        return new MessageListItem(
                Kind.UNREAD_DIVIDER,
                "unread-divider",
                null,
                unreadCount,
                null,
                null,
                false,
                false,
                false,
                false,
                false,
                false,
                null
        );
    }

    public static MessageListItem message(
            @NonNull ChatMessage message,
            @NonNull MessageGroupPosition groupPosition,
            boolean showSenderName,
            boolean seenReceipt,
            boolean deliveredReceipt,
            boolean pulsing
    ) {
        return message(message, groupPosition, showSenderName, seenReceipt, deliveredReceipt, pulsing, false);
    }

    public static MessageListItem message(
            @NonNull ChatMessage message,
            @NonNull MessageGroupPosition groupPosition,
            boolean showSenderName,
            boolean seenReceipt,
            boolean deliveredReceipt,
            boolean pulsing,
            boolean starred
    ) {
        return message(message, groupPosition, showSenderName, seenReceipt, deliveredReceipt,
                pulsing, starred, false);
    }

    static MessageListItem message(
            @NonNull ChatMessage message,
            @NonNull MessageGroupPosition groupPosition,
            boolean showSenderName,
            boolean seenReceipt,
            boolean deliveredReceipt,
            boolean pulsing,
            boolean starred,
            boolean sharedTimestamp
    ) {
        return message(message, groupPosition, showSenderName, seenReceipt, deliveredReceipt,
                pulsing, starred, sharedTimestamp, null);
    }

    static MessageListItem message(
            @NonNull ChatMessage message,
            @NonNull MessageGroupPosition groupPosition,
            boolean showSenderName,
            boolean seenReceipt,
            boolean deliveredReceipt,
            boolean pulsing,
            boolean starred,
            boolean sharedTimestamp,
            @Nullable ReceiptSummary receiptSummary
    ) {
        return new MessageListItem(
                Kind.MESSAGE,
                message.getId(),
                null,
                0,
                message,
                groupPosition,
                showSenderName,
                seenReceipt,
                deliveredReceipt,
                pulsing,
                starred,
                sharedTimestamp,
                receiptSummary
        );
    }

    public static MessageListItem message(
            @NonNull ChatMessage message,
            @NonNull MessageGroupPosition groupPosition,
            boolean showSenderName,
            boolean seenReceipt,
            boolean pulsing
    ) {
        return message(message, groupPosition, showSenderName, seenReceipt, false, pulsing);
    }

    @NonNull
    public Kind getKind() {
        return kind;
    }

    @NonNull
    public String getStableId() {
        return stableId;
    }

    @Nullable
    public String getDateSeparatorLabel() {
        return dateSeparatorLabel;
    }

    public int getUnreadDividerCount() {
        return unreadDividerCount;
    }

    @Nullable
    public ChatMessage getMessage() {
        return message;
    }

    @Nullable
    public MessageGroupPosition getGroupPosition() {
        return groupPosition;
    }

    public boolean shouldShowSenderName() {
        return showSenderName;
    }

    public boolean isSeenReceipt() {
        return seenReceipt;
    }

    public boolean isDeliveredReceipt() {
        return deliveredReceipt;
    }

    public boolean isPulsing() {
        return pulsing;
    }

    public boolean sharesNextTimestamp() {
        return sharedTimestamp;
    }

    public boolean isStarred() {
        return starred;
    }

    /** Group read-receipt roster for the latest eligible own group message, else null. */
    @Nullable
    public ReceiptSummary getReceiptSummary() {
        return receiptSummary;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof MessageListItem item)) {
            return false;
        }
        return kind == item.kind
                && stableId.equals(item.stableId)
                && Objects.equals(dateSeparatorLabel, item.dateSeparatorLabel)
                && unreadDividerCount == item.unreadDividerCount
                && Objects.equals(message, item.message)
                && groupPosition == item.groupPosition
                && showSenderName == item.showSenderName
                && seenReceipt == item.seenReceipt
                && deliveredReceipt == item.deliveredReceipt
                && pulsing == item.pulsing
                && starred == item.starred
                && sharedTimestamp == item.sharedTimestamp
                && Objects.equals(receiptSummary, item.receiptSummary);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                kind,
                stableId,
                dateSeparatorLabel,
                unreadDividerCount,
                message,
                groupPosition,
                showSenderName,
                seenReceipt,
                deliveredReceipt,
                pulsing,
                starred,
                sharedTimestamp,
                receiptSummary
        );
    }
}
