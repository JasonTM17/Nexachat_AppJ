package com.nexachat.social.controller;

import com.nexachat.auth.google.config.GoogleSignInProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.service.SocialSettingsService;
public class SocialConfigControllerTest {

    @Test
    public void configExposesTrimmedGoogleWebClientIdWhenWebAndGoogleSignInAreEnabled() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(true, true, true, null));
        GoogleSignInProperties props = new GoogleSignInProperties(
                true,
                " 123456-abc.apps.googleusercontent.com ",
                null,
                300,
                List.of("123456-android.apps.googleusercontent.com"),
                true,
                null,
                true);
        SocialConfigController controller = new SocialConfigController(settings, props);

        ResponseEntity<SocialSettingsService.PublicConfig> response = controller.config();

        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().googleWebClientId())
                .isEqualTo("123456-abc.apps.googleusercontent.com");
    }


    @Test
    public void configOmitsGoogleWebClientIdWhenBrowserSignInSwitchIsOff() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(true, true, true, null));
        GoogleSignInProperties props = new GoogleSignInProperties(
                true,
                "123456-abc.apps.googleusercontent.com",
                null,
                300,
                List.of("123456-android.apps.googleusercontent.com"),
                true,
                null,
                false);

        assertThat(new SocialConfigController(settings, props).config().getBody().googleWebClientId())
                .isNull();
    }

    @Test
    public void configOmitsGoogleWebClientIdWhenGoogleSignInOrWebIsDisabled() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(true, false, true, null));
        GoogleSignInProperties disabledProps = new GoogleSignInProperties(
                false,
                "123456-abc.apps.googleusercontent.com",
                null,
                300,
                List.of(),
                false,
                null);
        assertThat(new SocialConfigController(settings, disabledProps).config().getBody().googleWebClientId())
                .isNull();

        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(false, false, false, null));
        GoogleSignInProperties enabledProps = new GoogleSignInProperties(
                true,
                "123456-abc.apps.googleusercontent.com",
                null,
                300,
                List.of("123456-android.apps.googleusercontent.com"),
                true,
                null);
        assertThat(new SocialConfigController(settings, enabledProps).config().getBody().googleWebClientId())
                .isNull();
    }

    @Test
    public void configExposesMapsEnabledOnlyWhenWebAndMapsAreEnabled() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(true, true, true, null));
        com.nexachat.maps.config.MapProxyProperties maps = new com.nexachat.maps.config.MapProxyProperties(
                true, null, null, "NexaChat/1.0 (test)", 0, 0, 0L, 0, 0);
        assertThat(new SocialConfigController(settings, null, maps).config().getBody().mapsEnabled()).isTrue();

        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(false, false, false, null));
        assertThat(new SocialConfigController(settings, null, maps).config().getBody().mapsEnabled()).isFalse();
    }

    @Test
    public void configExposesAppUpdateMetadataAndServerDateEvenWhenWebDisabled() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(false, false, false, null));
        AppUpdateProperties props = new AppUpdateProperties(
                true,
                200,
                "1.3.0",
                120,
                "2026-12-01T00:00:00Z",
                15,
                "https://github.com/JasonTM17/nexachat/releases/download/v1.3.0/nexachat-v1.3.0.apk",
                "AABBCCDDEEFF00112233445566778899AABBCCDDEEFF00112233445566778899",
                "Faster video uploads");
        java.time.Clock fixedClock = java.time.Clock.fixed(
                java.time.Instant.parse("2026-12-10T12:00:00Z"),
                java.time.ZoneOffset.UTC);

        ResponseEntity<SocialSettingsService.PublicConfig> response =
                new SocialConfigController(settings, null, null, props, fixedClock).config();

        assertThat(response.getHeaders().getDate()).isEqualTo(fixedClock.millis());
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().appUpdate()).isNotNull();
        assertThat(response.getBody().appUpdate().latestVersionCode()).isEqualTo(200);
        assertThat(response.getBody().appUpdate().gracePeriodDays()).isEqualTo(15);
        assertThat(response.getBody().appUpdate().sha256())
                .isEqualTo("aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899");

        AppUpdateProperties disabled = new AppUpdateProperties(
                false, 200, "1.3.0", 0, "2026-12-01T00:00:00Z", 15, "", "", "");
        assertThat(new SocialConfigController(settings, null, null, disabled, fixedClock)
                .config().getBody().appUpdate()).isNull();
    }

    @Test
    public void configExposesWebPushPublicKeyOnlyWhenWebAndVapidConfigured() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(true, true, true, null));
        var webPush = mock(com.nexachat.notification.webpush.WebPushService.class);
        when(webPush.publicVapidKey()).thenReturn("BP_test_vapid_public_key");

        assertThat(new SocialConfigController(settings, null, null, null, null, webPush)
                .config().getBody().webPushPublicKey()).isEqualTo("BP_test_vapid_public_key");

        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(false, false, false, null));
        assertThat(new SocialConfigController(settings, null, null, null, null, webPush)
                .config().getBody().webPushPublicKey()).isNull();
    }
}
