package com.nexachat.user.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.nexachat.user.support.DeletedAccountPolicy;
import com.nexachat.user.entity.User;
import java.util.UUID;
/**
 * Public user shape — the {@code user} object in auth responses, profile updates, and search results.
 * Deliberately excludes passwordHash; entities never leave the service layer.
 * {@code bio} is public profile text (V57); {@code phone} stays redacted for
 * non-contact search hits via {@link #forSearchResult}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserResponse(UUID id, String phone, String displayName, String bio,
                           String avatarUrl, boolean deleted, boolean passwordSet) {

    public static UserResponse from(User user) {
        boolean deleted = user.getDeletedAt() != null;
        String phone = deleted ? null : user.getPhone();
        String displayName = deleted ? DeletedAccountPolicy.DISPLAY_NAME : user.getDisplayName();
        String bio = deleted ? null : user.getBio();
        return new UserResponse(user.getId(), phone, displayName, bio, user.getAvatarUrl(),
                deleted, user.hasPassword());
    }

    /** {@code includePhone} false omits the number from display-name discovery hits. */
    public static UserResponse forSearchResult(User user, boolean includePhone) {
        UserResponse response = from(user);
        return new UserResponse(response.id(), includePhone ? response.phone() : null,
                response.displayName(), response.bio(), response.avatarUrl(),
                response.deleted(), response.passwordSet());
    }
}
