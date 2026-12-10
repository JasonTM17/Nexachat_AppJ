package com.nexachat.core.media;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.widget.ImageView;
import com.nexachat.R;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import org.mockito.Mockito;

public final class BlurHashTagRaceTest {

    @Test
    public void markFullResReadyInvalidatesLateBlurHashOverwriteAndRebindsBumpToken() {
        Map<Integer, Object> keyedTags = new HashMap<>();
        ImageView view = mock(ImageView.class);
        Mockito.doAnswer(inv -> {
            keyedTags.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(view).setTag(Mockito.anyInt(), Mockito.any());
        when(view.getTag(Mockito.anyInt())).thenAnswer(inv -> keyedTags.get(inv.getArgument(0)));

        long first = BlurHashCache.beginRequest(view);
        assertTrue(first > 0L);

        BlurHashCache.markFullResReady(view, first);
        assertEqualsNegativeToken(keyedTags.get(R.id.tag_blurhash_token), first);

        // A stale in-flight completion for an earlier request sees negative token -> rejected.
        assertFalse(BlurHashCache.isCurrent(view, "LEHV6nWB2yk8pyo0adR*.7kCMdnj", first, true));

        // Recycling the view starts a fresh token distinct from the previous one.
        long second = BlurHashCache.beginRequest(view);
        assertNotEquals(first, second);
        assertTrue(second > first);
    }

    private static void assertEqualsNegativeToken(Object actual, long positive) {
        assertTrue(actual instanceof Long l && l == -positive);
    }
}
