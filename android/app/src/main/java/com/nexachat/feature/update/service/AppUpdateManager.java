package com.nexachat.feature.update.service;

import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
/**
 * Pure JVM-testable evaluator and preference-backed state coordinator for self-hosted APK upgrades
 * and the 15-day grace cutoff.
 */
public final class AppUpdateManager {

    public static final int DEFAULT_GRACE_PERIOD_DAYS = 15;
    static final long CHECK_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(1);
    public static final long SNOOZE_DURATION_MS = TimeUnit.HOURS.toMillis(24);
    private static final long DAY_MS = TimeUnit.DAYS.toMillis(1);

    private static final String KEY_LAST_CHECK_MS = "last_check_ms";
    private static final String KEY_SNOOZE_VERSION = "snooze_version";
    private static final String KEY_SNOOZE_UNTIL_MS = "snooze_until_ms";
    private static final String KEY_LAST_NOTIFIED_VERSION = "last_notified_version_code";
    private static final String KEY_CACHED_LATEST_CODE = "cached_latest_code";
    private static final String KEY_CACHED_LATEST_NAME = "cached_latest_name";
    private static final String KEY_CACHED_MIN_SUPPORTED = "cached_min_supported";
    private static final String KEY_CACHED_RELEASED_AT = "cached_released_at";
    private static final String KEY_CACHED_GRACE_DAYS = "cached_grace_days";
    private static final String KEY_CACHED_APK_URL = "cached_apk_url";
    private static final String KEY_CACHED_SHA256 = "cached_sha256";
    private static final String KEY_CACHED_NOTES = "cached_notes";
    private static final String KEY_CACHED_SERVER_NOW_MS = "cached_server_now_ms";
    private static final String KEY_CACHED_AT_LOCAL_MS = "cached_at_local_ms";

    public enum Status {
        UP_TO_DATE,
        GRACE_PERIOD,
        REQUIRED_BLOCKED
    }

    public enum BlockReason {
        NONE,
        MIN_SUPPORTED_VERSION,
        GRACE_EXPIRED
    }

    public record Metadata(
            int latestVersionCode,
            @NonNull String latestVersionName,
            int minSupportedVersionCode,
            @Nullable String releasedAt,
            int gracePeriodDays,
            @NonNull String apkUrl,
            @NonNull String sha256,
            @NonNull String releaseNotes) {

        public Metadata {
            latestVersionName = safeTrim(latestVersionName);
            releasedAt = safeTrim(releasedAt);
            gracePeriodDays = gracePeriodDays <= 0 ? DEFAULT_GRACE_PERIOD_DAYS : gracePeriodDays;
            apkUrl = safeTrim(apkUrl);
            sha256 = safeTrim(sha256).toLowerCase(Locale.ROOT);
            releaseNotes = safeTrim(releaseNotes);
            minSupportedVersionCode = Math.max(0, minSupportedVersionCode);
        }
    }

    public record Decision(
            @NonNull Status status,
            int currentVersionCode,
            @Nullable Metadata metadata,
            int graceDaysRemaining,
            long evaluatedAtMs,
            @NonNull BlockReason blockReason) {
    }

    /**
     * Evaluates upgrade requirement from current build version, server metadata, and authoritative
     * server timestamp (clamping negative clock skew cleanly to day 0).
     */
    public static @NonNull Decision evaluate(
            int currentVersionCode, @Nullable Metadata metadata, long nowEpochMs) {
        if (metadata == null
                || metadata.latestVersionCode() <= 0
                || currentVersionCode >= metadata.latestVersionCode()) {
            return new Decision(
                    Status.UP_TO_DATE,
                    currentVersionCode,
                    metadata,
                    0,
                    nowEpochMs,
                    BlockReason.NONE);
        }
        if (metadata.minSupportedVersionCode() > 0
                && currentVersionCode < metadata.minSupportedVersionCode()) {
            return new Decision(
                    Status.REQUIRED_BLOCKED,
                    currentVersionCode,
                    metadata,
                    0,
                    nowEpochMs,
                    BlockReason.MIN_SUPPORTED_VERSION);
        }

        int graceDays = metadata.gracePeriodDays() <= 0
                ? DEFAULT_GRACE_PERIOD_DAYS
                : metadata.gracePeriodDays();
        long releasedEpochMs = parseReleasedAt(metadata.releasedAt(), nowEpochMs);
        long elapsedMs = Math.max(0L, nowEpochMs - releasedEpochMs);
        long elapsedDays = elapsedMs / DAY_MS;

        if (elapsedDays >= graceDays) {
            return new Decision(
                    Status.REQUIRED_BLOCKED,
                    currentVersionCode,
                    metadata,
                    0,
                    nowEpochMs,
                    BlockReason.GRACE_EXPIRED);
        }
        int remainingDays = (int) Math.max(1L, graceDays - elapsedDays);
        return new Decision(
                Status.GRACE_PERIOD,
                currentVersionCode,
                metadata,
                remainingDays,
                nowEpochMs,
                BlockReason.NONE);
    }

    /** Returns true when a grace-period banner should be shown given snooze state. */
    public static boolean shouldShowGraceBanner(
            @NonNull Decision decision, int snoozedVersion, long snoozeUntilMs, long nowMs) {
        if (decision.status() != Status.GRACE_PERIOD || decision.metadata() == null) {
            return false;
        }
        return snoozedVersion != decision.metadata().latestVersionCode() || nowMs >= snoozeUntilMs;
    }

    private static long parseReleasedAt(@Nullable String releasedAt, long fallbackMs) {
        if (releasedAt == null || releasedAt.isBlank()) {
            return fallbackMs;
        }
        try {
            return Instant.parse(releasedAt.trim()).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            return fallbackMs;
        }
    }

    private static String safeTrim(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    private final SharedPreferences prefs;

    public AppUpdateManager(@NonNull SharedPreferences prefs) {
        this.prefs = prefs;
    }

    public void invalidateCheckCooldown() {
        prefs.edit().remove(KEY_LAST_CHECK_MS).apply();
    }

    public boolean shouldNotifyPush(int targetVersionCode, int currentVersionCode) {
        return targetVersionCode > 0
                && targetVersionCode > currentVersionCode
                && targetVersionCode > prefs.getInt(KEY_LAST_NOTIFIED_VERSION, 0);
    }

    public void markPushNotified(int targetVersionCode) {
        if (targetVersionCode > prefs.getInt(KEY_LAST_NOTIFIED_VERSION, 0)) {
            prefs.edit().putInt(KEY_LAST_NOTIFIED_VERSION, targetVersionCode).apply();
        }
    }

    public boolean shouldPollRemote(long localNowMs, int currentVersionCode) {
        Decision cached = evaluateCached(currentVersionCode, localNowMs);
        if (cached != null && cached.status() == Status.REQUIRED_BLOCKED) {
            // Re-check whenever hard-blocked so an owner loosening minSupported recovers promptly.
            return true;
        }
        long lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L);
        return lastCheck <= 0L || (localNowMs - lastCheck) >= CHECK_COOLDOWN_MS;
    }

    public void saveRemoteResult(
            @Nullable Metadata metadata, long serverNowMs, long localNowMs) {
        SharedPreferences.Editor editor = prefs.edit().putLong(KEY_LAST_CHECK_MS, localNowMs);
        if (metadata == null || metadata.latestVersionCode() <= 0) {
            editor.remove(KEY_CACHED_LATEST_CODE)
                    .remove(KEY_CACHED_LATEST_NAME)
                    .remove(KEY_CACHED_MIN_SUPPORTED)
                    .remove(KEY_CACHED_RELEASED_AT)
                    .remove(KEY_CACHED_GRACE_DAYS)
                    .remove(KEY_CACHED_APK_URL)
                    .remove(KEY_CACHED_SHA256)
                    .remove(KEY_CACHED_NOTES)
                    .remove(KEY_CACHED_SERVER_NOW_MS)
                    .remove(KEY_CACHED_AT_LOCAL_MS)
                    .apply();
            return;
        }
        editor.putInt(KEY_CACHED_LATEST_CODE, metadata.latestVersionCode())
                .putString(KEY_CACHED_LATEST_NAME, metadata.latestVersionName())
                .putInt(KEY_CACHED_MIN_SUPPORTED, metadata.minSupportedVersionCode())
                .putString(KEY_CACHED_RELEASED_AT, metadata.releasedAt())
                .putInt(KEY_CACHED_GRACE_DAYS, metadata.gracePeriodDays())
                .putString(KEY_CACHED_APK_URL, metadata.apkUrl())
                .putString(KEY_CACHED_SHA256, metadata.sha256())
                .putString(KEY_CACHED_NOTES, metadata.releaseNotes())
                .putLong(KEY_CACHED_SERVER_NOW_MS, serverNowMs)
                .putLong(KEY_CACHED_AT_LOCAL_MS, localNowMs)
                .apply();
    }

    public @Nullable Decision evaluateCached(int currentVersionCode, long localNowMs) {
        int latestCode = prefs.getInt(KEY_CACHED_LATEST_CODE, 0);
        if (latestCode <= 0) {
            return null;
        }
        Metadata metadata = new Metadata(
                latestCode,
                nonNull(prefs.getString(KEY_CACHED_LATEST_NAME, "")),
                prefs.getInt(KEY_CACHED_MIN_SUPPORTED, 0),
                prefs.getString(KEY_CACHED_RELEASED_AT, ""),
                prefs.getInt(KEY_CACHED_GRACE_DAYS, DEFAULT_GRACE_PERIOD_DAYS),
                nonNull(prefs.getString(KEY_CACHED_APK_URL, "")),
                nonNull(prefs.getString(KEY_CACHED_SHA256, "")),
                nonNull(prefs.getString(KEY_CACHED_NOTES, "")));
        long serverBase = prefs.getLong(KEY_CACHED_SERVER_NOW_MS, localNowMs);
        long cachedLocal = prefs.getLong(KEY_CACHED_AT_LOCAL_MS, localNowMs);
        long elapsedSinceFetch = Math.max(0L, localNowMs - cachedLocal);
        return evaluate(currentVersionCode, metadata, serverBase + elapsedSinceFetch);
    }

    public boolean shouldShowGraceBanner(@NonNull Decision decision, long nowMs) {
        int snoozedVersion = prefs.getInt(KEY_SNOOZE_VERSION, -1);
        long snoozeUntil = prefs.getLong(KEY_SNOOZE_UNTIL_MS, 0L);
        return shouldShowGraceBanner(decision, snoozedVersion, snoozeUntil, nowMs);
    }

    public void snoozeGraceBanner(int targetVersionCode, long nowMs) {
        prefs.edit()
                .putInt(KEY_SNOOZE_VERSION, targetVersionCode)
                .putLong(KEY_SNOOZE_UNTIL_MS, nowMs + SNOOZE_DURATION_MS)
                .apply();
    }

    private static String nonNull(@Nullable String value) {
        return value == null ? "" : value;
    }
}
