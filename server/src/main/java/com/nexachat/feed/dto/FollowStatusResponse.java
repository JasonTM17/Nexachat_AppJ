package com.nexachat.feed.dto;

/** Result of following or unfollowing an author. */
public record FollowStatusResponse(
        boolean following,
        long followerCount,
        long followingCount
) {
}
