package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import java.util.Objects;

/** Reflective Moshi bean. Absent JSON keeps the no-arg defaults. */
public final class ChangePasswordRequest {
    private final String oldPassword;
    private final String newPassword;
    @Nullable private final String refreshToken;
    @Nullable private final String e2eeDeviceId;

    public ChangePasswordRequest() {
        this(null, null, null, null);
    }

    public ChangePasswordRequest(@NonNull String oldPassword, @NonNull String newPassword, @Nullable String refreshToken) {
        this(oldPassword, newPassword, refreshToken, null);
    }

    public ChangePasswordRequest(@NonNull String oldPassword, @NonNull String newPassword,
            @Nullable String refreshToken, @Nullable String e2eeDeviceId) {
        this.oldPassword = oldPassword;
        this.newPassword = newPassword;
        this.refreshToken = refreshToken;
        this.e2eeDeviceId = e2eeDeviceId;
    }

    @NonNull public String getOldPassword() {
        return oldPassword;
    }

    @NonNull public String getNewPassword() {
        return newPassword;
    }

    @Nullable public String getRefreshToken() {
        return refreshToken;
    }

    @Nullable public String getE2eeDeviceId() {
        return e2eeDeviceId;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ChangePasswordRequest that)) {
            return false;
        }
        return Objects.equals(oldPassword, that.oldPassword)
                && Objects.equals(newPassword, that.newPassword)
                && Objects.equals(refreshToken, that.refreshToken)
                && Objects.equals(e2eeDeviceId, that.e2eeDeviceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(oldPassword, newPassword, refreshToken, e2eeDeviceId);
    }
}
