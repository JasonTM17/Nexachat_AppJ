package com.nexachat.user.dto;

import com.nexachat.user.entity.User;
import java.util.UUID;
/** Owner-only profile shape. Recovery email is intentionally absent from UserResponse. */
public record MyProfileResponse(
        UUID id,
        String phone,
        String displayName,
        String bio,
        String avatarUrl,
        String coverUrl,
        String email,
        boolean emailVerified,
        boolean passwordSet) {

    public static MyProfileResponse from(User user) {
        return new MyProfileResponse(
                user.getId(),
                user.getDeletedAt() == null ? user.getPhone() : null,
                user.getDisplayName(),
                user.getBio(),
                user.getAvatarUrl(),
                user.getCoverUrl(),
                user.getEmail(),
                user.hasVerifiedEmail(),
                user.hasPassword());
    }
}
