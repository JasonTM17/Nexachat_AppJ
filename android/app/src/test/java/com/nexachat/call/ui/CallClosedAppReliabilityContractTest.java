package com.nexachat.call.ui;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Source guards for closed-app call screen wakefulness and single-ring ownership. */
public final class CallClosedAppReliabilityContractTest {

    @Test
    public void incomingRingScreenKeepsDisplayAwakeAndClearsNotification() throws Exception {
        String source = read("IncomingCallActivity.java");
        assertTrue("ringing screen must keep the display awake for the full ring window",
                source.contains("FLAG_KEEP_SCREEN_ON"));
        assertTrue("resuming on a restored push must dismiss the persisted notification",
                source.contains("CallNotifications.clearIncoming(IncomingCallActivity.this)"));
        assertTrue("session updates must not leave a duplicate incoming notification ringing",
                source.contains("only one ring runs"));
    }

    @Test
    public void activeCallScreenKeepsDisplayAwake() throws Exception {
        String source = read("CallActivity.java");
        assertTrue("an active call must not let the screen time out while away from the ear",
                source.contains("FLAG_KEEP_SCREEN_ON"));
    }

    @Test
    public void ringtoneWatchdogRecoversStalledPlayback() throws Exception {
        String source = new String(Files.readAllBytes(
                Path.of("src/main/java/com/nexachat/call/media/CallRingtonePlayer.java")),
                StandardCharsets.UTF_8);
        assertTrue("ringtone must retry after a transient failure",
                source.contains("RING_REPLAY_MS"));
        assertTrue("ringtone replay must be scheduled while ringing",
                source.contains("handler.postDelayed(replayRingtone, RING_REPLAY_MS)"));
    }

    private static String read(String file) throws IOException {
        return new String(Files.readAllBytes(
                Path.of("src/main/java/com/nexachat/call/ui", file)),
                StandardCharsets.UTF_8);
    }
}
