package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Optional password confirmation body for {@code DELETE /api/v1/users/me/phone} and {@code /email}. */
public final class ConfirmPasswordRequest {
    @Nullable private final String password;

    public ConfirmPasswordRequest(@Nullable String password) {
        this.password = password;
    }

    @Nullable
    public String getPassword() {
        return password;
    }
}
