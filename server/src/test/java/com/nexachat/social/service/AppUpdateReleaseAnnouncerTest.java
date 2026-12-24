package com.nexachat.social.service;

import com.nexachat.notification.service.FcmGateway;
import com.nexachat.notification.config.FcmProperties;
import com.nexachat.notification.service.MockFcmGateway;
import com.nexachat.notification.model.PushResult;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.social.config.AppUpdateProperties;
class AppUpdateReleaseAnnouncerTest {

    private static AppUpdateProperties enabledProps(int versionCode, String versionName, int minSupported) {
        return new AppUpdateProperties(
                true, versionCode, versionName, minSupported,
                "2026-12-22T07:00:00Z", 15,
                "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v" + versionName + "/app.apk",
                "a".repeat(64),
                "Release notes that must not be pushed via FCM");
    }

    private static FcmProperties fcmProps(boolean enabled) {
        FcmProperties props = new FcmProperties();
        props.setEnabled(enabled);
        return props;
    }

    @Test
    void skipsWhenAppUpdateDisabledOrFcmDisabled() {
        MockFcmGateway gateway = new MockFcmGateway();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AppUpdateProperties disabledUpdate = new AppUpdateProperties(
                false, 1002100, "1.2.100", 0, "", 15, "", "", "");

        assertFalse(new AppUpdateReleaseAnnouncer(disabledUpdate, fcmProps(true), gateway, jdbc).announceIfNew());
        assertFalse(new AppUpdateReleaseAnnouncer(
                enabledProps(1002100, "1.2.100", 0), fcmProps(false), gateway, jdbc).announceIfNew());
        assertTrue(gateway.getSentTopicPushes().isEmpty());
        verify(jdbc, never()).update(anyString(), anyInt(), anyInt());
    }

    @Test
    void skipsWhenVersionAlreadyAnnounced() {
        MockFcmGateway gateway = new MockFcmGateway();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1002100);

        AppUpdateReleaseAnnouncer announcer = new AppUpdateReleaseAnnouncer(
                enabledProps(1002100, "1.2.100", 0), fcmProps(true), gateway, jdbc);

        assertFalse(announcer.announceIfNew());
        assertTrue(gateway.getSentTopicPushes().isEmpty());
        verify(jdbc, never()).update(anyString(), anyInt(), anyInt());
    }

    @Test
    void sendsCompactPointerOnlyPushAndAdvancesMarker() {
        MockFcmGateway gateway = new MockFcmGateway();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1002099);
        when(jdbc.update(anyString(), eq(1002100), eq(1002100))).thenReturn(1);

        AppUpdateReleaseAnnouncer announcer = new AppUpdateReleaseAnnouncer(
                enabledProps(1002100, "1.2.100", 1002050), fcmProps(true), gateway, jdbc);

        assertTrue(announcer.announceIfNew());
        assertEquals(1, gateway.getSentTopicPushes().size());
        MockFcmGateway.SentTopicPush sent = gateway.getSentTopicPushes().get(0);
        assertEquals(AppUpdateReleaseAnnouncer.APP_UPDATES_TOPIC, sent.topic());
        assertEquals("HIGH", sent.priority());
        assertEquals(Map.of(
                "type", AppUpdateReleaseAnnouncer.TYPE_APP_UPDATE_AVAILABLE,
                "latestVersionCode", "1002100",
                "latestVersionName", "1.2.100",
                "minSupportedVersionCode", "1002050"), sent.data());
        assertFalse(sent.data().containsKey("apkUrl"));
        assertFalse(sent.data().containsKey("sha256"));
        assertFalse(sent.data().containsKey("releaseNotes"));
        verify(jdbc).update(anyString(), eq(1002100), eq(1002100));
    }

    @Test
    void doesNotAdvanceMarkerWhenFcmSendFails() {
        FcmGateway failingGateway = new FcmGateway() {
            @Override
            public CompletableFuture<PushResult> sendDataPush(
                    String targetToken, Map<String, String> data, String priority, long ttlSeconds) {
                return CompletableFuture.completedFuture(PushResult.failure("HTTP_503", false));
            }

            @Override
            public CompletableFuture<PushResult> sendTopicDataPush(
                    String topic, Map<String, String> data, String priority, long ttlSeconds) {
                return CompletableFuture.completedFuture(PushResult.failure("HTTP_503", false));
            }
        };
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1002099);

        AppUpdateReleaseAnnouncer announcer = new AppUpdateReleaseAnnouncer(
                enabledProps(1002100, "1.2.100", 0), fcmProps(true), failingGateway, jdbc);

        assertFalse(announcer.announceIfNew());
        verify(jdbc, never()).update(anyString(), anyInt(), anyInt());
    }
}
