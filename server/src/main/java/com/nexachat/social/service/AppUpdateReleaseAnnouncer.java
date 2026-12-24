package com.nexachat.social.service;

import com.nexachat.notification.service.FcmGateway;
import com.nexachat.notification.config.FcmProperties;
import com.nexachat.notification.model.PushResult;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.nexachat.social.config.AppUpdateProperties;
/**
 * Broadcasts a compact pointer-only FCM topic push when the server starts with
 * a strictly higher {@code nexachat.social.app-update.latest-version-code}.
 *
 * <p>The payload intentionally omits download URLs, checksums, and release-note
 * text: clients treat the push solely as a wake-up/display signal and fetch
 * authoritative upgrade metadata from {@code GET /api/social/v1/config}.</p>
 */
@Component
public class AppUpdateReleaseAnnouncer {

    private static final Logger log = LoggerFactory.getLogger(AppUpdateReleaseAnnouncer.class);

    public static final String APP_UPDATES_TOPIC = "app_updates";
    public static final String TYPE_APP_UPDATE_AVAILABLE = "APP_UPDATE_AVAILABLE";
    private static final long PUSH_TTL_SECONDS = TimeUnit.DAYS.toSeconds(7);
    private static final long SEND_TIMEOUT_SECONDS = 30L;
    private static final int MAX_VERSION_NAME_LENGTH = 32;

    private final AppUpdateProperties appUpdateProperties;
    private final @Nullable AppUpdateStateService appUpdateState;
    private final FcmProperties fcmProperties;
    private final FcmGateway fcmGateway;
    private final JdbcTemplate jdbcTemplate;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "app-update-announcer");
        thread.setDaemon(true);
        return thread;
    });

    public AppUpdateReleaseAnnouncer(
            AppUpdateProperties appUpdateProperties,
            FcmProperties fcmProperties,
            FcmGateway fcmGateway,
            JdbcTemplate jdbcTemplate) {
        this(appUpdateProperties, null, fcmProperties, fcmGateway, jdbcTemplate);
    }

    @Autowired
    public AppUpdateReleaseAnnouncer(
            AppUpdateProperties appUpdateProperties,
            @Nullable AppUpdateStateService appUpdateState,
            FcmProperties fcmProperties,
            FcmGateway fcmGateway,
            JdbcTemplate jdbcTemplate) {
        this.appUpdateProperties = appUpdateProperties;
        this.appUpdateState = appUpdateState;
        this.fcmProperties = fcmProperties;
        this.fcmGateway = fcmGateway;
        this.jdbcTemplate = jdbcTemplate;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        triggerAsync();
    }

    /** Triggers an asynchronous announcement check (safe to call from webhook handlers). */
    public void triggerAsync() {
        executor.execute(() -> {
            try {
                announceIfNew();
            } catch (Exception ex) {
                log.warn("App update release announcement failed: {}", ex.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    public boolean announceIfNew() {
        SocialSettingsService.AppUpdateInfo info = resolveAppUpdate();
        if (info == null || info.latestVersionCode() <= 0) {
            return false;
        }
        if (!fcmProperties.isEnabled()) {
            log.debug("App update announcement skipped: FCM is disabled");
            return false;
        }
        int latestCode = info.latestVersionCode();
        Integer announced = jdbcTemplate.queryForObject(
                "SELECT announced_version_code FROM app_update_announcements WHERE id = 1",
                Integer.class);
        if (announced != null && announced >= latestCode) {
            return false;
        }

        Map<String, String> data = buildPayload(info);
        CompletableFuture<PushResult> future = fcmGateway.sendTopicDataPush(
                APP_UPDATES_TOPIC, data, "HIGH", PUSH_TTL_SECONDS);
        PushResult result;
        try {
            result = future.get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("App update topic push did not complete for versionCode {}: {}",
                    latestCode, ex.getClass().getSimpleName());
            return false;
        }
        if (result == null || !result.success()) {
            String code = result == null ? "NULL_RESULT" : result.errorCode();
            log.warn("App update topic push rejected for versionCode {} (code={})", latestCode, code);
            return false;
        }

        int updated = jdbcTemplate.update(
                "UPDATE app_update_announcements SET announced_version_code = ?, announced_at = now() "
                        + "WHERE id = 1 AND announced_version_code < ?",
                latestCode, latestCode);
        if (updated > 0) {
            log.info("Announced app update versionCode {} to FCM topic {}", latestCode, APP_UPDATES_TOPIC);
        }
        return true;
    }

    private @Nullable SocialSettingsService.AppUpdateInfo resolveAppUpdate() {
        if (appUpdateState != null) {
            return appUpdateState.currentAppUpdate();
        }
        return appUpdateProperties == null ? null : appUpdateProperties.toPublicInfo();
    }

    static Map<String, String> buildPayload(AppUpdateProperties props) {
        return buildPayload(new SocialSettingsService.AppUpdateInfo(
                props.latestVersionCode(),
                props.latestVersionName(),
                props.minSupportedVersionCode(),
                props.releasedAt(),
                props.gracePeriodDays(),
                props.apkUrl(),
                props.sha256(),
                props.releaseNotes()));
    }

    static Map<String, String> buildPayload(SocialSettingsService.AppUpdateInfo info) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("type", TYPE_APP_UPDATE_AVAILABLE);
        data.put("latestVersionCode", String.valueOf(info.latestVersionCode()));
        String versionName = info.latestVersionName() == null ? "" : info.latestVersionName();
        if (versionName.length() > MAX_VERSION_NAME_LENGTH) {
            versionName = versionName.substring(0, MAX_VERSION_NAME_LENGTH);
        }
        if (!versionName.isEmpty()) {
            data.put("latestVersionName", versionName);
        }
        data.put("minSupportedVersionCode", String.valueOf(info.minSupportedVersionCode()));
        return data;
    }
}
