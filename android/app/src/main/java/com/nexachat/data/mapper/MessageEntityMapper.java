package com.nexachat.data.mapper;

import androidx.annotation.Nullable;
import com.nexachat.core.crypto.E2eeMessageMapping;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.squareup.moshi.JsonAdapter;
import java.util.List;
import java.util.Optional;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.support.TimeAndJwt;
/** Converts wire messages to Room rows and retains metadata on edits and tombstones. */
public final class MessageEntityMapper {
    private final JsonAdapter<List<AttachmentDto>> attachmentsAdapter;
    @Nullable private final E2eeSession e2eeSession;

    public MessageEntityMapper(JsonAdapter<List<AttachmentDto>> attachmentsAdapter,
            @Nullable E2eeSession e2eeSession) {
        this.attachmentsAdapter = attachmentsAdapter;
        this.e2eeSession = e2eeSession;
    }

    @Nullable
    public MessageEntity toEntity(MessageDto dto, @Nullable String fallbackConversationId) {
        String conversationId = firstNonNull(dto.getConversationId(), fallbackConversationId);
        if (conversationId == null) return null;
        boolean deleted = dto.getDeletedAt() != null && !dto.getDeletedAt().isBlank();
        String attachmentsJson = null;
        if (!deleted && !dto.getAttachments().isEmpty()) {
            try { attachmentsJson = attachmentsAdapter.toJson(dto.getAttachments()); }
            catch (RuntimeException ignored) { attachmentsJson = null; }
        }
        E2eeMessageMapping.Resolved resolved = deleted
                ? new E2eeMessageMapping.Resolved("", false, false)
                : E2eeMessageMapping.resolve(dto, conversationId, null, e2eeSession);
        boolean replyToEncrypted = E2eeMessageMapping.replyTargetEncrypted(dto.getReplyTo());
        return new MessageEntity(dto.getId(), conversationId, dto.getSeq() == null ? 0L : dto.getSeq(),
                Optional.ofNullable(dto.getResolvedSenderId()).orElse(""), dto.getResolvedSenderName(),
                dto.getResolvedType(), deleted ? "" : resolved.content(), dto.getClientMessageId(),
                dto.getResolvedReplyToId(), dto.getReplyTo() == null ? null : dto.getReplyTo().getResolvedSenderName(),
                dto.getReplyTo() == null || replyToEncrypted ? null : dto.getReplyTo().getResolvedSnippet(),
                TimeAndJwt.isoToEpochMs(dto.getCreatedAt()), attachmentsJson,
                TimeAndJwt.isoToEpochMsOrNull(dto.getEditedAt()), TimeAndJwt.isoToEpochMsOrNull(dto.getDeletedAt()),
                deleted ? "[]" : MessageMentionCodec.encode(dto.getMentions()),
                !deleted && dto.isMentionAll(),
                dto.getChangeVersion() == null ? 0 : dto.getChangeVersion(),
                dto.getGeneration() == null ? 0 : dto.getGeneration(),
                resolved.encrypted(), resolved.decryptFailed(), replyToEncrypted,
                TimeAndJwt.isoToEpochMsOrNull(dto.getExpiresAt()));
    }

    /**
     * Converts a REST or realtime summary to a Room row. Explicit reactedByMe
     * wins; otherwise userIds is used when the current user id is known.
     */
    @Nullable
    public static MessageReactionEntity toReactionEntity(ReactionSummaryDto summary, String messageId,
            String conversationId, @Nullable String myId) {
        String emoji = summary.getEmoji();
        if (emoji == null || emoji.isBlank()) return null;
        Integer count = summary.getCount();
        Boolean reactedByMe = summary.getReactedByMe();
        if (reactedByMe == null) reactedByMe = summary.getByMe();
        if (reactedByMe == null) reactedByMe = myId != null && summary.getUserIds().contains(myId);
        return new MessageReactionEntity(messageId, conversationId, emoji,
                Math.max(0, count == null ? summary.getUserIds().size() : count), reactedByMe);
    }

    public static boolean hasSyncVersion(MessageDto dto) {
        return dto.getChangeVersion() != null || dto.getGeneration() != null;
    }

    public static String firstNonNull(@Nullable String first, @Nullable String second) {
        return first != null ? first : second;
    }

    public static MessageEntity copyMessage(MessageEntity source, @Nullable String content,
            @Nullable String attachmentsJson, @Nullable Long editedAtEpochMs,
            @Nullable Long deletedAtEpochMs, @Nullable String replyToSnippet) {
        return copyMessage(source, content, attachmentsJson, editedAtEpochMs, deletedAtEpochMs,
                replyToSnippet, deletedAtEpochMs == null ? source.getMentionsJson() : "[]",
                deletedAtEpochMs == null && source.isMentionAll());
    }

    public static MessageEntity copyMessage(MessageEntity source, @Nullable String content,
            @Nullable String attachmentsJson, @Nullable Long editedAtEpochMs,
            @Nullable Long deletedAtEpochMs, @Nullable String replyToSnippet,
            String mentionsJson, boolean mentionAll) {
        return new MessageEntity(source.getId(), source.getConversationId(), source.getSeq(),
                source.getSenderId(), source.getSenderDisplayName(), source.getType(), content,
                source.getClientMessageId(), source.getReplyToId(), source.getReplyToSenderName(),
                replyToSnippet, source.getCreatedAt(), attachmentsJson, editedAtEpochMs, deletedAtEpochMs,
                mentionsJson, mentionAll, source.getChangeVersion(), source.getGeneration(),
                source.isEncrypted(), source.isDecryptFailed(), source.isReplyToEncrypted(),
                source.getExpiresAtEpochMs());
    }
}
