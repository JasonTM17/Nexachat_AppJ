package com.nexachat.core.media;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Guardrails for audit M-06: decrypted chat media must not be written to disk caches. */
public final class PlaintextMediaCachePolicyTest {

    @Test
    public void chatAndArchiveAttachmentsUseNoDiskCache() throws Exception {
        String binder = read(
                "src/main/java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java");
        assertTrue(binder.contains("bindImage("));
        assertTrue(binder.contains(".diskCacheStrategy(DiskCacheStrategy.NONE)"));
        assertFalse("chat attachment images must never use Glide disk cache",
                binder.contains("DiskCacheStrategy.AUTOMATIC"));

        String archive = read(
                "src/main/java/com/nexachat/feature/archive/adapter/ArchiveMediaAdapter.java");
        assertTrue(archive.contains(".diskCacheStrategy(DiskCacheStrategy.NONE)"));
        assertFalse(archive.contains("DiskCacheStrategy.AUTOMATIC"));
    }

    @Test
    public void videoThumbnailsNeverWritePlaintextFramesToDisk() throws Exception {
        String loader = read("src/main/java/com/nexachat/core/media/VideoThumbnailLoader.java");
        assertFalse(loader.contains("DiskLruCacheWrapper"));
        assertFalse(loader.contains("Bitmap.CompressFormat"));
        assertFalse(loader.contains("writeFrame"));
        assertFalse(loader.contains("frameDiskCache"));
        assertTrue("legacy plaintext frame directory must still be swept",
                loader.contains("deleteLegacyDiskFrames"));

        String cleaner = read("src/main/java/com/nexachat/core/media/MediaCacheCleaner.java");
        assertTrue(cleaner.contains(
                "deleteTree(MediaCacheConfig.videoFrameCacheDirectory(cacheDir))"));
        String config = read("src/main/java/com/nexachat/core/media/MediaCacheConfig.java");
        assertFalse(config.contains("GLIDE_VIDEO_FRAME_CACHE_BYTES"));
    }

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android/app").resolve(source);
        }
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}
