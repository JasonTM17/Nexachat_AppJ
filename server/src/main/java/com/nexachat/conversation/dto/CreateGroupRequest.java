package com.nexachat.conversation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * POST /conversations/group body (plan §10.2). {@code memberIds} lists OTHER
 * members — the creator is added implicitly as ADMIN. The service dedupes the
 * list, silently drops the creator's own id if present and filters blocked
 * users, then requires at least two remaining members (a GROUP needs ≥ 3 people).
 */
public record CreateGroupRequest(
        @NotBlank @Size(max = 80) String title,
        @NotEmpty @Size(min = 2, max = 200, message = "Group needs at least two other members") List<@NotNull UUID> memberIds
) {
}
