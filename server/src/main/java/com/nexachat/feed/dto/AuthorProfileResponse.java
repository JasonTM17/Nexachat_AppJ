package com.nexachat.feed.dto;

import java.util.UUID;

/** Public feed profile for an author visible to the caller. */
public record AuthorProfileResponse(
        UUID userId,
        String displayName,
        String avatarUrl,
        String bio,
        long postCount,
        long followerCount,
        long followingCount,
        boolean following,
        boolean followedBy,
        String friendshipStatus,
        String coverUrl
) {
    public AuthorProfileResponse(
            UUID userId,
            String displayName,
            String avatarUrl,
            String bio,
            long postCount) {
        this(userId, displayName, avatarUrl, bio, postCount, 0L, 0L, false, false, "NONE", null);
    }
}
