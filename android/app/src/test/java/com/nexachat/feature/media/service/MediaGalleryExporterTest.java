package com.nexachat.feature.media.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import android.os.Build;
import android.os.Environment;
import java.io.File;
import org.junit.Test;
public final class MediaGalleryExporterTest {

    @Test
    public void resolveTargetSelectsPicturesOrMoviesOnAndroidQPlusAndSafOtherwise() {
        MediaGalleryExporter.Target imgTarget =
                MediaGalleryExporter.resolveTarget("image/jpeg", Build.VERSION_CODES.Q);
        assertNotNull(imgTarget);
        assertEquals(Environment.DIRECTORY_PICTURES + "/NexaChat", imgTarget.relativePath());
        assertEquals(".jpg", imgTarget.fallbackExtension());

        MediaGalleryExporter.Target vidTarget =
                MediaGalleryExporter.resolveTarget("video/mp4", Build.VERSION_CODES.UPSIDE_DOWN_CAKE);
        assertNotNull(vidTarget);
        assertEquals(Environment.DIRECTORY_MOVIES + "/NexaChat", vidTarget.relativePath());
        assertEquals(".mp4", vidTarget.fallbackExtension());

        assertNull(MediaGalleryExporter.resolveTarget("application/pdf", Build.VERSION_CODES.Q));
        assertNull(MediaGalleryExporter.resolveTarget("audio/mp4", Build.VERSION_CODES.Q));
        assertNull(MediaGalleryExporter.resolveTarget("image/jpeg", Build.VERSION_CODES.P));
        assertNull(MediaGalleryExporter.resolveTarget(null, Build.VERSION_CODES.Q));
    }

    @Test
    public void resolveDisplayNameSanitizesSlashesAndAppendsExtension() {
        assertEquals(
                "dir_photo.jpg",
                MediaGalleryExporter.resolveDisplayName("dir/photo", new File("tmp"), ".jpg"));
        assertEquals(
                "clip.mp4",
                MediaGalleryExporter.resolveDisplayName(null, new File("clip.mp4"), ".mp4"));
    }
}
