package com.nexachat.conversation.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * POST /conversations/{id}/members body (plan §10.2) — ADMIN only. Adding is
 * idempotent: ids already in the group are skipped, not errors.
 */
public record AddMemberRequest(
        @NotEmpty @Size(min = 1, max = 50) List<UUID> userIds
) {
}
