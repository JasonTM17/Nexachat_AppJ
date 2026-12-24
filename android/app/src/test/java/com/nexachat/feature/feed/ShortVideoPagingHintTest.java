package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import com.nexachat.R;
import org.junit.Test;
import com.nexachat.feature.feed.ui.ShortVideoFragment;
public final class ShortVideoPagingHintTest {
    @Test
    public void visibleStageDescribesEachAvailableDirection() {
        assertEquals(R.string.short_video_swipe_next, ShortVideoFragment.swipeHint(true, false, true));
        assertEquals(R.string.short_video_swipe_previous, ShortVideoFragment.swipeHint(true, true, false));
        assertEquals(R.string.short_video_swipe_hint, ShortVideoFragment.swipeHint(true, true, true));
    }

    @Test
    public void hiddenOrImmovableStageDoesNotAdvertiseSwipes() {
        assertEquals(0, ShortVideoFragment.swipeHint(false, true, true));
        assertEquals(0, ShortVideoFragment.swipeHint(true, false, false));
    }
}
