package com.nexachat.call.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.core.IncomingCallPushData;
import org.junit.Test;
public final class CallNotificationsTimeoutTest {

    @Test
    public void incomingTimeoutTracksTheRemainingRingWindowWithinBounds() {
        long now = 1_800_000_000_000L;
        IncomingCallPushData thirtySecondsLeft = new IncomingCallPushData(
                "call-1", "conv-1", "caller-1", "Alice", now - 15_000L,
                "me", now + 30_000L, 7L, CallMediaType.AUDIO);
        assertEquals(30_000L, CallNotifications.incomingTimeoutMs(thirtySecondsLeft, now));

        IncomingCallPushData almostExpired = new IncomingCallPushData(
                "call-2", "conv-1", "caller-1", "Alice", now - 44_000L,
                "me", now + 1_000L, 7L, CallMediaType.AUDIO);
        assertEquals(5_000L, CallNotifications.incomingTimeoutMs(almostExpired, now));

        IncomingCallPushData longRing = new IncomingCallPushData(
                "call-3", "conv-1", "caller-1", "Alice", now,
                "me", now + 150_000L, 7L, CallMediaType.VIDEO);
        assertEquals(60_000L, CallNotifications.incomingTimeoutMs(longRing, now));
        assertEquals(45_000L, CallNotifications.incomingTimeoutMs(null, now));
    }

    @Test
    public void callStyleRequiresFullScreenAccessOnAndroid14AndNewer() {
        assertTrue(CallNotifications.useCallStyle(33, false));
        assertTrue(CallNotifications.useCallStyle(34, true));
        assertFalse(CallNotifications.useCallStyle(34, false));
        assertFalse(CallNotifications.useCallStyle(36, false));
    }
}
