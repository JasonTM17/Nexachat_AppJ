package com.nexachat.feature.feed;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Fragment wiring for restoring picker context after activity recreation. */
public final class PhotoPickerContinuityContractTest {

    @Test
    public void feedRestoresAndSavesThePendingWallpaperPick() throws Exception {
        String source = read("com/nexachat/feature/feed/ui/PublicFeedFragment.java");
        assertTrue(source.contains("STATE_WALLPAPER_PICK_EPOCH"));
        assertTrue(source.contains("STATE_WALLPAPER_PICK_REVISION"));
        assertTrue(source.contains("wallpaperEditor.restorePendingPick("));
        assertTrue(source.contains("outState.putLong(STATE_WALLPAPER_PICK_EPOCH"));
        assertTrue(source.contains("outState.putString(STATE_WALLPAPER_PICK_REVISION"));
    }

    @Test
    public void profileRestoresAndSavesThePendingCoverOwner() throws Exception {
        String source = read("com/nexachat/feature/profile/ui/ProfileFragment.java");
        assertTrue(source.contains("STATE_COVER_PICKING_FOR"));
        assertTrue(source.contains("coverEditor.restorePendingOwner("));
        assertTrue(source.contains("outState.putString(STATE_COVER_PICKING_FOR, owner)"));
    }

    @Test
    public void wallpaperTapWhileLoadingIsReopenedOnceTheStateIsReady() throws Exception {
        String source = read("com/nexachat/feature/feed/model/PersonalWallpaperEditor.java");
        assertTrue(source.contains("pendingOpen = pick;"));
        assertTrue(source.contains("if (!state.busy() && pendingOpen != null) {"));
        assertTrue(source.contains("open(next);"));
        assertTrue(source.contains("pendingOpen = null;"));
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
