package com.nexachat.feature.chat.adapter;

import androidx.annotation.Nullable;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.feature.chat.model.SharedContent;
import java.util.List;
import java.util.Objects;
/**
 * Partial rebind payloads for chat rows. List diffing and adapter-level state
 * changes emit these so only the affected row section is rebound; any change
 * that does not fit one category returns {@code null} and falls back to a full
 * bind in {@link MessageListAdapter}.
 */
enum MessageRowPayload {
    /** Translation block visibility/content changed (setTranslations). */
    TRANSLATION,
    /** Reaction chips changed. */
    REACTIONS,
    /** Starred/pinned, seen/delivered receipt, shared timestamp or meta pill state changed. */
    META,
    /** Status, retry/paused state, pulsing or attachment rejection changed. */
    STATUS,
    /** Plain text content / edited label / mention metadata changed. */
    EDITED,
    /** Message became a tombstone. */
    DELETED,
    /** Sender identity, group membership or peer seen profile changed. */
    SENDER,
    /** Outgoing chat colour changed. */
    COLORS,
    /** Current user id changed (mention highlights only). */
    MENTIONS,
    /** E2EE state changed for a location card. */
    LOCATION_PRIVACY;

    @Nullable
    static MessageRowPayload classify(@Nullable MessageListItem oldItem,
            @Nullable MessageListItem newItem) {
        if (oldItem == null || newItem == null) return null;
        if (oldItem.getKind() != MessageListItem.Kind.MESSAGE
                || newItem.getKind() != MessageListItem.Kind.MESSAGE) {
            return null;
        }
        ChatMessage oldMessage = oldItem.getMessage();
        ChatMessage newMessage = newItem.getMessage();
        if (oldMessage == null || newMessage == null) return null;

        boolean oldDeleted = oldMessage.isDeleted();
        boolean newDeleted = newMessage.isDeleted();
        if (oldDeleted || newDeleted) {
            return classifyDeletion(oldItem, newItem, oldMessage, newMessage, oldDeleted, newDeleted);
        }

        boolean layoutChanged = oldMessage.getMine() != newMessage.getMine()
                || oldMessage.getCreatedAtEpochMs() != newMessage.getCreatedAtEpochMs()
                || !Objects.equals(oldMessage.getClientMessageId(), newMessage.getClientMessageId())
                || !Objects.equals(oldMessage.getReplyToId(), newMessage.getReplyToId())
                || !Objects.equals(oldMessage.getReplyToSnippet(), newMessage.getReplyToSnippet())
                || !Objects.equals(oldMessage.getReplyToSenderName(), newMessage.getReplyToSenderName())
                || oldMessage.isReplyToEncrypted() != newMessage.isReplyToEncrypted()
                || !Objects.equals(oldMessage.getAttachments(), newMessage.getAttachments())
                || oldMessage.isEncrypted() != newMessage.isEncrypted()
                || !Objects.equals(oldMessage.getExpiresAtEpochMs(), newMessage.getExpiresAtEpochMs());
        if (layoutChanged) return null;

        boolean contentChanged = !Objects.equals(oldMessage.getContent(), newMessage.getContent())
                || !Objects.equals(oldMessage.getType(), newMessage.getType())
                || !Objects.equals(oldMessage.getEditedAtEpochMs(), newMessage.getEditedAtEpochMs())
                || !Objects.equals(oldMessage.getMentions(), newMessage.getMentions())
                || oldMessage.isMentionAll() != newMessage.isMentionAll()
                || oldMessage.isDecryptFailed() != newMessage.isDecryptFailed();
        boolean reactionsChanged = !reactionsEqual(oldMessage.getReactions(), newMessage.getReactions());
        boolean statusChanged = oldMessage.getStatus() != newMessage.getStatus()
                || oldMessage.isPausedRefusal() != newMessage.isPausedRefusal()
                || oldMessage.getAttachmentRejection() != newMessage.getAttachmentRejection()
                || oldItem.isPulsing() != newItem.isPulsing();
        boolean metaChanged = oldItem.isSeenReceipt() != newItem.isSeenReceipt()
                || oldItem.isDeliveredReceipt() != newItem.isDeliveredReceipt()
                || oldItem.isStarred() != newItem.isStarred()
                || oldItem.sharesNextTimestamp() != newItem.sharesNextTimestamp()
                || !Objects.equals(oldItem.getReceiptSummary(), newItem.getReceiptSummary());
        boolean senderChanged = oldItem.getGroupPosition() != newItem.getGroupPosition()
                || oldItem.shouldShowSenderName() != newItem.shouldShowSenderName()
                || !Objects.equals(oldMessage.getSenderId(), newMessage.getSenderId())
                || !Objects.equals(oldMessage.getSenderDisplayName(), newMessage.getSenderDisplayName());

        if (contentChanged) {
            if (reactionsChanged || statusChanged || metaChanged || senderChanged) return null;
            return editableText(oldMessage) && editableText(newMessage) ? EDITED : null;
        }
        if (reactionsChanged) {
            if (statusChanged || metaChanged || senderChanged) return null;
            return REACTIONS;
        }
        if (statusChanged) {
            // Status rebind also refreshes meta flags; sender identity changes are separate.
            return senderChanged ? null : STATUS;
        }
        if (metaChanged) {
            return senderChanged ? null : META;
        }
        if (senderChanged) {
            return SENDER;
        }
        return null;
    }

    @Nullable
    private static MessageRowPayload classifyDeletion(
            MessageListItem oldItem,
            MessageListItem newItem,
            ChatMessage oldMessage,
            ChatMessage newMessage,
            boolean oldDeleted,
            boolean newDeleted) {
        if (oldDeleted || !newDeleted) return null;
        if (MessageViewTypeMapper.isSystemMessage(oldMessage)
                || MessageViewTypeMapper.isSystemMessage(newMessage)) {
            return null;
        }
        // A newly tombstoned row keeps sender/group metadata; the partial
        // rebind clears content, media, quotes, reactions and gestures.
        if (oldMessage.getMine() != newMessage.getMine()
                || oldMessage.getCreatedAtEpochMs() != newMessage.getCreatedAtEpochMs()
                || !Objects.equals(oldMessage.getSenderId(), newMessage.getSenderId())
                || !Objects.equals(oldMessage.getSenderDisplayName(), newMessage.getSenderDisplayName())
                || oldItem.getGroupPosition() != newItem.getGroupPosition()
                || oldItem.shouldShowSenderName() != newItem.shouldShowSenderName()
                || oldMessage.isEncrypted() != newMessage.isEncrypted()
                || oldMessage.isDecryptFailed() != newMessage.isDecryptFailed()
                || !Objects.equals(oldMessage.getReplyToId(), newMessage.getReplyToId())
                || !Objects.equals(oldMessage.getReplyToSnippet(), newMessage.getReplyToSnippet())
                || !Objects.equals(oldMessage.getReplyToSenderName(), newMessage.getReplyToSenderName())
                || oldMessage.isReplyToEncrypted() != newMessage.isReplyToEncrypted()) {
            return null;
        }
        return DELETED;
    }

    /** True for a plain or short-video-link TEXT row that the edited partial can rebind. */
    static boolean editableText(@Nullable ChatMessage message) {
        if (message == null || message.isDeleted() || message.isDecryptFailed()) return false;
        if (!MessageDto.TYPE_TEXT.equalsIgnoreCase(message.getType())) return false;
        if (MessageViewTypeMapper.isSystemMessage(message)) return false;
        String content = message.getContent();
        if (content == null) return false;
        if (SharedContent.parse(content) != null) return false;
        return !content.startsWith("CALL|");
    }

    private static boolean reactionsEqual(
            @Nullable List<com.nexachat.data.support.ReactionChip> left,
            @Nullable List<com.nexachat.data.support.ReactionChip> right) {
        if (left == right) return true;
        if (left == null || right == null || left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            com.nexachat.data.support.ReactionChip a = left.get(i);
            com.nexachat.data.support.ReactionChip b = right.get(i);
            if (!Objects.equals(a.getEmoji(), b.getEmoji())
                    || a.getCount() != b.getCount()
                    || a.getReactedByMe() != b.getReactedByMe()) {
                return false;
            }
        }
        return true;
    }
}
