package com.nexachat.social;

import com.nexachat.auth.google.GoogleSignInProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SocialConfigControllerTest {

    @Test
    void configExposesTrimmedGoogleWebClientIdWhenWebAndGoogleSignInAreEnabled() {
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
    void configOmitsGoogleWebClientIdWhenBrowserSignInSwitchIsOff() {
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
    void configOmitsGoogleWebClientIdWhenGoogleSignInOrWebIsDisabled() {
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
    void configExposesMapsEnabledOnlyWhenWebAndMapsAreEnabled() {
        SocialSettingsService settings = mock(SocialSettingsService.class);
        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(true, true, true, null));
        com.nexachat.maps.MapProxyProperties maps = new com.nexachat.maps.MapProxyProperties(
                true, null, null, "NexaChat/1.0 (test)", 0, 0, 0L, 0, 0);
        assertThat(new SocialConfigController(settings, null, maps).config().getBody().mapsEnabled()).isTrue();

        when(settings.publicConfig()).thenReturn(
                new SocialSettingsService.PublicConfig(false, false, false, null));
        assertThat(new SocialConfigController(settings, null, maps).config().getBody().mapsEnabled()).isFalse();
    }
}
