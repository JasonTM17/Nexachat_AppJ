package com.nexachat.mail.model;

import java.time.Instant;
/**
 * One bilingual important notice or app-update email ready for a {@link MailSender}.
 *
 * @param idempotencyKey stable per announcement revision/release and recipient so retries never duplicate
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
        String idempotencyKey,
        String sha256,
        int minSupportedVersionCode,
        int gracePeriodDays
) {

    public AnnouncementEmail {
        category = category == null ? AnnouncementEmailCategory.IMPORTANT : category;
        publishedAt = publishedAt == null ? Instant.now() : publishedAt;
        minSupportedVersionCode = Math.max(0, minSupportedVersionCode);
        gracePeriodDays = Math.max(0, gracePeriodDays);
    }

    /** Backward-compatible constructor for announcements without binary checksum or grace metadata. */
    public AnnouncementEmail(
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
        this(recipient, displayName, category, titleVi, bodyVi, titleEn, bodyEn,
                appVersionName, releaseNotes, downloadUrl, publishedAt, idempotencyKey,
                null, 0, 0);
    }

    /** Keep recipient, display name, and body copy out of logs and exception messages. */
    @Override
    public String toString() {
        return "AnnouncementEmail[category=" + category + "]";
    }
}
