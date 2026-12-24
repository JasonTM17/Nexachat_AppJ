package com.nexachat.social;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.social.config.AppUpdateWebhookProperties;
import com.nexachat.social.controller.AppUpdateWebhookController;
import com.nexachat.social.service.AppUpdateEmailAnnouncer;
import com.nexachat.social.service.AppUpdateReleaseAnnouncer;
import com.nexachat.social.service.AppUpdateStateService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AppUpdateWebhookControllerTest {

    private static final String SECRET = "webhook-test-secret";
    private static final Instant NOW = Instant.parse("2026-12-23T15:40:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final byte[] VALID_BODY = ("""
            {"latestVersionCode":1002107,"latestVersionName":"1.2.107",\
            "minSupportedVersionCode":0,"releasedAt":"2026-12-23T15:37:45Z",\
            "apkUrl":"https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.107/nexachat-v1.2.107.apk",\
            "sha256":"%s","releaseNotes":"notes"}""".formatted("a".repeat(64)))
            .getBytes(StandardCharsets.UTF_8);

    private AppUpdateWebhookController controller(String secret,
                                                  AppUpdateStateService state,
                                                  AppUpdateReleaseAnnouncer fcm,
                                                  AppUpdateEmailAnnouncer email) {
        var props = new AppUpdateWebhookProperties(
                secret, AppUpdateWebhookProperties.DEFAULT_ALLOWED_APK_URL_PREFIX, 300L);
        return new AppUpdateWebhookController(props, state, fcm, email, new ObjectMapper(), CLOCK);
    }

    @Test
    void returns503WhenSecretUnconfigured() {
        var response = controller("", mock(AppUpdateStateService.class),
                mock(AppUpdateReleaseAnnouncer.class), mock(AppUpdateEmailAnnouncer.class))
                .publish(String.valueOf(NOW.getEpochSecond()), "sha256=deadbeef", VALID_BODY);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
    }

    @Test
    void returns401OnMissingExpiredOrWrongSignature() {
        var state = mock(AppUpdateStateService.class);
        var fcm = mock(AppUpdateReleaseAnnouncer.class);
        var email = mock(AppUpdateEmailAnnouncer.class);
        var ctrl = controller(SECRET, state, fcm, email);

        String validTs = String.valueOf(NOW.getEpochSecond());
        String expiredTs = String.valueOf(NOW.getEpochSecond() - 600);
        String validSig = AppUpdateWebhookController.computeSignature(SECRET, validTs, VALID_BODY);

        assertEquals(HttpStatus.UNAUTHORIZED, ctrl.publish(null, validSig, VALID_BODY).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, ctrl.publish("not-a-number", validSig, VALID_BODY).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, ctrl.publish(expiredTs, validSig, VALID_BODY).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, ctrl.publish(validTs, "sha256=0000", VALID_BODY).getStatusCode());
        verify(state, never()).publishRelease(any());
        verify(fcm, never()).triggerAsync();
        verify(email, never()).triggerAsync();
    }

    @Test
    void returns400OnMalformedJson() {
        var ctrl = controller(SECRET, mock(AppUpdateStateService.class),
                mock(AppUpdateReleaseAnnouncer.class), mock(AppUpdateEmailAnnouncer.class));
        String ts = String.valueOf(NOW.getEpochSecond());
        byte[] bad = "{not-json".getBytes(StandardCharsets.UTF_8);
        String sig = AppUpdateWebhookController.computeSignature(SECRET, ts, bad);

        assertEquals(HttpStatus.BAD_REQUEST, ctrl.publish(ts, sig, bad).getStatusCode());
    }

    @Test
    void returns409WithoutTriggeringAnnouncersForOlderVersion() {
        var state = mock(AppUpdateStateService.class);
        var fcm = mock(AppUpdateReleaseAnnouncer.class);
        var email = mock(AppUpdateEmailAnnouncer.class);
        when(state.publishRelease(any())).thenReturn(
                new AppUpdateStateService.PublishOutcome(false, false, 1002108, "1.2.108", "OLDER_VERSION"));

        var ctrl = controller(SECRET, state, fcm, email);
        String ts = String.valueOf(NOW.getEpochSecond());
        String sig = AppUpdateWebhookController.computeSignature(SECRET, ts, VALID_BODY);

        var response = ctrl.publish(ts, sig, VALID_BODY);
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        verify(fcm, never()).triggerAsync();
        verify(email, never()).triggerAsync();
    }

    @Test
    void returns200AndTriggersFcmAndEmailOnValidSignedRelease() {
        var state = mock(AppUpdateStateService.class);
        var fcm = mock(AppUpdateReleaseAnnouncer.class);
        var email = mock(AppUpdateEmailAnnouncer.class);
        when(state.publishRelease(any())).thenReturn(
                new AppUpdateStateService.PublishOutcome(true, true, 1002107, "1.2.107", "UPDATED"));

        var ctrl = controller(SECRET, state, fcm, email);
        String ts = String.valueOf(NOW.getEpochSecond());
        String sig = AppUpdateWebhookController.computeSignature(SECRET, ts, VALID_BODY);

        var response = ctrl.publish(ts, sig, VALID_BODY);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(true, response.getBody().get("accepted"));
        assertEquals(true, response.getBody().get("updated"));
        verify(fcm).triggerAsync();
        verify(email).triggerAsync();
    }
}
