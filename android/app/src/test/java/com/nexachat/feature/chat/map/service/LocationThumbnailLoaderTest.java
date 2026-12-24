package com.nexachat.feature.chat.map.service;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.ImageView;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
/** Verifies cache-first hit, tag-guarded recycled row safety, and offline fallback. */
public final class LocationThumbnailLoaderTest {

    @Before
    public void setUp() {
        LocationThumbnailLoader.clear();
    }

    @Test
    public void recycledRowWithChangedTagDoesNotReceiveStaleThumbnail() {
        ImageView target = mock(ImageView.class);
        when(target.getTag()).thenReturn("msg-1|key1", "msg-2|key2");

        List<Runnable> workers = new ArrayList<>();
        List<Runnable> mains = new ArrayList<>();
        Bitmap rendered = mock(Bitmap.class);

        target.setTag("msg-1|key1");
        LocationThumbnailLoader.bind(target, "21.028500,105.854200@16", "msg-1|key1",
                () -> rendered, workers::add, mains::add);

        assertEquals(1, workers.size());
        workers.get(0).run();
        assertEquals(1, mains.size());
        mains.get(0).run();

        verify(target, never()).setImageBitmap(any());
    }

    @Test
    public void failedTileLoadLeavesThumbnailGoneForIconFallback() {
        ImageView target = mock(ImageView.class);
        when(target.getTag()).thenReturn("msg-offline|key");

        List<Runnable> workers = new ArrayList<>();
        List<Runnable> mains = new ArrayList<>();

        LocationThumbnailLoader.bind(target, "10.000000,106.000000@16", "msg-offline|key",
                () -> null, workers::add, mains::add);

        verify(target).setVisibility(View.GONE);
        workers.get(0).run();
        assertEquals(0, mains.size());
        verify(target, never()).setImageBitmap(any());
    }

    @Test
    public void cachedEntryBindsSynchronouslyWithoutSpawningWorker() {
        ImageView first = mock(ImageView.class);
        when(first.getTag()).thenReturn("msg-1|cache");
        Bitmap rendered = mock(Bitmap.class);
        List<Runnable> workers = new ArrayList<>();
        List<Runnable> mains = new ArrayList<>();

        LocationThumbnailLoader.bind(first, "21.000000,105.000000@16", "msg-1|cache",
                () -> rendered, workers::add, mains::add);
        workers.get(0).run();
        mains.get(0).run();
        verify(first).setImageBitmap(rendered);
        verify(first).setVisibility(View.VISIBLE);

        ImageView second = mock(ImageView.class);
        when(second.getTag()).thenReturn("msg-2|cache");
        List<Runnable> secondWorkers = new ArrayList<>();
        LocationThumbnailLoader.bind(second, "21.000000,105.000000@16", "msg-2|cache",
                () -> null, secondWorkers::add, mains::add);

        assertEquals(0, secondWorkers.size());
        verify(second).setImageBitmap(rendered);
        verify(second).setVisibility(View.VISIBLE);
    }

    @Test
    public void clearDropsCachedAndInFlightThumbnails() {
        ImageView first = mock(ImageView.class);
        when(first.getTag()).thenReturn("msg-1|clear");
        Bitmap rendered = mock(Bitmap.class);
        List<Runnable> workers = new ArrayList<>();
        List<Runnable> mains = new ArrayList<>();

        LocationThumbnailLoader.bind(first, "11.000000,106.000000@16", "msg-1|clear",
                () -> rendered, workers::add, mains::add);
        workers.get(0).run();
        mains.get(0).run();
        verify(first).setImageBitmap(rendered);

        ImageView inflight = mock(ImageView.class);
        when(inflight.getTag()).thenReturn("msg-2|clear");
        List<Runnable> inflightWorkers = new ArrayList<>();
        LocationThumbnailLoader.bind(inflight, "12.000000,106.000000@16", "msg-2|clear",
                () -> rendered, inflightWorkers::add, mains::add);

        LocationThumbnailLoader.clear();
        inflightWorkers.get(0).run();

        assertEquals(1, mains.size());
        verify(inflight, never()).setImageBitmap(any());

        ImageView again = mock(ImageView.class);
        when(again.getTag()).thenReturn("msg-1|clear");
        List<Runnable> againWorkers = new ArrayList<>();
        LocationThumbnailLoader.bind(again, "11.000000,106.000000@16", "msg-1|clear",
                () -> null, againWorkers::add, mains::add);
        assertEquals(1, againWorkers.size());
    }
}
