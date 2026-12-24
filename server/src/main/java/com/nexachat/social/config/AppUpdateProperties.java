package com.nexachat.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.util.Locale;
import com.nexachat.social.service.SocialSettingsService;
/**
 * Env-driven self-hosted Android APK update notice and 15-day grace cutoff metadata,
 * exposed anonymously via {@code GET /api/social/v1/config}. Disabled by default until
 * the owner sets a positive {@code latestVersionCode}.
 */
@ConfigurationProperties(prefix = "nexachat.social.app-update")
public record AppUpdateProperties(
        boolean enabled,
        int latestVersionCode,
        String latestVersionName,
        int minSupportedVersionCode,
        String releasedAt,
        int gracePeriodDays,
        String apkUrl,
        String sha256,
        String releaseNotes) {

    public static final int DEFAULT_GRACE_PERIOD_DAYS = 15;

    public AppUpdateProperties {
        latestVersionName = trimToEmpty(latestVersionName);
        releasedAt = trimToEmpty(releasedAt);
        gracePeriodDays = gracePeriodDays <= 0 ? DEFAULT_GRACE_PERIOD_DAYS : gracePeriodDays;
        apkUrl = trimToEmpty(apkUrl);
        sha256 = trimToEmpty(sha256).toLowerCase(Locale.ROOT);
        releaseNotes = trimToEmpty(releaseNotes);
        minSupportedVersionCode = Math.max(0, minSupportedVersionCode);
    }

    /** Returns {@code null} when disabled or no release version code has been configured. */
    public SocialSettingsService.AppUpdateInfo toPublicInfo() {
        if (!enabled || latestVersionCode <= 0) {
            return null;
        }
        return new SocialSettingsService.AppUpdateInfo(
                latestVersionCode,
                latestVersionName,
                minSupportedVersionCode,
                releasedAt,
                gracePeriodDays,
                apkUrl,
                sha256,
                releaseNotes);
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
