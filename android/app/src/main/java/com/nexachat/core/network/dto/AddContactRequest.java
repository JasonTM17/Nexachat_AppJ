package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import java.util.Objects;

/**
 * Reflective Moshi bean: send exactly one of {@code phone}, {@code email}, or
 * {@code userId} (server-enforced XOR). {@code userId} is the primary route
 * for users discovered by search, QR scan, or profile taps: those responses
 * redact the private {@code phone}/{@code email} the legacy fields need.
 */
public final class AddContactRequest {
    @Nullable private final String phone;
    @Nullable private final String email;
    @Nullable private final String userId;

    public AddContactRequest() {
        this(null, null, null);
    }

    private AddContactRequest(
            @Nullable String phone, @Nullable String email, @Nullable String userId) {
        this.phone = phone;
        this.email = email;
        this.userId = userId;
    }

    public static AddContactRequest byPhone(@Nullable String phone) {
        return new AddContactRequest(phone, null, null);
    }

    public static AddContactRequest byEmail(@Nullable String email) {
        return new AddContactRequest(null, email, null);
    }

    public static AddContactRequest byUserId(@Nullable String userId) {
        return new AddContactRequest(null, null, userId);
    }

    @Nullable public String getPhone() {
        return phone;
    }

    @Nullable public String getEmail() {
        return email;
    }

    @Nullable public String getUserId() {
        return userId;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof AddContactRequest that)) {
            return false;
        }
        return Objects.equals(phone, that.phone)
                && Objects.equals(email, that.email)
                && Objects.equals(userId, that.userId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(phone, email, userId);
    }
}
