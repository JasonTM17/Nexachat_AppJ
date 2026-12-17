package com.nexachat.core.network.dto;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Objects;

/** PUT /api/v1/users/me/email. Google credentials are single-use. */
public final class SetRecoveryEmailRequest {
    @NonNull private final String email;
    @Nullable private final String password;
    @Nullable private final String googleIdToken;
    @Nullable private final String googleNonce;

    public SetRecoveryEmailRequest(@NonNull String email, @Nullable String password) {
        this(email, password, null, null);
    }

    public SetRecoveryEmailRequest(String email, String idToken, String nonce) {
        this(email, null, Objects.requireNonNull(idToken), Objects.requireNonNull(nonce));
    }

    private SetRecoveryEmailRequest(String email, String password, String idToken, String nonce) {
        this.googleIdToken = idToken;
        this.googleNonce = nonce;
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
