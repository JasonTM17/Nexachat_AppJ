package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.R;
import org.junit.Test;

public final class ShortVideoHistoryTest {
    @Test
    public void successfulEmptyFeedRetainsItsStatusOnResume() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        history.recordPage(null, null);

        assertFalse(history.canLoadMore);
        assertEquals(R.string.short_video_empty, history.exhaustedStatus());
    }

    @Test
    public void invalidLinkRemainsUnavailableEvenAfterAnEmptyFeed() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        history.recordPage(null, null);
        history.rejectInvalidLink();

        assertFalse(history.canLoadMore);
        assertEquals(R.string.short_video_unavailable, history.exhaustedStatus());
    }

    @Test
    public void newHistoryStartsMutedUntilTheViewerUnmutes() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        assertTrue(history.muted);
    }

    @Test
    public void remainingPageCanBeLoadedAndKnownClipIsNotAnEmptyFeed() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        history.recordPage(null, "next");
        assertTrue(history.canLoadMore);

        history.ids.add("940c06e9-3d31-42c9-90d6-a2565912d3e9");
        history.recordPage("next", "next");
        assertFalse(history.canLoadMore);
        assertEquals(R.string.short_video_unavailable, history.exhaustedStatus());
    }
}
