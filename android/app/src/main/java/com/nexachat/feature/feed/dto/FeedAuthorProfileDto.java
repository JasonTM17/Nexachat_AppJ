package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;

/** Public feed profile for an author visible to the caller. */
public final class FeedAuthorProfileDto {
    @Nullable private final String userId;
    @Nullable private final String displayName;
    @Nullable private final String avatarUrl;
    /** Public profile text (V57); null = unset. */
    @Nullable private String bio;
    @Nullable private String coverUrl;
    /** Pairwise friendship for the caller (V68); null on older payloads. */
    @Nullable private String friendshipStatus;

    @Nullable public String getCoverUrl() {
        return coverUrl == null || coverUrl.isBlank() ? null : coverUrl;
    }
    @Nullable private final Long postCount;

    public FeedAuthorProfileDto() {
        this(null, null, null, null);
    }

    public FeedAuthorProfileDto(
            @Nullable String userId,
            @Nullable String displayName,
            @Nullable String avatarUrl,
            @Nullable Long postCount) {
        this.userId = userId;
        this.displayName = displayName;
        this.avatarUrl = avatarUrl;
        this.postCount = postCount;
    }

    @Nullable public String getUserId() { return userId; }

    @Nullable public String getDisplayName() { return displayName; }

    @Nullable public String getAvatarUrl() { return avatarUrl; }

    /** Public profile text; null = unset. */
    @Nullable public String getBio() { return bio == null || bio.isBlank() ? null : bio; }

    public void setBio(@Nullable String nextBio) { this.bio = nextBio; }

    /** One of NONE, OUTGOING_PENDING, INCOMING_PENDING, FRIENDS, SELF; null when absent. */
    @Nullable public String getFriendshipStatus() {
        return friendshipStatus == null || friendshipStatus.isBlank() ? null : friendshipStatus;
    }

    public long resolvedPostCount() { return postCount == null ? 0L : Math.max(0L, postCount); }
}
