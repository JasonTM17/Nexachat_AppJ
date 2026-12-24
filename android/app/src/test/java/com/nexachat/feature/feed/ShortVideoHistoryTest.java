package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import com.nexachat.feature.feed.model.ShortVideoFeedPolicy.FeedMode;
import org.junit.Test;
import com.nexachat.feature.feed.model.ShortVideoFeedPolicy;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.ui.ShortVideoFragment;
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

    @Test
    public void defaultsToForYouWithThePublicEmptyMessage() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        assertEquals(FeedMode.FOR_YOU, history.mode);
        assertEquals(R.string.short_video_empty, history.emptyStatus());
        history.recordPage(null, null);
        assertTrue(history.isEmptyFeed());
        assertTrue(history.hasLoadedPage());
        assertEquals(R.string.short_video_empty, history.exhaustedStatus());
    }

    @Test
    public void followingEmptyPageUsesFollowingCopyAndExhaustsAtNullCursor() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        history.resetForMode(FeedMode.FOLLOWING);
        history.recordPage(null, null);

        assertEquals(FeedMode.FOLLOWING, history.mode);
        assertFalse(history.canLoadMore);
        assertTrue(history.isEmptyFeed());
        assertEquals(R.string.short_video_empty_following, history.emptyStatus());
        assertEquals(R.string.short_video_empty_following, history.exhaustedStatus());
        assertTrue(ShortVideoFeedPolicy.showsFollowingEmptyAction(
                history.mode, history.hasLoadedPage(), !history.ids.isEmpty()));
    }

    @Test
    public void launchResolutionMarkerStartsUnresolvedAndSurvivesModeReset() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        assertFalse(history.launchResolved);
        history.launchResolved = true;
        history.resetForMode(FeedMode.FOLLOWING);
        assertTrue("switching tabs must not make the one-shot deep link fresh again",
                history.launchResolved);
        assertEquals(FeedMode.FOLLOWING, history.mode);
    }

    @Test
    public void switchingModesClearsClipsCursorAndLoadedPageMarkers() {
        ShortVideoFragment.ClipHistory history = new ShortVideoFragment.ClipHistory();
        history.ids.add("940c06e9-3d31-42c9-90d6-a2565912d3e9");
        history.posts.add(new FeedRepository.Post(
                "940c06e9-3d31-42c9-90d6-a2565912d3e9",
                new FeedRepository.Author("a1", "An", null),
                "caption", null,
                new FeedRepository.Video("/api/v1/feed/videos/940c06e9-3d31-42c9-90d6-a2565912d3e9",
                        "video/mp4", 10_000),
                null, null, 0, java.util.List.of(), false));
        history.recordPage(null, "cursor-2");
        history.resetForMode(FeedMode.FOLLOWING);
        history.resetForMode(FeedMode.FOR_YOU);

        assertEquals(FeedMode.FOR_YOU, history.mode);
        assertTrue(history.ids.isEmpty());
        assertTrue(history.posts.isEmpty());
        assertTrue(history.canLoadMore);
        assertFalse(history.hasLoadedPage());
        assertFalse(history.isEmptyFeed());
        assertEquals(R.string.short_video_unavailable, history.exhaustedStatus());
    }
}
