package com.nexachat.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.nexachat.user.dto.UserResponse;

/**
 * Token payload returned by register/login/refresh (plan §10.3), including
 * additive client policy fields for the effective recall window and group-admin
 * moderation after that window.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AuthResponse(
        UserResponse user,
        String accessToken,
        long accessTokenExpiresIn,
        String refreshToken,
        long recallWindowSeconds,
        boolean groupAdminMayRecallAfterWindow,
        Boolean newAccount,
        String sessionProof
) {
    public AuthResponse(UserResponse user, String accessToken, long accessTokenExpiresIn, String refreshToken,
                        long recallWindowSeconds, boolean groupAdminMayRecallAfterWindow, Boolean newAccount) {
        this(user, accessToken, accessTokenExpiresIn, refreshToken, recallWindowSeconds,
                groupAdminMayRecallAfterWindow, newAccount, null);
    }
}
