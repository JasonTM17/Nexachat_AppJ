package com.nexachat.feature.chat.voice;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** TalkBack double-tap on the waveform must never seek to a stale touch fraction. */
public final class WaveformViewAccessibilityContractTest {

    @Test
    public void performClickDoesNotSeekToStalePendingFraction() throws Exception {
        String source = read("com/nexachat/feature/chat/voice/ui/WaveformView.java");
        int start = source.indexOf("public boolean performClick()");
        assertTrue(start >= 0);
        int end = source.indexOf("\n    @Override", start + 10);
        String body = source.substring(start, end > start ? end : source.length());
        assertFalse("performClick must not seek using pendingSeekFraction", body.contains("onSeek("));
        assertTrue("touch tap on waveform still seeks via ACTION_UP",
                source.contains("seekListener.onSeek(pendingSeekFraction);"));
    }

    @Test
    public void accessibilityActionsExposeStepAdjustmentsAndEvents() throws Exception {
        String source = read("com/nexachat/feature/chat/voice/ui/WaveformView.java");
        assertTrue(source.contains("ACTION_SCROLL_FORWARD"));
        assertTrue(source.contains("ACTION_SCROLL_BACKWARD"));
        assertTrue(source.contains("ACTION_SET_PROGRESS"));
        assertTrue(source.contains("applyAccessibleSeek("));
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)}) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
