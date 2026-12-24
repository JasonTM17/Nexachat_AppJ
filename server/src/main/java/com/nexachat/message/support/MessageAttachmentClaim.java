package com.nexachat.message.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageRepository;
/**
 * Attachment rows held by one send transaction. Lock before acquiring chat
 * locks, but check ownership and prior binding only after replay detection.
 */
public final class MessageAttachmentClaim {
    private static final int MAX_ATTACHMENTS_PER_MESSAGE = 10;

    private final Message.Type type;
    private final int requestedCount;
    private final List<MessageAttachment> rows;

    private MessageAttachmentClaim(Message.Type type, int requestedCount, List<MessageAttachment> rows) {
        this.type = type;
        this.requestedCount = requestedCount;
        this.rows = rows;
    }

    public static MessageAttachmentClaim lock(Message.Type type, List<UUID> requested,
                                       MessageAttachmentRepository attachments) {
        List<UUID> ids = distinctIds(requested);
        validateAttachmentContract(type, ids);
        List<MessageAttachment> rows = ids.isEmpty()
                ? List.of() : attachments.findAllByIdForUpdateOrderById(ids);
        return new MessageAttachmentClaim(type, ids.size(), rows);
    }

    private static List<UUID> distinctIds(List<UUID> attachmentIds) {
        if (attachmentIds == null) {
            return List.of();
        }
        return attachmentIds.stream().filter(Objects::nonNull).distinct().toList();
    }

    /**
     * Static type contract (phase-09): TEXT carries no attachments; every
     * media type (IMAGE/VIDEO/AUDIO/FILE) carries at least one — a media
     * message with nothing to render is a client bug, not a state the API
     * stores. The list is capped so one send cannot fan out into unbounded
     * bind work. Runs BEFORE the insert so bad payloads fail fast.
     */
    private static void validateAttachmentContract(Message.Type type, List<UUID> attachmentIds) {
        if (type == Message.Type.TEXT) {
            if (!attachmentIds.isEmpty()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "TEXT messages do not carry attachments");
            }
            return;
        }
        // The service rejects SYSTEM before claiming attachments.
        if (attachmentIds.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    type.name() + " messages require attachmentIds");
        }
        if (attachmentIds.size() > MAX_ATTACHMENTS_PER_MESSAGE) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Too many attachments (max " + MAX_ATTACHMENTS_PER_MESSAGE + ")");
        }
    }

    /**
     * A claimable row must exist, belong to the sender, and remain unbound;
     * the sniffed MIME must also match the declared message type. Runs after
     * the row lock and before INSERT, so invalid claims cannot consume seq.
     */
    public Validated validateFor(UUID senderId) {
        if (rows.size() != requestedCount) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND, "Attachment not found");
        }
        for (MessageAttachment attachment : rows) {
            if (!senderId.equals(attachment.getOwner().getId())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Attachment is owned by another user");
            }
            if (attachment.getMessage() != null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Attachment is already bound to a message");
            }
            if (!mimeMatchesType(type, attachment.getMimeType())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Attachment content does not match message type " + type.name());
            }
        }
        return new Validated(rows);
    }

    /** Only a validated claim can bind rows, and only for a newly inserted message. */
    public static final class Validated {
        private final List<MessageAttachment> rows;

        private Validated(List<MessageAttachment> rows) {
            this.rows = rows;
        }

        public void bindTo(UUID messageId, MessageRepository messages) {
            if (rows.isEmpty()) {
                return;
            }
            Message target = messages.getReferenceById(messageId);
            for (MessageAttachment attachment : rows) {
                attachment.bindTo(target);
            }
        }
    }

    /** IMAGE/VIDEO/AUDIO accept only their own sniffed family; FILE is the catch-all. */
    private static boolean mimeMatchesType(Message.Type type, String mimeType) {
        if (mimeType == null) {
            return false;
        }
        return switch (type) {
            case IMAGE -> mimeType.startsWith("image/");
            case VIDEO -> mimeType.startsWith("video/");
            case AUDIO -> mimeType.startsWith("audio/");
            default -> true; // FILE accepts any whitelisted sniff
        };
    }
}
