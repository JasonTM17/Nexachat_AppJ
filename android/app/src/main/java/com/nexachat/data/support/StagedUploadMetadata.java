package com.nexachat.data.support;

import androidx.annotation.Nullable;
import com.nexachat.core.database.entity.OutboxEntity;
import com.nexachat.core.database.support.OutboxState;
import com.squareup.moshi.JsonAdapter;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import com.nexachat.data.repository.AttachmentRepository;
/** Codec for the rejection reason stored alongside staged attachment fields. */
public final class StagedUploadMetadata {
    private static final String STAGED_ATTACHMENT_REJECTION = "uploadRejection";
    private final JsonAdapter<Object> anyAdapter;

    public StagedUploadMetadata(JsonAdapter<Object> anyAdapter) {
        this.anyAdapter = anyAdapter;
    }

    public String withRejection(Map<?, ?> fields, ChatMessage.AttachmentRejection rejection) {
        // Awaiting uploads carry a metadata object. Preserve its kind and existing fields.
        Map<Object, Object> metadata = new LinkedHashMap<>(fields);
        metadata.put(STAGED_ATTACHMENT_REJECTION, rejection.name());
        return anyAdapter.toJson(metadata);
    }

    @Nullable
    public ChatMessage.AttachmentRejection rejectionOf(OutboxEntity row) {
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
    public static ChatMessage.AttachmentRejection attachmentRejection(@Nullable Object code) {
        if (!(code instanceof String value)) return null;
        return switch (value) {
            case "FILE_TOO_LARGE" -> ChatMessage.AttachmentRejection.FILE_TOO_LARGE;
            case AttachmentRepository.ERROR_MIME_NOT_ALLOWED -> ChatMessage.AttachmentRejection.MIME_NOT_ALLOWED;
            default -> null;
        };
    }
}
