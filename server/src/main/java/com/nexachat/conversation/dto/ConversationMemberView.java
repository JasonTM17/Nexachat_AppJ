package com.nexachat.conversation.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.UUID;

/**
 * One member inside a conversation response: just what a chat list needs —
 * no per-member role/watermark exposure yet (group phase adds it if needed).
 *
 * <p>Deliberately no {@code phone}: membership is not consent to share a phone
 * number, and a group roster would otherwise be a phone directory.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConversationMemberView(
        UUID userId,
        String displayName,
        boolean deleted
) {
}
