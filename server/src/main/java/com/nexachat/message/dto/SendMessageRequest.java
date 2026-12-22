package com.nexachat.message.dto;

import com.nexachat.e2ee.dto.E2eeEnvelopeRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * Send payload shared by the two transports (plan §10.2 note: one
 * {@code MessageService.send()} enforces authZ + idempotency for both):
 * STOMP {@code /app/conversations/{id}/messages} and the REST fallback
 * {@code POST /conversations/{id}/messages}.
 *
 * <p>{@code clientMessageId} is the idempotency key (client-generated UUID);
 * {@code attachmentIds} references unbound uploads the caller created via
 * {@code POST /api/v1/attachments} — each id must exist, be owned by the
 * sender, and still be unbound; the send transaction claims them (phase-09,
 * max 10).
 * TEXT takes an empty/absent list; media types require at least one id whose
 * sniffed MIME matches the declared type.
 */
public record SendMessageRequest(
        @NotNull UUID clientMessageId,
        @NotNull String type,
        // Wire ceiling only: E2EE ciphertext may be up to 41,000 characters
        // (10,000-character plaintext after base64url/X25519/AES-GCM overhead).
        // MessageService enforces 10,000 for plaintext and 41,000 for
        // "E2EE_V1" or "E2EE_V2" content, so the larger bean-validation cap only lets the
        // service make that per-request distinction.
        @Size(max = 41_000) String content,
        UUID replyToId,
        List<UUID> attachmentIds,
        @Valid @Size(max = 20) List<MessageMentionRequest> mentions,
        Boolean mentionAll,
        String encryption,
        // Service enforces 2 * E2eeSettingsService.MAX_CONFIGURABLE_DEVICES
        // (40) and per-device/roster validity; keep the DTO ceiling in sync.
        @Valid @Size(max = 40) List<E2eeEnvelopeRequest> e2eeEnvelopes
) {

    public SendMessageRequest(UUID clientMessageId, String type, String content,
                              UUID replyToId, List<UUID> attachmentIds) {
        this(clientMessageId, type, content, replyToId, attachmentIds, null, null, null, null);
    }

    public SendMessageRequest(UUID clientMessageId, String type, String content,
                              UUID replyToId, List<UUID> attachmentIds,
                              List<MessageMentionRequest> mentions, Boolean mentionAll) {
        this(clientMessageId, type, content, replyToId, attachmentIds, mentions, mentionAll, null, null);
    }
}
