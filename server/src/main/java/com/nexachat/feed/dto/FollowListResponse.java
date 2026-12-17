package com.nexachat.feed.dto;

import java.util.List;
import java.util.UUID;

/** Keyset-paged list of followers or accounts followed by an author. */
public record FollowListResponse(
        List<Person> items,
        String nextCursor
) {
    public record Person(
            UUID userId,
            String displayName,
            String avatarUrl,
            String bio,
            boolean following
    ) {
    }
}
