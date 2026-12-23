package com.nexachat.admin.dto;

import java.util.UUID;

/** Response payload for {@code GET /api/v1/admin/me}. */
public record AdminMeResponse(UUID userId, String role, String displayName) {
}
