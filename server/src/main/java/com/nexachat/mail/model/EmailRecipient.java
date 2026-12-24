package com.nexachat.mail.model;

import java.util.UUID;
/** Lightweight projection of an active, verified email recipient. */
public record EmailRecipient(UUID userId, String email, String displayName) {

    /** Keep recipient email and display name out of logs and exception messages. */
    @Override
    public String toString() {
        return "EmailRecipient[userId=" + userId + "]";
    }
}
