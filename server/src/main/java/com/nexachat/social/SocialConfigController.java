package com.nexachat.social;

import com.nexachat.auth.google.GoogleSignInProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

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
    private final com.nexachat.maps.MapProxyProperties maps;

    public SocialConfigController(SocialSettingsService settings) {
        this(settings, null, null);
    }

    public SocialConfigController(SocialSettingsService settings, GoogleSignInProperties googleSignIn) {
        this(settings, googleSignIn, null);
    }

    @Autowired
    public SocialConfigController(SocialSettingsService settings, GoogleSignInProperties googleSignIn,
                                  com.nexachat.maps.MapProxyProperties maps) {
        this.settings = settings;
        this.googleSignIn = googleSignIn;
        this.maps = maps;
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
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new SocialSettingsService.PublicConfig(
                        base.webEnabled(),
                        base.videoUploadsEnabled(),
                        base.shortVideosVisible(),
                        base.announcement(),
                        googleWebClientId,
                        mapsEnabled));
    }
}
