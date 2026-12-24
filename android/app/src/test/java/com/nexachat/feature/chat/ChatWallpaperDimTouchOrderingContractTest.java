package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Regression contract for Material Slider 1.12.0 touch ordering: BaseSlider
 * sends the ACTION_DOWN snap before onStartTrackingTouch when it is not inside
 * a vertical scroller. The binder must arm WallpaperDimSaveGate from an
 * OnTouchListener before Slider runs, while letting Slider handle the event.
 */
public final class ChatWallpaperDimTouchOrderingContractTest {

    @Test public void downIsArmedBeforeSliderDispatchesAndPassesThrough() throws Exception {
        String binder = readBinder();

        int gateIndex = binder.indexOf(
                "WallpaperDimSaveGate dimSaves = new WallpaperDimSaveGate();");
        int listenerIndex = binder.indexOf("dimSlider.setOnTouchListener(");
        int changeIndex = binder.indexOf("dimSlider.addOnChangeListener(");
        assertTrue("the gate must be created before the touch listener is installed",
                gateIndex >= 0 && listenerIndex > gateIndex);
        assertTrue("the touch listener must be installed before the change listener",
                changeIndex > listenerIndex);

        String listener = binder.substring(listenerIndex, changeIndex);
        assertTrue("ACTION_DOWN must arm touch tracking before Slider sees the down event",
                listener.contains("case MotionEvent.ACTION_DOWN:")
                        && listener.contains("dimSaves.beginTouch();"));
        assertTrue("UP must schedule cleanup after Slider handles the event",
                listener.contains("case MotionEvent.ACTION_UP:"));
        assertTrue("CANCEL must schedule cleanup after Slider handles the event",
                listener.contains("case MotionEvent.ACTION_CANCEL:"));
        assertTrue("UP/CANCEL cleanup must be posted, after Slider's own stop callback",
                listener.contains("view.post(() -> dimSaves.endTouch());"));
        assertEquals("endTouch must only run through the posted cleanup in the listener",
                1, count(listener, "dimSaves.endTouch()"));
        assertTrue("the OnTouchListener must return false so Slider.onTouchEvent still runs",
                listener.contains("return false;"));
        assertFalse("the listener must not consume the gesture",
                listener.contains("return true;"));
    }

    @Test public void stopStillCommitsThroughGateAndNonTouchSavesStayImmediate() throws Exception {
        String binder = readBinder();

        assertTrue("user changes outside touch still commit immediately",
                binder.contains("if (dimSaves.changeFromUser(fromUser)) {"));
        assertTrue("touch release still commits through onStopTrackingTouch",
                binder.contains("if (dimSaves.endTouch()) {"));
        assertTrue("observer updates still run under the sync guard",
                binder.contains("dimSaves.beginSync();")
                        && binder.contains("dimSaves.endSync();"));
        assertTrue("the slider touch listener still records touch start",
                binder.contains("public void onStartTrackingTouch(@NonNull Slider slider) {"));
    }

    private static int count(String source, String needle) {
        int count = 0;
        int from = 0;
        while ((from = source.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    private static String readBinder() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/feature/chat/ui/ChatWallpaperBinder.java"),
                Path.of("app/src/main/java/com/nexachat/feature/chat/ui/ChatWallpaperBinder.java"),
                Path.of("android/app/src/main/java/com/nexachat/feature/chat/ui/ChatWallpaperBinder.java")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing ChatWallpaperBinder.java");
    }
}
