package com.nexachat.feature.chat.live.service;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.call.service.CallNotifications;
import org.junit.Test;
/**
 * The ongoing live-location notification must never reuse a call notification id:
 * both alerts can be visible at the same time, so a shared id would make one
 * silently replace the other.
 */
public final class LiveLocationNotificationsTest {

    @Test
    public void ongoingNotificationIdIsDistinctFromEveryCallNotificationId() {
        assertNotEquals(CallNotifications.INCOMING_NOTIFICATION_ID,
                LiveLocationNotifications.NOTIFICATION_ID);
        assertNotEquals(CallNotifications.ONGOING_NOTIFICATION_ID,
                LiveLocationNotifications.NOTIFICATION_ID);
        assertNotEquals(CallNotifications.MISSED_NOTIFICATION_ID,
                LiveLocationNotifications.NOTIFICATION_ID);
        assertNotEquals(4703, LiveLocationNotifications.NOTIFICATION_ID);
        assertTrue(LiveLocationNotifications.NOTIFICATION_ID > 4700);
    }
}
