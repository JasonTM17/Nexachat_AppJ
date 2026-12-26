package com.nexachat.social.controller;

import com.nexachat.auth.google.config.GoogleSignInProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.time.Clock;
import com.nexachat.notification.webpush.WebPushService;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.service.AppUpdateStateService;
import com.nexachat.social.service.SocialSettingsService;
/**
 * Anonymous bootstrap for the web Social page: the effective feature switches,
 * the currently published bilingual announcement (or {@code null} when nothing
 * is live), and the public OAuth web client ID when Google sign-in is enabled.
 * This is the only {@code /api/social/v1} route that stays open while the
 * surface is disabled — the page must be able to learn that it is disabled —
 * and it deliberately projects no revision numbers, draft copy, or identities.
 * The answer is never cacheable: a flag flip or takedown must be visible on the
 * next read.
 */
@RestController
public class SocialConfigController {

    private final SocialSettingsService settings;
    private final GoogleSignInProperties googleSignIn;
    private final com.nexachat.maps.config.MapProxyProperties maps;
    private final AppUpdateProperties appUpdate;
    private final @Nullable AppUpdateStateService appUpdateState;
    private final @Nullable WebPushService webPushService;
    private final Clock clock;

    public SocialConfigController(SocialSettingsService settings) {
        this(settings, null, null, null, null, null, Clock.systemUTC());
    }

    public SocialConfigController(SocialSettingsService settings, GoogleSignInProperties googleSignIn) {
        this(settings, googleSignIn, null, null, null, null, Clock.systemUTC());
    }

    public SocialConfigController(SocialSettingsService settings, GoogleSignInProperties googleSignIn,
                                  com.nexachat.maps.config.MapProxyProperties maps) {
        this(settings, googleSignIn, maps, null, null, null, Clock.systemUTC());
    }

    public SocialConfigController(SocialSettingsService settings,
                                  @Nullable GoogleSignInProperties googleSignIn,
                                  @Nullable com.nexachat.maps.config.MapProxyProperties maps,
                                  @Nullable AppUpdateProperties appUpdate) {
        this(settings, googleSignIn, maps, appUpdate, null, null, Clock.systemUTC());
    }

    public SocialConfigController(SocialSettingsService settings,
                                  @Nullable GoogleSignInProperties googleSignIn,
                                  @Nullable com.nexachat.maps.config.MapProxyProperties maps,
                                  @Nullable AppUpdateProperties appUpdate,
                                  @Nullable AppUpdateStateService appUpdateState) {
        this(settings, googleSignIn, maps, appUpdate, appUpdateState, null, Clock.systemUTC());
    }

    @Autowired
    public SocialConfigController(SocialSettingsService settings,
                                  @Nullable GoogleSignInProperties googleSignIn,
                                  @Nullable com.nexachat.maps.config.MapProxyProperties maps,
                                  @Nullable AppUpdateProperties appUpdate,
                                  @Nullable AppUpdateStateService appUpdateState,
                                  @Nullable WebPushService webPushService) {
        this(settings, googleSignIn, maps, appUpdate, appUpdateState, webPushService, Clock.systemUTC());
    }

    public SocialConfigController(SocialSettingsService settings,
                           @Nullable GoogleSignInProperties googleSignIn,
                           @Nullable com.nexachat.maps.config.MapProxyProperties maps,
                           @Nullable AppUpdateProperties appUpdate,
                           Clock clock) {
        this(settings, googleSignIn, maps, appUpdate, null, null, clock);
    }

    public SocialConfigController(SocialSettingsService settings,
                           @Nullable GoogleSignInProperties googleSignIn,
                           @Nullable com.nexachat.maps.config.MapProxyProperties maps,
                           @Nullable AppUpdateProperties appUpdate,
                           @Nullable AppUpdateStateService appUpdateState,
                           @Nullable WebPushService webPushService,
                           Clock clock) {
        this.settings = settings;
        this.googleSignIn = googleSignIn;
        this.maps = maps;
        this.appUpdate = appUpdate;
        this.appUpdateState = appUpdateState;
        this.webPushService = webPushService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @GetMapping("/api/social/v1/config")
    public ResponseEntity<SocialSettingsService.PublicConfig> config() {
        SocialSettingsService.PublicConfig base = settings.publicConfig();
        String googleWebClientId = base.webEnabled()
                && googleSignIn != null
                && googleSignIn.enabled()
                && googleSignIn.webSigninEnabled()
                && googleSignIn.webClientId() != null
                && !googleSignIn.webClientId().isBlank()
                ? googleSignIn.webClientId().trim()
                : null;
        boolean mapsEnabled = base.webEnabled() && maps != null && maps.enabled();
        SocialSettingsService.AppUpdateInfo updateInfo = appUpdateState != null
                ? appUpdateState.currentAppUpdate()
                : (appUpdate == null ? null : appUpdate.toPublicInfo());
        String webPushPublicKey = base.webEnabled() && webPushService != null
                ? webPushService.publicVapidKey()
                : null;
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .headers(headers -> headers.setDate(clock.millis()))
                .body(new SocialSettingsService.PublicConfig(
                        base.webEnabled(),
                        base.videoUploadsEnabled(),
                        base.shortVideosVisible(),
                        base.announcement(),
                        googleWebClientId,
                        mapsEnabled,
                        updateInfo,
                        webPushPublicKey));
    }
}
