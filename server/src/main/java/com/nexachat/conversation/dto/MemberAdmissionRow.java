package com.nexachat.conversation.dto;

import java.time.Instant;
import java.util.UUID;

/** Batch admission projection for STOMP outbound fan-out filtering. */
public record MemberAdmissionRow(UUID userId, Instant joinedAt) {
}
