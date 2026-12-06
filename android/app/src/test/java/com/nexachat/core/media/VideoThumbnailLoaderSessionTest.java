package com.nexachat.core.media;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import android.widget.ImageView;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class VideoThumbnailLoaderSessionTest {
    private static final String URL = "https://example.test/video.mp4";
    private final Deque<Runnable> worker = new ArrayDeque<>();
    private final Deque<Runnable> main = new ArrayDeque<>();

    @Before
    public void setUp() {
        VideoThumbnailLoader.clear();
    }

    @After
    public void tearDown() {
        VideoThumbnailLoader.clear();
    }

    @Test
    public void decodeCompletingAfterClearCannotRefillCacheOrRender() {
        ImageView originalTarget = target();
        Bitmap oldFrame = mock(Bitmap.class);
        load(originalTarget, () -> {
            VideoThumbnailLoader.clear();
            return oldFrame;
        });
        worker.removeFirst().run();
        assertTrue(main.isEmpty());
        verify(originalTarget, never()).setImageBitmap(oldFrame);

        ImageView freshTarget = target();
        Bitmap freshFrame = mock(Bitmap.class);
        load(freshTarget, () -> freshFrame);
        worker.removeFirst().run();
        main.removeFirst().run();
        verify(freshTarget).setImageBitmap(freshFrame);

        ImageView cachedTarget = target();
        load(cachedTarget, VideoThumbnailLoaderSessionTest::unexpectedDecode);
        assertTrue(worker.isEmpty());
        verify(cachedTarget).setImageBitmap(freshFrame);
        verify(cachedTarget, never()).setImageBitmap(oldFrame);
    }

    @Test
    public void postedCallbackCannotRenderAfterClear() {
        ImageView originalTarget = target();
        Bitmap oldFrame = mock(Bitmap.class);
        load(originalTarget, () -> oldFrame);
        worker.removeFirst().run();
        VideoThumbnailLoader.clear();
        main.removeFirst().run();
        verify(originalTarget, never()).setImageBitmap(oldFrame);

        ImageView freshTarget = target();
        Bitmap freshFrame = mock(Bitmap.class);
        load(freshTarget, () -> freshFrame);
        worker.removeFirst().run();
        main.removeFirst().run();
        verify(freshTarget).setImageBitmap(freshFrame);
    }

    @Test
    public void queuedDecodeIsSkippedAfterClear() {
        ImageView originalTarget = target();
        load(originalTarget, VideoThumbnailLoaderSessionTest::unexpectedDecode);
        VideoThumbnailLoader.clear();
        worker.removeFirst().run();
        assertTrue(main.isEmpty());
    }

    @Test
    public void recycledTargetIsNotUpdated() {
        ImageView recycledTarget = target();
        Bitmap frame = mock(Bitmap.class);
        load(recycledTarget, () -> frame);
        worker.removeFirst().run();
        when(recycledTarget.getTag()).thenReturn("different-url");
        main.removeFirst().run();
        verify(recycledTarget, never()).setImageBitmap(frame);
    }

    private static ImageView target() {
        ImageView target = mock(ImageView.class);
        when(target.getTag()).thenReturn(URL);
        return target;
    }

    private void load(ImageView target, Supplier<Bitmap> decoder) {
        VideoThumbnailLoader.load(target, URL, decoder, worker::addLast, main::addLast);
    }

    private static Bitmap unexpectedDecode() {
        throw new AssertionError("No decode should be scheduled");
    }
}
