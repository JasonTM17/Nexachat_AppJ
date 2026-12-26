package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/** Resume-vs-reload matrix for Shorts returning from background. */
public final class ShortVideoResumePolicyTest {

    @Test
    public void visiblePreparedClipInSameEpochWithinTtlResumesInPlace() {
        assertTrue(ShortVideoResumePolicy.canResumeInPlace(true, true, true, true, 0L));
        assertTrue(ShortVideoResumePolicy.canResumeInPlace(
                true, true, true, true, ShortVideoResumePolicy.RESUME_TTL_MS));
        assertTrue("the TTL is five minutes", ShortVideoResumePolicy.RESUME_TTL_MS == 5L * 60L * 1000L);
    }

    @Test
    public void missingOrUnrevealedClipFallsBackToValidatedLoad() {
        assertFalse("empty/loading state has no clip to resume",
                ShortVideoResumePolicy.canResumeInPlace(false, true, true, true, 1_000L));
        assertFalse("the active clip is no longer prepared (reset, evicted or errored)",
                ShortVideoResumePolicy.canResumeInPlace(true, false, true, true, 1_000L));
    }

    @Test
    public void recreatedViewOrChangedFeedEpochFallsBackToValidatedLoad() {
        assertFalse("view was destroyed/recreated (navigation, rotation, process death)",
                ShortVideoResumePolicy.canResumeInPlace(true, true, true, false, 1_000L));
        assertFalse("feed mode switch advanced the epoch",
                ShortVideoResumePolicy.canResumeInPlace(true, true, false, true, 1_000L));
    }

    @Test
    public void missedPauseTimestampOrExpiredBackgroundWindowFallsBackToValidatedLoad() {
        assertFalse("no onPause timestamp was recorded",
                ShortVideoResumePolicy.canResumeInPlace(true, true, true, true, -1L));
        assertFalse(ShortVideoResumePolicy.canResumeInPlace(
                true, true, true, true, ShortVideoResumePolicy.RESUME_TTL_MS + 1L));
        assertFalse("negative elapsed time is treated as stale",
                ShortVideoResumePolicy.canResumeInPlace(true, true, true, true, -5_000L));
    }
}
