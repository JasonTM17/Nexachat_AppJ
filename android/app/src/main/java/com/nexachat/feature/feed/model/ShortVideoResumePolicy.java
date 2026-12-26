package com.nexachat.feature.feed.model;

/**
 * Pure resume decision for Shorts returning from background.
 *
 * <p>While a revealed clip's pooled player is still prepared on the active page, the same view
 * and feed epoch are alive, and the app was only briefly backgrounded, {@code onResume} resumes
 * playback in place: no {@code GET /feed/posts/{id}} revalidation, no ExoPlayer rebuild and no
 * re-buffer. Anything else (missing/errored clip, mode switch or recreated view, longer
 * background window) falls back to the validated {@code load()} path. Access denial while
 * playing still arrives through the player's media error callback.
 */
public final class ShortVideoResumePolicy {

    /** Background time after which returning to Shorts revalidates the clip over REST. */
    public static final long RESUME_TTL_MS = 5L * 60L * 1000L;

    private ShortVideoResumePolicy() { }

    /** True when the backgrounded clip can continue on its pooled player without revalidation. */
    public static boolean canResumeInPlace(
            boolean clipVisible,
            boolean activeClipPrepared,
            boolean sameFeedEpoch,
            boolean viewAttached,
            long backgroundedMs) {
        return clipVisible
                && activeClipPrepared
                && sameFeedEpoch
                && viewAttached
                && backgroundedMs >= 0L
                && backgroundedMs <= RESUME_TTL_MS;
    }
}
