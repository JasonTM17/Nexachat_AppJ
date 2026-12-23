package com.nexachat.mail;

import java.time.Instant;

/**
 * One bilingual important notice or app-update email ready for a {@link MailSender}.
 *
 * @param idempotencyKey stable per announcement revision and recipient so retries never duplicate
 */
public record AnnouncementEmail(
        String recipient,
        String displayName,
        AnnouncementEmailCategory category,
        String titleVi,
        String bodyVi,
        String titleEn,
        String bodyEn,
        String appVersionName,
        String releaseNotes,
        String downloadUrl,
        Instant publishedAt,
        String idempotencyKey
) {

    public AnnouncementEmail {
        category = category == null ? AnnouncementEmailCategory.IMPORTANT : category;
        publishedAt = publishedAt == null ? Instant.now() : publishedAt;
    }

    /** Keep recipient, display name, and body copy out of logs and exception messages. */
    @Override
    public String toString() {
        return "AnnouncementEmail[category=" + category + "]";
    }
}
