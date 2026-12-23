package com.nexachat.data;

import androidx.annotation.Nullable;
import com.nexachat.core.database.OutboxEntity;
import com.nexachat.core.database.OutboxState;
import com.squareup.moshi.JsonAdapter;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Codec for the rejection reason stored alongside staged attachment fields. */
final class StagedUploadMetadata {
    private static final String STAGED_ATTACHMENT_REJECTION = "uploadRejection";
    private final JsonAdapter<Object> anyAdapter;

    StagedUploadMetadata(JsonAdapter<Object> anyAdapter) {
        this.anyAdapter = anyAdapter;
    }

    String withRejection(Map<?, ?> fields, ChatMessage.AttachmentRejection rejection) {
        // Awaiting uploads carry a metadata object. Preserve its kind and existing fields.
        Map<Object, Object> metadata = new LinkedHashMap<>(fields);
        metadata.put(STAGED_ATTACHMENT_REJECTION, rejection.name());
        return anyAdapter.toJson(metadata);
    }

    @Nullable
    ChatMessage.AttachmentRejection rejectionOf(OutboxEntity row) {
        if (!OutboxState.FAILED_UPLOAD.equals(row.getState())) return null;
        try {
            Object data = anyAdapter.fromJson(row.getAttachmentsJson());
            return data instanceof Map<?, ?> fields
                    ? attachmentRejection(fields.get(STAGED_ATTACHMENT_REJECTION)) : null;
        } catch (IOException | com.squareup.moshi.JsonDataException invalid) {
            return null;
        }
    }

    @Nullable
    static ChatMessage.AttachmentRejection attachmentRejection(@Nullable Object code) {
        if (!(code instanceof String value)) return null;
        return switch (value) {
            case "FILE_TOO_LARGE" -> ChatMessage.AttachmentRejection.FILE_TOO_LARGE;
            case AttachmentRepository.ERROR_MIME_NOT_ALLOWED -> ChatMessage.AttachmentRejection.MIME_NOT_ALLOWED;
            default -> null;
        };
    }
}
