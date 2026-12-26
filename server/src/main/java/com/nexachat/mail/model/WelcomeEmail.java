package com.nexachat.mail.model;

import java.time.Instant;
import java.util.Locale;
/**
 * One welcome message ready for a {@link MailSender}.
 *
 * @param locale         language of the sign-up request (vi, en, ja, ko, zh, es)
 * @param idempotencyKey stable per account so a retried send can never reach the inbox twice
 * @param unsubscribeUrl optional RFC 8058 one-click unsubscribe URL
 */
public record WelcomeEmail(
        String recipient,
        String displayName,
        Instant createdAt,
        Locale locale,
        String idempotencyKey,
        String unsubscribeUrl
) {

    public WelcomeEmail {
        createdAt = createdAt == null ? Instant.now() : createdAt;
        locale = locale == null ? Locale.ENGLISH : locale;
    }

    /** Backward-compatible constructor without unsubscribe URL. */
    public WelcomeEmail(
            String recipient,
            String displayName,
            Instant createdAt,
            Locale locale,
            String idempotencyKey
    ) {
        this(recipient, displayName, createdAt, locale, idempotencyKey, null);
    }

    /** Keep recipient and display name out of logs and exception messages. */
    @Override
    public String toString() {
        return "WelcomeEmail[locale=" + locale + "]";
    }
}
