package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import java.util.Objects;

/** One public person row from the friendships overview; never carries phone or email. */
public final class FriendPersonDto {
    @Nullable private String userId;
    @Nullable private String displayName;
    @Nullable private String avatarUrl;

    public FriendPersonDto() { }

    public FriendPersonDto(
            @Nullable String userId,
            @Nullable String displayName,
            @Nullable String avatarUrl) {
        this.userId = userId;
        this.displayName = displayName;
        this.avatarUrl = avatarUrl;
    }

    @Nullable public String getUserId() {
        return userId;
    }

    @Nullable public String getDisplayName() {
        return displayName;
    }

    @Nullable public String getAvatarUrl() {
        return avatarUrl;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof FriendPersonDto that)) {
            return false;
        }
        return Objects.equals(userId, that.userId)
                && Objects.equals(displayName, that.displayName)
                && Objects.equals(avatarUrl, that.avatarUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, displayName, avatarUrl);
    }
}
