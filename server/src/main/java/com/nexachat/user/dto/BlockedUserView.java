package com.nexachat.user.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of {@code GET /api/v1/users/blocked}: the blocked user's public
 * profile fields plus when the block started. Deliberately no {@code phone}:
 * the blocked-list screen must not be a phone lookup oracle.
 */
public record BlockedUserView(UUID userId, String displayName,
                              String avatarUrl, Instant blockedAt) {
}
