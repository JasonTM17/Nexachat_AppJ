package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * The feed wallpaper picker must degrade to a user-visible Snackbar when the
 * device has no activity able to handle the photo picker.
 */
public final class WallpaperPickerFallbackContractTest {

    @Test
    public void wallpaperPickerLaunchIsGuardedWithTheAttachmentFallback() throws Exception {
        String source = read("com/nexachat/feature/feed/ui/PublicFeedFragment.java");
        int method = source.indexOf("private void launchWallpaperPicker()");
        assertTrue("wallpaper picker launch must live in a guarded helper", method >= 0);
        int tryAt = source.indexOf("try {", method);
        int launchAt = source.indexOf("wallpaperPicker.launch(", method);
        int catchAt = source.indexOf("catch (ActivityNotFoundException", launchAt);
        int fallbackAt = source.indexOf("snackbar(R.string.error_attachment_open)", catchAt);
        assertTrue("the picker launch must sit inside try", tryAt >= 0 && tryAt < launchAt);
        assertTrue("a missing picker activity must be caught", catchAt > launchAt);
        assertTrue("the fallback must be user-visible", fallbackAt > catchAt);
        assertTrue("the wallpaper menu must use the guarded launcher",
                source.contains("wallpaperEditor.open(this::launchWallpaperPicker)"));
        assertEquals("every wallpaperPicker.launch( call must be the guarded one",
                1, count(source, "wallpaperPicker.launch("));
    }

    private static int count(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
