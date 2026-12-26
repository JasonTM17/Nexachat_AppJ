package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/**
 * A2 contract: Shorts stops resetting the player pool on pause and reloading/revalidating the
 * clip on resume. Returning from background resumes the prepared player in place; destroy/
 * navigation still releases every pooled player.
 */
public final class ShortVideoResumeInPlaceContractTest {

    @Test
    public void pauseStopsPlaybackWithoutResettingThePoolOrClearingTheClip() throws Exception {
        String fragment = read("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String pause = methodBody(fragment, "@Override public void onPause()");
        assertTrue("backgrounding must pause the active pooled player", pause.contains("pool.pauseBackground();"));
        assertFalse("onPause must not reset every pooled player", pause.contains("pool.reset()"));
        assertFalse("onPause must not clear the revealed clip/chrome", pause.contains("clearClip("));
        assertFalse("onPause must not schedule a full load", pause.contains("load()"));
        assertTrue("transient work is still cancelled on pause", pause.contains("cancelSelectionValidation();"));
        assertTrue(pause.contains("requests.clear();"));
        assertTrue("the background timestamp seeds the resume TTL", pause.contains("pausedAtElapsedMs = "));
        assertTrue(pause.contains("pausedFeedEpoch = feedEpoch.current();"));
    }

    @Test
    public void resumeUsesThePreparedPlayerWhenEligibleAndReloadsOnlyAsFallback() throws Exception {
        String fragment = read("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String resume = methodBody(fragment, "@Override public void onResume()");
        assertTrue("resume must decide through the pure resume policy",
                fragment.contains("ShortVideoResumePolicy.canResumeInPlace("));
        assertTrue("resume-in-place is attempted before load()", resume.contains("resumePlaybackInPlace()"));
        assertTrue(resume.contains("canResumePlaybackInPlace()"));
        assertTrue("fallback keeps the validated load path", resume.contains("load();"));
        assertFalse("onResume must not call validateSelected() directly", resume.contains("validateSelected()"));
        assertFalse("onResume must not fetch the post directly", resume.contains("getPost("));

        String decision = methodBody(fragment, "private boolean canResumePlaybackInPlace()");
        assertTrue("hidden fragment must not resume playback off-screen", decision.contains("isHidden()"));
        assertTrue(decision.contains("pool.isActivePrepared(post.id(), url)"));
        assertTrue(decision.contains("pausedFeedEpoch == feedEpoch.current()"));
        assertTrue(decision.contains("ShortVideoResumePolicy.canResumeInPlace("));
        assertFalse("resume decision performs no HTTP", decision.contains("getPost("));

        String inPlace = methodBody(fragment, "private boolean resumePlaybackInPlace()");
        assertTrue(inPlace.contains("pool.resumeActive()"));
        assertFalse("resume-in-place must not revalidate over HTTP", inPlace.contains("validateSelected()"));
        assertFalse("resume-in-place must not fetch the post", inPlace.contains("getPost("));
        assertFalse("resume-in-place must not rebuild/reset the pool", inPlace.contains("onActiveChanged("));
        assertTrue("resume-in-place restarts the scrubber tick", inPlace.contains("scrubberHandler.post(scrubberTick)"));
    }

    @Test
    public void destroyStillReleasesEveryPooledPlayerAndClearsResumeState() throws Exception {
        String fragment = read("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String destroy = methodBody(fragment, "@Override public void onDestroyView()");
        assertTrue("navigation away/destroy must release all pooled players",
                destroy.contains("pool.release();"));
        assertTrue(destroy.contains("pausedAtElapsedMs = -1L;"));
        assertTrue(destroy.contains("pausedFeedEpoch = -1;"));
        assertTrue("mode switch still resets the pool through clearClip", fragment.contains("pool.reset();"));
        String switchBody = methodBody(fragment, "private void switchFeedMode(");
        assertTrue(switchBody.contains("clearClip(R.string.short_video_loading);"));
        assertTrue(switchBody.contains("load();"));
    }

    @Test
    public void poolAndControllerResumeInPlaceWithoutRebuildingOrRePreparing() throws Exception {
        String pool = read("com/nexachat/feature/feed/model/ShortVideoPlayerPool.java");
        String pause = methodBody(pool, "public void pauseBackground()");
        assertTrue(pause.contains("active.controller.pause();"));
        assertFalse(pause.contains("release"));
        assertTrue(pool.contains("public boolean isActivePrepared("));
        String resumeActive = methodBody(pool, "public boolean resumeActive()");
        assertTrue(resumeActive.contains("active.controller.isPreparedFor(active.postId, active.url)"));
        assertTrue(resumeActive.contains("active.controller.hasError()"));
        assertTrue(resumeActive.contains("active.controller.resume()"));
        assertTrue("a detached slot is re-attached through the prepared activate() path",
                resumeActive.contains("activate(slot, active);"));
        assertFalse("resumeActive never creates a new player", resumeActive.contains("createClip("));

        String controller = read("com/nexachat/feature/feed/service/FeedVideoController.java");
        String resume = methodBody(controller, "public boolean resume()");
        assertTrue(resume.contains("setPlayWhenReady(true);"));
        assertTrue(resume.contains("RESTART_POSITION_THRESHOLD_MS"));
        assertTrue(resume.contains("restartOnActivate"));
        assertFalse("controller.resume must not reset the media item", resume.contains("setMediaUrl("));
        assertFalse("controller.resume must not re-prepare", resume.contains("prepare("));
        assertFalse("controller.resume must not rebuild the player", resume.contains("ensurePlayer("));
        assertFalse("controller.resume must not release the player", resume.contains("release("));
    }

    /** Extracts the balanced-brace method body that follows {@code signature}. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue("Missing method " + signature, start >= 0);
        int open = source.indexOf('{', start + signature.length());
        assertTrue("Missing body for " + signature, open >= 0);
        int depth = 0;
        boolean inString = false;
        boolean inChar = false;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (inString) {
                if (c == '\\') i++;
                else if (c == '"') inString = false;
                continue;
            }
            if (inChar) {
                if (c == '\\') i++;
                else if (c == '\'') inChar = false;
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(open, i + 1);
                }
            }
        }
        throw new AssertionError("Unbalanced body for " + signature);
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
