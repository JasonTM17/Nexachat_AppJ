package com.nexachat.core.network.dto;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Objects;

/**
 * {@code PUT /api/v1/users/me/email} body.
 *
 * <p>The server requires the account's current {@code password} for
 * step-up re-authentication (H-01); passwordless accounts are rejected with
 * {@code REAUTH_REQUIRED} and the recovery email stays unchanged.
 */
public final class SetRecoveryEmailRequest {
    @NonNull private final String email;
    @Nullable private final String password;

    public SetRecoveryEmailRequest(@NonNull String email, @Nullable String password) {
        this.email = Objects.requireNonNull(email, "email");
        this.password = password;
    }

    @NonNull
    public String getEmail() {
        return email;
    }

    @Nullable
    public String getPassword() {
        return password;
    }
}
