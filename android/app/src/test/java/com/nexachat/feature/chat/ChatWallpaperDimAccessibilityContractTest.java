package com.nexachat.feature.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Regression contract for wallpaper scrim changes made without a touch drag. */
public final class ChatWallpaperDimAccessibilityContractTest {

    @Test public void nonTouchDimChangesPersistWhileTouchDragsCommitOnce() throws Exception {
        String binder = readSource("com/nexachat/feature/chat/ChatWallpaperBinder.java");

        assertTrue("non-touch changes must listen to value changes",
                binder.contains("dimSlider.addOnChangeListener((slider, value, fromUser) -> {"));
        assertTrue("user changes persist outside an active touch drag",
                binder.contains("if (dimSaves.changeFromUser(fromUser)) {"));
        assertTrue(binder.contains("viewModel.setWallpaperDim(Math.round(value));"));
        assertTrue("touch drags keep one commit on release",
                binder.contains("if (dimSaves.endTouch()) {"));
        assertTrue("observer-driven updates stay inside the sync guard",
                binder.contains("dimSaves.beginSync();")
                        && binder.contains("dimSaves.endSync();"));
        assertFalse("the old touch-only gate must stay removed",
                binder.contains("syncingSlider"));
    }

    private static String readSource(String relative) throws Exception {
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
