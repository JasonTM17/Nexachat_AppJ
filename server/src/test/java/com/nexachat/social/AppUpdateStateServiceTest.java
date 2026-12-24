package com.nexachat.social;

import com.nexachat.common.error.ApiException;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.config.AppUpdateWebhookProperties;
import com.nexachat.social.service.AppUpdateStateService;
import com.nexachat.social.service.SocialSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AppUpdateStateServiceTest {

    private static final String VALID_APK_URL =
            "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.107/nexachat-v1.2.107.apk";
    private static final String VALID_SHA = "a".repeat(64);
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-23T15:37:45Z"), ZoneOffset.UTC);

    private static AppUpdateProperties envProps(boolean enabled, int versionCode, int minSupported) {
        return new AppUpdateProperties(
                enabled,
                versionCode,
                "1.2.104",
                minSupported,
                "2026-12-23T13:10:19Z",
                15,
                "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.104/nexachat-v1.2.104.apk",
                "b".repeat(64),
                "env notes");
    }

    private static AppUpdateWebhookProperties webhookProps() {
        return new AppUpdateWebhookProperties(
                "secret-value",
                AppUpdateWebhookProperties.DEFAULT_ALLOWED_APK_URL_PREFIX,
                300L);
    }

    @Test
    void mergePrefersNewerDbVersionWhileKeepingMaxMinSupportedFloor() {
        var env = envProps(true, 1002104, 1002090).toPublicInfo();
        var db = new SocialSettingsService.AppUpdateInfo(
                1002107, "1.2.107", 1002050, "2026-12-23T15:37:45Z", 0,
                VALID_APK_URL, VALID_SHA, "db notes");

        var merged = AppUpdateStateService.merge(env, db, envProps(true, 1002104, 1002090));
        assertNotNull(merged);
        assertEquals(1002107, merged.latestVersionCode());
        assertEquals("1.2.107", merged.latestVersionName());
        assertEquals(1002090, merged.minSupportedVersionCode());
        assertEquals(15, merged.gracePeriodDays());
        assertEquals("db notes", merged.releaseNotes());
    }

    @Test
    void mergeKeepsNewerEnvVersionOverOlderDbVersion() {
        var env = envProps(true, 1002108, 0).toPublicInfo();
        var db = new SocialSettingsService.AppUpdateInfo(
                1002107, "1.2.107", 1002080, "2026-12-23T15:37:45Z", 10,
                VALID_APK_URL, VALID_SHA, "db notes");

        var merged = AppUpdateStateService.merge(env, db, envProps(true, 1002108, 0));
        assertNotNull(merged);
        assertEquals(1002108, merged.latestVersionCode());
        assertEquals(1002080, merged.minSupportedVersionCode());
    }

    @Test
    void disabledEnvFlagActsAsMasterKillSwitch() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var service = new AppUpdateStateService(jdbc, envProps(false, 1002104, 0), webhookProps(), FIXED_CLOCK);

        assertNull(service.currentAppUpdate());
    }

    @Test
    void publishValidatesUrlShaAndVersionFormat() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var service = new AppUpdateStateService(jdbc, envProps(true, 1002104, 0), webhookProps(), FIXED_CLOCK);

        assertThrows(ApiException.class, () -> service.publishRelease(new AppUpdateStateService.PublishCommand(
                1002107, "1.2.107", 0, null, null, "https://evil.example/app.apk", VALID_SHA, "ok")));
        assertThrows(ApiException.class, () -> service.publishRelease(new AppUpdateStateService.PublishCommand(
                1002107, "1.2.107", 0, null, null, VALID_APK_URL, "not-a-sha", "ok")));
        assertThrows(ApiException.class, () -> service.publishRelease(new AppUpdateStateService.PublishCommand(
                1002107, "v1.2.107-beta", 0, null, null, VALID_APK_URL, VALID_SHA, "ok")));
    }

    @Test
    void publishInvalidatesCacheAndRejectsOlderVersionsMonotonically() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1, 0);

        var service = new AppUpdateStateService(jdbc, envProps(true, 1002104, 0), webhookProps(), FIXED_CLOCK);
        assertEquals(1002104, service.currentAppUpdate().latestVersionCode());

        var accepted = service.publishRelease(new AppUpdateStateService.PublishCommand(
                1002107, "1.2.107", 0, "2026-12-23T15:37:45Z", 15,
                VALID_APK_URL, VALID_SHA.toUpperCase(), "notes"));
        assertTrue(accepted.accepted());
        assertTrue(accepted.updated());
        assertEquals("UPDATED", accepted.reason());

        // Cache was invalidated by publishRelease so next read queries DB again.
        service.currentAppUpdate();
        verify(jdbc, times(2)).query(anyString(), any(RowMapper.class));

        var older = service.publishRelease(new AppUpdateStateService.PublishCommand(
                1002105, "1.2.105", 0, "2026-12-23T15:37:45Z", 15,
                VALID_APK_URL, VALID_SHA, "old"));
        assertFalse(older.accepted());
        assertFalse(older.updated());
        assertEquals("OLDER_VERSION", older.reason());
    }
}
