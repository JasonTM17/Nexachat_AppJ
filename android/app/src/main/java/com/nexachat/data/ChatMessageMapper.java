package com.nexachat.data;

import androidx.annotation.Nullable;
import com.nexachat.core.database.MessageEntity;
import com.nexachat.core.database.MessageReactionEntity;
import com.nexachat.core.database.OutboxEntity;
import com.nexachat.core.database.OutboxState;
import com.nexachat.core.database.PinnedMessageEntity;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.squareup.moshi.JsonAdapter;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Projects stored messages, outbox entries and pins into the same chat UI model. */
final class ChatMessageMapper {
    private final JsonAdapter<List<AttachmentDto>> attachmentsAdapter;
    private final StagedUploadMetadata uploadMetadata;
    private final LongSupplier now;

    ChatMessageMapper(JsonAdapter<List<AttachmentDto>> attachmentsAdapter,
                      StagedUploadMetadata uploadMetadata, LongSupplier now) {
        this.attachmentsAdapter = attachmentsAdapter;
        this.uploadMetadata = uploadMetadata;
        this.now = now;
    }

    /** Builds the render model from a persisted message and its reaction rows. */
    ChatMessage toChatMessage(MessageEntity row, @Nullable String myId, List<ReactionChip> reactions) {
        // An expired row that the server sweep has not tombstoned yet renders as
        // a tombstone locally so its content cannot linger on screen.
        boolean expired = row.getDeletedAtEpochMs() == null
                && row.isExpired(now.getAsLong());
        Long deletedAt = row.getDeletedAtEpochMs() != null
                ? row.getDeletedAtEpochMs() : expired ? row.getExpiresAtEpochMs() : null;
        return new ChatMessage(row.getId(), row.getConversationId(), row.getSeq(), row.getSenderId(),
                row.getSenderDisplayName(), row.getType(), expired ? "" : row.getContent(),
                row.getReplyToId(), row.getReplyToSenderName(), row.getReplyToSnippet(),
                row.getCreatedAt(), row.getClientMessageId(), DeliveryStatus.SENT,
                Objects.equals(row.getSenderId(), myId),
                expired ? Collections.emptyList() : attachments(row.getAttachmentsJson()),
                expired ? Collections.emptyList() : reactions, row.getEditedAtEpochMs(),
                deletedAt, MessageMentionCodec.decode(row.getMentionsJson()),
                row.isMentionAll(), row.isEncrypted(), row.isDecryptFailed(),
                row.isReplyToEncrypted(), false, row.getExpiresAtEpochMs());
    }

    ChatMessage toChatMessage(OutboxEntity row) {
        boolean pausedRefusal = OutboxState.FAILED_PAUSED.equals(row.getState());
        boolean awaitingUpload = OutboxState.WAITING_UPLOAD.equals(row.getState())
                || OutboxState.FAILED_UPLOAD.equals(row.getState());
        return new ChatMessage(row.getClientMessageId(), row.getConversationId(), null, "", null,
                awaitingUpload ? MessageDto.TYPE_TEXT : row.getType(), row.getContent(), row.getReplyToId(),
                null, null, row.getCreatedAt(),
                row.getClientMessageId(), pausedRefusal || OutboxState.FAILED.equals(row.getState())
                        || OutboxState.FAILED_UPLOAD.equals(row.getState())
                        || OutboxState.FAILED_UPLOAD_SEND.equals(row.getState())
                        ? DeliveryStatus.FAILED : DeliveryStatus.SENDING,
                true, awaitingUpload ? Collections.emptyList() : attachments(row.getAttachmentsJson()),
                Collections.emptyList(), null, null,
                MessageMentionCodec.decode(row.getMentionsJson()), row.isMentionAll(),
                false, false, false, pausedRefusal, null, uploadMetadata.rejectionOf(row));
    }

    ChatMessage pinStub(PinnedMessageEntity pin) {
        return new ChatMessage(pin.getMessageId(), pin.getConversationId(), null, "", null,
                MessageDto.TYPE_TEXT, null, null, null, null, pin.getPinnedAt(), null,
                DeliveryStatus.SENT, false, Collections.emptyList(), Collections.emptyList(), null, null);
    }

    /** Parses attachmentsJson; missing, blank, or malformed data becomes an empty list. */
    List<AttachmentDto> attachments(@Nullable String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            List<AttachmentDto> parsed = attachmentsAdapter.fromJson(json);
            return parsed == null ? Collections.emptyList() : parsed;
        } catch (IOException | RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    ReactionChip toChip(MessageReactionEntity row) {
        return new ReactionChip(row.getEmoji(), row.getCount(), row.getReactedByMe());
    }
}
