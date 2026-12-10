package com.nexachat.core.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

public final class VideoCompressorTest {

    private File tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("nexa-video-comp-test").toFile();
    }

    @Test
    public void shouldFastPathChecksResolutionSizeAndMime() {
        assertTrue(VideoCompressor.shouldFastPath(
                new VideoCompressor.VideoProbe(720, 1280, 1_500_000L, "video/mp4", 7_000L)));
        assertTrue(VideoCompressor.shouldFastPath(
                new VideoCompressor.VideoProbe(1280, 720, VideoCompressor.FAST_PATH_MAX_BYTES, "video/mp4", 7_000L)));
        assertFalse(VideoCompressor.shouldFastPath(
                new VideoCompressor.VideoProbe(1080, 1920, 1_500_000L, "video/mp4", 7_000L)));
        assertFalse(VideoCompressor.shouldFastPath(
                new VideoCompressor.VideoProbe(720, 1280, VideoCompressor.FAST_PATH_MAX_BYTES + 1L, "video/mp4", 7_000L)));
        assertFalse(VideoCompressor.shouldFastPath(
                new VideoCompressor.VideoProbe(720, 1280, 1_000_000L, "video/quicktime", 7_000L)));
        assertFalse(VideoCompressor.shouldFastPath(null));
    }

    @Test
    public void fastPathCopiesWithoutInvokingTranscoder() throws Exception {
        Uri uri = Mockito.mock(Uri.class);
        AtomicInteger transcodeCalls = new AtomicInteger();
        AtomicInteger copyCalls = new AtomicInteger();
        VideoCompressor compressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(@NonNull Uri sourceUri) {
                return new VideoCompressor.VideoProbe(720, 1280, 1_000_000L, "video/mp4", 5_000L);
            }

            @Override
            public void transcode(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    @Nullable VideoCompressor.ProgressCallback onProgress) {
                transcodeCalls.incrementAndGet();
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                copyCalls.incrementAndGet();
                Files.write(destinationFile.toPath(), new byte[] {0, 0, 0, 16, 'f', 't', 'y', 'p'});
            }
        }, tempDir);

        VideoCompressor.Result result = compressor.compress(uri, 4L * 1024L * 1024L, null);
        assertEquals(0, transcodeCalls.get());
        assertEquals(1, copyCalls.get());
        assertFalse(result.compressed());
        assertEquals(Long.valueOf(5_000L), result.durationMs());
        assertTrue(result.file().exists());
        assertTrue(result.file().delete());
    }

    @Test
    public void transcodesLargeOr1080pClipAndFallsBackOnlyWithinLimit() throws Exception {
        Uri uri = Mockito.mock(Uri.class);
        AtomicInteger transcodeCalls = new AtomicInteger();
        VideoCompressor compressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(@NonNull Uri sourceUri) {
                return new VideoCompressor.VideoProbe(1080, 1920, 12_000_000L, "video/mp4", 7_000L);
            }

            @Override
            public void transcode(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                transcodeCalls.incrementAndGet();
                if (onProgress != null) {
                    onProgress.onProgress(0.5f);
                }
                Files.write(destinationFile.toPath(), new byte[1024]);
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @Nullable VideoCompressor.ProgressCallback onProgress) {
                throw new AssertionError("Should not fast-path 1080p clip");
            }
        }, tempDir);

        VideoCompressor.Result result = compressor.compress(uri, 4L * 1024L * 1024L, null);
        assertEquals(1, transcodeCalls.get());
        assertTrue(result.compressed());
        assertEquals(1024L, result.sizeBytes());
        assertTrue(result.file().delete());
    }

    @Test(expected = VideoCompressor.OversizeException.class)
    public void deletesTempFileAndThrowsOversizeWhenTranscodeExceedsLimit() throws Exception {
        Uri uri = Mockito.mock(Uri.class);
        VideoCompressor compressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(@NonNull Uri sourceUri) {
                return new VideoCompressor.VideoProbe(1080, 1920, 10_000_000L, "video/mp4", 7_000L);
            }

            @Override
            public void transcode(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                Files.write(destinationFile.toPath(), new byte[2048]);
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @Nullable VideoCompressor.ProgressCallback onProgress) {
            }
        }, tempDir);

        try {
            compressor.compress(uri, 1024L, null);
        } finally {
            File[] remaining = tempDir.listFiles();
            assertEquals(0, remaining == null ? 0 : remaining.length);
        }
    }

    @Test
    public void resolveTargetHeightPxPreservesAspectRatioWithoutUpscaling() {
        assertEquals(720, VideoCompressor.resolveTargetHeightPx(1920, 1080, 0));
        assertEquals(1280, VideoCompressor.resolveTargetHeightPx(1080, 1920, 0));
        assertEquals(1280, VideoCompressor.resolveTargetHeightPx(1920, 1080, 90));
        assertEquals(720, VideoCompressor.resolveTargetHeightPx(1080, 1920, 270));
        assertEquals(-1, VideoCompressor.resolveTargetHeightPx(480, 854, 0));
        assertEquals(-1, VideoCompressor.resolveTargetHeightPx(1280, 720, 0));
        assertEquals(720, VideoCompressor.resolveTargetHeightPx(0, 0, 0));
    }
}
