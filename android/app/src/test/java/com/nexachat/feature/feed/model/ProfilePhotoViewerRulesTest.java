package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.feed.model.ProfilePhotoViewerRules.GalleryPhoto;
import com.nexachat.feature.feed.model.ProfilePhotoViewerRules.LoadPhase;
import com.nexachat.feature.feed.model.ProfilePhotoViewerRules.LoadState;
import com.nexachat.feature.feed.model.ProfilePhotoViewerRules.PhotoKind;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.Test;
/** Pure policy tests for the fullscreen profile cover/avatar photo viewer. */
public final class ProfilePhotoViewerRulesTest {

    private static final String ORIGIN = "https://api.nexachat.test";
    private static final Function<String, String> RESOLVER = path -> {
        if (path == null || path.isBlank()) {
            return null;
        }
        if (path.startsWith("/")) {
            return ORIGIN + path;
        }
        if (path.startsWith(ORIGIN + "/")) {
            return path;
        }
        return null; // off-origin / non-http schemes are rejected like AppConfig
    };

    @Test
    public void buildGalleryResolvesCoverThenAvatarAndDropsUnusablePaths() {
        List<GalleryPhoto> both = ProfilePhotoViewerRules.buildGallery(
                "/api/v1/files/cover.jpg", "/api/v1/files/avatar.jpg", RESOLVER);
        assertEquals(2, both.size());
        assertEquals(new GalleryPhoto(PhotoKind.COVER, ORIGIN + "/api/v1/files/cover.jpg"), both.get(0));
        assertEquals(new GalleryPhoto(PhotoKind.AVATAR, ORIGIN + "/api/v1/files/avatar.jpg"), both.get(1));

        List<GalleryPhoto> coverOnly = ProfilePhotoViewerRules.buildGallery(
                "/api/v1/files/cover.jpg", null, RESOLVER);
        assertEquals(List.of(new GalleryPhoto(PhotoKind.COVER, ORIGIN + "/api/v1/files/cover.jpg")), coverOnly);

        List<GalleryPhoto> avatarOnly = ProfilePhotoViewerRules.buildGallery(
                "  ", ORIGIN + "/api/v1/files/avatar.jpg", RESOLVER);
        assertEquals(List.of(new GalleryPhoto(PhotoKind.AVATAR, ORIGIN + "/api/v1/files/avatar.jpg")), avatarOnly);

        assertTrue(ProfilePhotoViewerRules.buildGallery(null, null, RESOLVER).isEmpty());
        assertTrue(ProfilePhotoViewerRules.buildGallery("", "   ", RESOLVER).isEmpty());
        assertTrue("off-origin URLs are dropped",
                ProfilePhotoViewerRules.buildGallery("https://evil.example/x.jpg", "file:///x.jpg", RESOLVER).isEmpty());
    }

    @Test
    public void blankInputsNeverInvokeTheResolver() {
        AtomicInteger calls = new AtomicInteger();
        Function<String, String> counting = path -> {
            calls.incrementAndGet();
            return RESOLVER.apply(path);
        };
        assertTrue(ProfilePhotoViewerRules.buildGallery(null, "", counting).isEmpty());
        assertTrue(ProfilePhotoViewerRules.buildGallery("   ", null, counting).isEmpty());
        assertEquals(0, calls.get());
        assertFalse(ProfilePhotoViewerRules.canOpen(null, counting));
        assertFalse(ProfilePhotoViewerRules.canOpen(" ", counting));
        assertEquals(0, calls.get());
        assertTrue(ProfilePhotoViewerRules.canOpen("/api/v1/files/a.jpg", counting));
        assertEquals(1, calls.get());
        assertFalse("resolver returning blank counts as missing",
                ProfilePhotoViewerRules.canOpen("/api/v1/files/a.jpg", path -> " "));
    }

    @Test
    public void startIndexOpensTheTappedPhotoOrFailsWhenItIsNotInTheGallery() {
        List<GalleryPhoto> both = ProfilePhotoViewerRules.buildGallery(
                "/cover.jpg", "/avatar.jpg", RESOLVER);
        assertEquals(0, ProfilePhotoViewerRules.startIndex(both, PhotoKind.COVER));
        assertEquals(1, ProfilePhotoViewerRules.startIndex(both, PhotoKind.AVATAR));

        List<GalleryPhoto> avatarOnly = ProfilePhotoViewerRules.buildGallery(null, "/avatar.jpg", RESOLVER);
        assertEquals(0, ProfilePhotoViewerRules.startIndex(avatarOnly, PhotoKind.AVATAR));
        assertEquals("tapping a photo that is not in the gallery is a no-op",
                -1, ProfilePhotoViewerRules.startIndex(avatarOnly, PhotoKind.COVER));

        assertEquals(-1, ProfilePhotoViewerRules.startIndex(List.of(), PhotoKind.AVATAR));
        assertEquals(-1, ProfilePhotoViewerRules.startIndex(both, null));
    }

    @Test
    public void pageBoundsCaptionAndCounterCopyStayQuietForSinglePhoto() {
        assertEquals(0, ProfilePhotoViewerRules.clampPage(-3, 2));
        assertEquals(1, ProfilePhotoViewerRules.clampPage(1, 2));
        assertEquals(1, ProfilePhotoViewerRules.clampPage(99, 2));
        assertEquals(0, ProfilePhotoViewerRules.clampPage(2, 0));

        assertEquals("1 / 2", ProfilePhotoViewerRules.counterLabel(0, 2));
        assertEquals("2 / 2", ProfilePhotoViewerRules.counterLabel(1, 2));
        assertEquals("", ProfilePhotoViewerRules.counterLabel(0, 1));
        assertEquals("", ProfilePhotoViewerRules.counterLabel(0, 0));

        assertEquals("Nguyen Tien Son", ProfilePhotoViewerRules.captionTitle("  Nguyen Tien Son  "));
        assertEquals("", ProfilePhotoViewerRules.captionTitle(null));
        assertEquals("", ProfilePhotoViewerRules.captionTitle("   "));

        List<GalleryPhoto> gallery = new ArrayList<>();
        gallery.add(new GalleryPhoto(PhotoKind.COVER, ORIGIN + "/c.jpg"));
        gallery.add(new GalleryPhoto(PhotoKind.AVATAR, ORIGIN + "/a.jpg"));
        assertEquals(gallery.get(0), gallery.get(0));
        assertFalse(gallery.get(0).equals(gallery.get(1)));
        assertFalse(gallery.get(0).equals(null));
        assertFalse(gallery.get(0).equals("cover"));
        assertEquals(gallery.get(0).hashCode(), new GalleryPhoto(PhotoKind.COVER, ORIGIN + "/c.jpg").hashCode());
        assertTrue(gallery.get(0).toString().contains("COVER"));
    }

    @Test
    public void loadStateFollowsLoadingLoadedErrorAndRetryTransitions() {
        LoadState state = new LoadState();
        assertEquals(LoadPhase.LOADING, state.phase());
        assertFalse(state.canRetry());

        long first = state.beginLoad();
        assertTrue(state.isCurrent(first));
        assertEquals(LoadPhase.LOADING, state.phase());
        assertTrue(state.succeed(first));
        assertEquals(LoadPhase.LOADED, state.phase());
        assertFalse(state.canRetry());

        long second = state.beginLoad();
        assertTrue(state.fail(second));
        assertEquals(LoadPhase.ERROR, state.phase());
        assertTrue("error state offers retry", state.canRetry());
    }

    @Test
    public void staleCallbacksFromSupersededRequestsAreIgnored() {
        LoadState state = new LoadState();
        long oldRequest = state.beginLoad();
        long retry = state.beginLoad();
        assertFalse(state.succeed(oldRequest));
        assertFalse(state.fail(oldRequest));
        assertEquals(LoadPhase.LOADING, state.phase());

        assertTrue(state.fail(retry));
        assertEquals(LoadPhase.ERROR, state.phase());
        assertFalse("stale success cannot clear a visible error", state.succeed(oldRequest));
        assertEquals(LoadPhase.ERROR, state.phase());
        assertTrue(state.canRetry());

        long retryAfterError = state.beginLoad();
        assertEquals(LoadPhase.LOADING, state.phase());
        assertFalse(state.canRetry());
        assertFalse(state.fail(retry));
        assertTrue(state.succeed(retryAfterError));
        assertEquals(LoadPhase.LOADED, state.phase());

        state.reset();
        assertFalse(state.isCurrent(retryAfterError));
        assertEquals(LoadPhase.LOADING, state.phase());
    }
}
