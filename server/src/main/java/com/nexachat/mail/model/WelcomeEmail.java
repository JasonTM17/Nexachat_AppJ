package com.nexachat.mail.model;

import java.time.Instant;
import java.util.Locale;
/**
 * One welcome message ready for a {@link MailSender}.
 *
 * @param locale         language of the sign-up request; Vietnamese or English is used
 * @param idempotencyKey stable per account so a retried send can never reach the inbox twice
 */
public record WelcomeEmail(
        String recipient,
        String displayName,
        Instant createdAt,
        Locale locale,
        String idempotencyKey
) {

    public WelcomeEmail {
        createdAt = createdAt == null ? Instant.now() : createdAt;
        locale = locale == null ? Locale.ENGLISH : locale;
    }

    /** Keep recipient and display name out of logs and exception messages. */
    @Override
    public String toString() {
        return "WelcomeEmail[locale=" + locale + "]";
    }
}
