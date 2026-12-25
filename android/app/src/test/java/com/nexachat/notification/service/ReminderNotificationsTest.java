package com.nexachat.notification.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import com.nexachat.notification.policy.NotificationWorkRequest;
import org.junit.Test;
public final class ReminderNotificationsTest {

    @Test
    public void repeatingReminderOccurrencesReplaceTheSameNotification() {
        NotificationWorkRequest first = NotificationWorkRequest.reminder(
                "account-a", 4L, "conversation-1", "reminder-1",
                "0123456789abcdef0123456789abcdef");
        NotificationWorkRequest second = NotificationWorkRequest.reminder(
                "account-a", 4L, "conversation-1", "reminder-1",
                "fedcba9876543210fedcba9876543210");
        NotificationWorkRequest other = NotificationWorkRequest.reminder(
                "account-a", 4L, "conversation-1", "reminder-2",
                "0123456789abcdef0123456789abcdef");

        assertEquals(ReminderNotifications.notificationIdFor(first),
                ReminderNotifications.notificationIdFor(second));
        assertNotEquals(ReminderNotifications.notificationIdFor(first),
                ReminderNotifications.notificationIdFor(other));
    }
}
