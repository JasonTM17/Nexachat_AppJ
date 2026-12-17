package com.nexachat.core.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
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
                Files.write(destinationFile.toPath(), minimalMp4());
            }
        }, tempDir);

        VideoCompressor.Result result = compressor.compress(uri, 4L * 1024L * 1024L, null);
        assertEquals(0, transcodeCalls.get());
        assertEquals(1, copyCalls.get());
        assertFalse(result.compressed());
        assertEquals(Long.valueOf(5_000L), result.durationMs());
        assertTrue(result.file().exists());
        assertFalse(Mp4MetadataScrubber.hasMetadataBoxes(result.file()));
        assertTrue(result.file().delete());
    }

    @Test
    public void fastPathStripsLocationMetadataBeforeUpload() throws Exception {
        Uri uri = Mockito.mock(Uri.class);
        byte[] geotagged = mp4WithLocationMetadata();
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
                throw new AssertionError("small clip should stay on the fast path");
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                Files.write(destinationFile.toPath(), geotagged);
            }
        }, tempDir);

        VideoCompressor.Result result = compressor.compress(uri, 4L * 1024L * 1024L, null);
        byte[] uploaded = Files.readAllBytes(result.file().toPath());

        assertFalse(result.compressed());
        assertEquals(geotagged.length, uploaded.length);
        assertFalse(contains(uploaded, "GPSLatitude"));
        assertFalse(contains(uploaded, "47.6062"));
        assertFalse(contains(uploaded, "udta"));
        assertFalse(Mp4MetadataScrubber.hasMetadataBoxes(result.file()));
        assertTrue(result.file().delete());
    }

    @Test
    public void boundedFallbackCopyStripsLocationMetadataWhenTranscodeFails() throws Exception {
        Uri uri = Mockito.mock(Uri.class);
        byte[] geotagged = mp4WithLocationMetadata();
        AtomicInteger copyCalls = new AtomicInteger();
        VideoCompressor compressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(@NonNull Uri sourceUri) {
                return new VideoCompressor.VideoProbe(1080, 1920, geotagged.length, "video/mp4", 7_000L);
            }

            @Override
            public void transcode(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                throw new IOException("no hardware encoder");
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                copyCalls.incrementAndGet();
                Files.write(destinationFile.toPath(), geotagged);
            }
        }, tempDir);

        VideoCompressor.Result result = compressor.compress(uri, 4L * 1024L * 1024L, null);
        byte[] uploaded = Files.readAllBytes(result.file().toPath());

        assertEquals(1, copyCalls.get());
        assertFalse(result.compressed());
        assertEquals(geotagged.length, uploaded.length);
        assertFalse(contains(uploaded, "GPSLatitude"));
        assertFalse(contains(uploaded, "udta"));
        assertTrue(result.file().delete());
    }

    @Test
    public void malformedFallbackCopyFailsClosedInsteadOfUploadingRawBytes() throws Exception {
        Uri uri = Mockito.mock(Uri.class);
        VideoCompressor compressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(@NonNull Uri sourceUri) {
                return new VideoCompressor.VideoProbe(1080, 1920, 256L, "video/mp4", 7_000L);
            }

            @Override
            public void transcode(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                throw new IOException("transcode failed");
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                Files.write(destinationFile.toPath(), new byte[] {0, 0, 0, 4, 'f', 't', 'y', 'p'});
            }
        }, tempDir);

        try {
            compressor.compress(uri, 4L * 1024L * 1024L, null);
            org.junit.Assert.fail("malformed output must not be returned");
        } catch (IOException expected) {
            assertEquals(0, tempDir.listFiles() == null ? 0 : tempDir.listFiles().length);
        }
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

    private static byte[] minimalMp4() {
        return concat(box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")), box("mdat", ascii("video")));
    }

    static byte[] mp4WithLocationMetadata() {
        byte[] xyz = box("\u00A9xyz", ascii("+47.6062-122.3321/"));
        byte[] udta = box("udta", concat(xyz, box("loci", ascii("GPSLatitude"))));
        byte[] stco = box("stco", new byte[] {0, 0, 0, 0, 0, 0, 0, 100});
        byte[] stbl = box("stbl", stco);
        byte[] minf = box("minf", stbl);
        byte[] mdia = box("mdia", minf);
        byte[] trak = box("trak",
                concat(box("tkhd", new byte[] {0, 0, 0, 7}),
                        box("udta", ascii("GPSLatitude=47.6062")),
                        mdia));
        byte[] meta = box("meta", ascii("GPSLongitude=-122.3321 http://ns.adobe.com/xap/1.0/"));
        byte[] moov = box("moov",
                concat(box("mvhd", new byte[] {0, 0, 0, 1}), trak, udta, meta));
        return concat(box("ftyp", ascii("isom\u0000\u0000\u0000\u0000")), moov,
                box("mdat", ascii("unchanged-video-bytes")));
    }

    private static byte[] box(String type, byte[] payload) {
        int size = 8 + payload.length;
        byte[] out = new byte[size];
        out[0] = (byte) (size >>> 24);
        out[1] = (byte) (size >>> 16);
        out[2] = (byte) (size >>> 8);
        out[3] = (byte) size;
        byte[] typeBytes = type.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(typeBytes, 0, out, 4, 4);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        List<byte[]> all = new ArrayList<>();
        int total = 0;
        for (byte[] part : parts) {
            all.add(part);
            total += part.length;
        }
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : all) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static boolean contains(byte[] bytes, String value) {
        byte[] needle = ascii(value);
        outer:
        for (int start = 0; start <= bytes.length - needle.length; start++) {
            for (int offset = 0; offset < needle.length; offset++) {
                if (bytes[start + offset] != needle[offset]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
