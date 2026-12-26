package com.nexachat.message.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sidecar projections for one page of messages: attachments, reactions, mentions
 * and encryption rows loaded together. Read-only page hydration uses this to
 * avoid one round trip per sidecar table.
 */
public record MessageSidecarSnapshot(
        Map<UUID, List<AttachmentRow>> attachmentsByMessage,
        List<ReactionRow> reactions,
        Map<UUID, List<MessageMentionResponse>> mentionsByMessage,
        Map<UUID, MessageE2eeRow> e2eeByMessage
) {

    public static final MessageSidecarSnapshot EMPTY = new MessageSidecarSnapshot(
            Map.of(), List.of(), Map.of(), Map.of());

    /** Flat attachment projection; the assembler resolves the URL from {@code storageKey}. */
    public record AttachmentRow(
            UUID messageId,
            UUID id,
            String storageKey,
            String originalName,
            String mimeType,
            long sizeBytes,
            Integer width,
            Integer height,
            Integer durationMs,
            String blurHash
    ) {
    }
}
