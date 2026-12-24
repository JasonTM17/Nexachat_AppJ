package com.nexachat.auth.google.event;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
/** Published strictly when a brand-new account is created via Google OAuth sign-in. */
public record GoogleAccountCreatedEvent(
        UUID userId,
        String email,
        String displayName,
        Instant createdAt,
        Locale locale
) {

    /** Keep recipient email and display name out of logs and exception messages. */
    @Override
    public String toString() {
        return "GoogleAccountCreatedEvent[userId=" + userId + ", locale=" + locale + "]";
    }
}
