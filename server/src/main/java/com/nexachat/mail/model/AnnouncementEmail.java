package com.nexachat.mail.model;

import java.time.Instant;
/**
 * One important notice or app-update email ready for a {@link MailSender}.
 *
 * @param idempotencyKey    stable per announcement revision/release and recipient so retries never duplicate
 * @param preferredLanguage optional recipient language code (vi, en, ja, ko, zh, es); null keeps bilingual VI+EN
 * @param unsubscribeUrl    optional RFC 8058 one-click unsubscribe URL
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
        int gracePeriodDays,
        String preferredLanguage,
        String unsubscribeUrl
) {

    public AnnouncementEmail {
        category = category == null ? AnnouncementEmailCategory.IMPORTANT : category;
        publishedAt = publishedAt == null ? Instant.now() : publishedAt;
        minSupportedVersionCode = Math.max(0, minSupportedVersionCode);
        gracePeriodDays = Math.max(0, gracePeriodDays);
    }

    /** Backward-compatible constructor for callers without preferredLanguage or unsubscribeUrl. */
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
            String idempotencyKey,
            String sha256,
            int minSupportedVersionCode,
            int gracePeriodDays
    ) {
        this(recipient, displayName, category, titleVi, bodyVi, titleEn, bodyEn,
                appVersionName, releaseNotes, downloadUrl, publishedAt, idempotencyKey,
                sha256, minSupportedVersionCode, gracePeriodDays, null, null);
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
                null, 0, 0, null, null);
    }

    /** Keep recipient, display name, and body copy out of logs and exception messages. */
    @Override
    public String toString() {
        return "AnnouncementEmail[category=" + category + "]";
    }
}
