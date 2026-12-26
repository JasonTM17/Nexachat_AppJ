package com.nexachat.mail.model;

import java.util.UUID;
/** Lightweight projection of an active, verified email recipient. */
public record EmailRecipient(UUID userId, String email, String displayName, String preferredLanguage) {

    /** Backward-compatible constructor when recipient locale is not loaded. */
    public EmailRecipient(UUID userId, String email, String displayName) {
        this(userId, email, displayName, null);
    }

    /** Keep recipient email and display name out of logs and exception messages. */
    @Override
    public String toString() {
        return "EmailRecipient[userId=" + userId + "]";
    }
}
