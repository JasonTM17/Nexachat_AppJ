package com.nexachat.social.service;

import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.config.AppUpdateWebhookProperties;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Merges static {@link AppUpdateProperties} with live webhook-published metadata
 * persisted in {@code app_update_announcements} (row {@code id = 1}).
 *
 * <p>Uses a short 10-second volatile cache so anonymous config reads stay light
 * while replicas converge quickly without restarts; writes invalidate the local
 * cache immediately and are strictly monotonic on {@code live_version_code}.
 * The owner's {@code nexachat.social.app-update.enabled=false} flag remains the
 * master kill-switch, and {@code minSupportedVersionCode} never decreases below
 * the configured env floor.</p>
 */
@Service
public class AppUpdateStateService {

    private static final Logger log = LoggerFactory.getLogger(AppUpdateStateService.class);

    static final long CACHE_TTL_MS = 10_000L;
    static final int MAX_VERSION_NAME_LENGTH = 32;
    static final int MAX_RELEASE_NOTES_LENGTH = 4_000;
    static final int MAX_GRACE_PERIOD_DAYS = 365;

    private static final Pattern VERSION_NAME_PATTERN = Pattern.compile("^\\d+\\.\\d+\\.\\d+$");
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    public record PublishCommand(
            int latestVersionCode,
            String latestVersionName,
            int minSupportedVersionCode,
            @Nullable String releasedAt,
            @Nullable Integer gracePeriodDays,
            String apkUrl,
            String sha256,
            @Nullable String releaseNotes) {
    }

    public record PublishOutcome(
            boolean accepted,
            boolean updated,
            int latestVersionCode,
            String latestVersionName,
            String reason) {
    }

    private record CacheEntry(@Nullable SocialSettingsService.AppUpdateInfo info, long expiresAtMillis) {
    }

    private record DbRow(int versionCode, @Nullable SocialSettingsService.AppUpdateInfo info) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final @Nullable AppUpdateProperties appUpdateProperties;
    private final AppUpdateWebhookProperties webhookProperties;
    private final Clock clock;

    private volatile @Nullable CacheEntry cache;

    @Autowired
    public AppUpdateStateService(
            JdbcTemplate jdbcTemplate,
            @Nullable AppUpdateProperties appUpdateProperties,
            AppUpdateWebhookProperties webhookProperties) {
        this(jdbcTemplate, appUpdateProperties, webhookProperties, Clock.systemUTC());
    }

    public AppUpdateStateService(
            JdbcTemplate jdbcTemplate,
            @Nullable AppUpdateProperties appUpdateProperties,
            AppUpdateWebhookProperties webhookProperties,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.appUpdateProperties = appUpdateProperties;
        this.webhookProperties = webhookProperties;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** Returns effective live app-update info, or {@code null} when disabled or unconfigured. */
    public @Nullable SocialSettingsService.AppUpdateInfo currentAppUpdate() {
        if (appUpdateProperties != null && !appUpdateProperties.enabled()) {
            return null;
        }
        long now = clock.millis();
        CacheEntry cached = cache;
        if (cached != null && now < cached.expiresAtMillis()) {
            return cached.info();
        }
        SocialSettingsService.AppUpdateInfo envInfo =
                appUpdateProperties == null ? null : appUpdateProperties.toPublicInfo();
        SocialSettingsService.AppUpdateInfo dbInfo = readLiveFromDb();
        SocialSettingsService.AppUpdateInfo merged = merge(envInfo, dbInfo, appUpdateProperties);
        cache = new CacheEntry(merged, now + CACHE_TTL_MS);
        return merged;
    }

    /** Validates and persists a webhook-published release monotonically on {@code live_version_code}. */
    public PublishOutcome publishRelease(PublishCommand command) {
        if (command == null) {
            throw validationFailed("Payload is required");
        }
        int versionCode = command.latestVersionCode();
        if (versionCode <= 0) {
            throw validationFailed("latestVersionCode must be positive");
        }
        String versionName = trim(command.latestVersionName());
        if (versionName.isEmpty() || versionName.length() > MAX_VERSION_NAME_LENGTH
                || !VERSION_NAME_PATTERN.matcher(versionName).matches()) {
            throw validationFailed("latestVersionName must match MAJOR.MINOR.PATCH");
        }
        if (command.minSupportedVersionCode() < 0) {
            throw validationFailed("minSupportedVersionCode must not be negative");
        }
        String apkUrl = trim(command.apkUrl());
        if (apkUrl.isEmpty()
                || !apkUrl.startsWith("https://")
                || !apkUrl.startsWith(webhookProperties.allowedApkUrlPrefix())) {
            throw validationFailed("apkUrl must be HTTPS and match the allowed release prefix");
        }
        String sha256 = trim(command.sha256());
        if (!SHA256_PATTERN.matcher(sha256).matches()) {
            throw validationFailed("sha256 must be a 64-character hex digest");
        }
        sha256 = sha256.toLowerCase(Locale.ROOT);

        String releasedAt = trim(command.releasedAt());
        if (releasedAt.isEmpty()) {
            releasedAt = clock.instant().toString();
        } else {
            try {
                releasedAt = Instant.parse(releasedAt).toString();
            } catch (DateTimeParseException ex) {
                throw validationFailed("releasedAt must be a valid ISO-8601 instant");
            }
        }

        Integer graceDays = command.gracePeriodDays();
        if (graceDays != null && (graceDays <= 0 || graceDays > MAX_GRACE_PERIOD_DAYS)) {
            throw validationFailed("gracePeriodDays must be between 1 and " + MAX_GRACE_PERIOD_DAYS);
        }

        String releaseNotes = sanitizeNotes(command.releaseNotes());

        int updated = jdbcTemplate.update("""
                UPDATE app_update_announcements
                SET live_version_code = ?,
                    live_version_name = ?,
                    live_min_supported_version_code = GREATEST(live_min_supported_version_code, ?),
                    live_released_at = ?,
                    live_grace_period_days = COALESCE(?, live_grace_period_days),
                    live_apk_url = ?,
                    live_sha256 = ?,
                    live_release_notes = ?,
                    live_updated_at = now()
                WHERE id = 1 AND live_version_code <= ?
                """,
                versionCode,
                versionName,
                command.minSupportedVersionCode(),
                releasedAt,
                graceDays,
                apkUrl,
                sha256,
                releaseNotes,
                versionCode);

        invalidateCache();

        if (updated == 0) {
            DbRow existing = readLiveRowOrNull();
            int existingCode = existing == null ? 0 : existing.versionCode();
            String existingName = existing != null && existing.info() != null
                    ? existing.info().latestVersionName()
                    : "";
            return new PublishOutcome(false, false, existingCode, existingName, "OLDER_VERSION");
        }

        log.info("Updated live app-update metadata via webhook: versionCode={} versionName={}",
                versionCode, versionName);
        return new PublishOutcome(true, true, versionCode, versionName, "UPDATED");
    }

    public void invalidateCache() {
        cache = null;
    }

    public static @Nullable SocialSettingsService.AppUpdateInfo merge(
            @Nullable SocialSettingsService.AppUpdateInfo envInfo,
            @Nullable SocialSettingsService.AppUpdateInfo dbInfo,
            @Nullable AppUpdateProperties envProps) {
        if (envInfo == null && dbInfo == null) {
            return null;
        }
        SocialSettingsService.AppUpdateInfo chosen;
        if (envInfo == null) {
            chosen = dbInfo;
        } else if (dbInfo == null) {
            chosen = envInfo;
        } else if (dbInfo.latestVersionCode() >= envInfo.latestVersionCode()) {
            chosen = dbInfo;
        } else {
            chosen = envInfo;
        }
        int envMin = envInfo == null ? 0 : Math.max(0, envInfo.minSupportedVersionCode());
        int dbMin = dbInfo == null ? 0 : Math.max(0, dbInfo.minSupportedVersionCode());
        int effectiveMin = Math.max(envMin, dbMin);
        int defaultGrace = envProps != null
                ? envProps.gracePeriodDays()
                : AppUpdateProperties.DEFAULT_GRACE_PERIOD_DAYS;
        int effectiveGrace = chosen.gracePeriodDays() > 0 ? chosen.gracePeriodDays() : defaultGrace;
        return new SocialSettingsService.AppUpdateInfo(
                chosen.latestVersionCode(),
                chosen.latestVersionName(),
                effectiveMin,
                chosen.releasedAt(),
                effectiveGrace,
                chosen.apkUrl(),
                chosen.sha256(),
                chosen.releaseNotes());
    }

    private @Nullable SocialSettingsService.AppUpdateInfo readLiveFromDb() {
        try {
            DbRow row = readLiveRowOrNull();
            return row == null ? null : row.info();
        } catch (RuntimeException ex) {
            log.warn("Failed to read live app-update metadata from DB ({}); falling back to env",
                    ex.getClass().getSimpleName());
            return null;
        }
    }

    private @Nullable DbRow readLiveRowOrNull() {
        List<DbRow> rows = jdbcTemplate.query("""
                SELECT live_version_code,
                       live_version_name,
                       live_min_supported_version_code,
                       live_released_at,
                       live_grace_period_days,
                       live_apk_url,
                       live_sha256,
                       live_release_notes
                FROM app_update_announcements
                WHERE id = 1
                """, (rs, rowNum) -> {
            int versionCode = rs.getInt("live_version_code");
            if (versionCode <= 0) {
                return new DbRow(0, null);
            }
            int graceRaw = rs.getInt("live_grace_period_days");
            int graceDays = rs.wasNull() || graceRaw <= 0 ? 0 : graceRaw;
            String versionName = trim(rs.getString("live_version_name"));
            String releasedAt = trim(rs.getString("live_released_at"));
            String apkUrl = trim(rs.getString("live_apk_url"));
            String sha256 = trim(rs.getString("live_sha256")).toLowerCase(Locale.ROOT);
            String notes = trim(rs.getString("live_release_notes"));
            int minSupported = Math.max(0, rs.getInt("live_min_supported_version_code"));
            return new DbRow(versionCode, new SocialSettingsService.AppUpdateInfo(
                    versionCode, versionName, minSupported, releasedAt, graceDays, apkUrl, sha256, notes));
        });
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String sanitizeNotes(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.replace("\0", "").trim();
        if (cleaned.length() > MAX_RELEASE_NOTES_LENGTH) {
            cleaned = cleaned.substring(0, MAX_RELEASE_NOTES_LENGTH).trim();
        }
        return cleaned;
    }

    private static String trim(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    private static ApiException validationFailed(String message) {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, message);
    }
}
