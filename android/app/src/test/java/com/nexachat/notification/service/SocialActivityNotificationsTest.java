package com.nexachat.notification.service;

import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import com.nexachat.notification.policy.NotificationAppVisibility;
import com.nexachat.notification.policy.NotificationChannelLabels;
import com.nexachat.notification.policy.SocialActivityAlertLedger;
import org.junit.Test;
import org.mockito.MockedStatic;

public final class SocialActivityNotificationsTest {

    @Test
    public void mutedFriendChannelReturnsFalseBeforeClaimingTheAlertLedger() {
        Context base = mock(Context.class);
        Context localized = mock(Context.class);
        NotificationManager manager = mock(NotificationManager.class);
        NotificationChannel muted = mock(NotificationChannel.class);
        NotificationAppVisibility visibility = mock(NotificationAppVisibility.class);
        SocialActivityAlertLedger ledger = mock(SocialActivityAlertLedger.class);
        when(base.getApplicationContext()).thenReturn(base);
        when(localized.getSystemService(NotificationManager.class)).thenReturn(manager);
        when(manager.getNotificationChannel("friend_requests")).thenReturn(muted);
        when(muted.getImportance()).thenReturn(NotificationManager.IMPORTANCE_NONE);
        SocialActivityNotifications notifications =
                new SocialActivityNotifications(base, visibility, ledger);

        try (MockedStatic<NotificationChannelLabels> labels =
                     mockStatic(NotificationChannelLabels.class)) {
            labels.when(() -> NotificationChannelLabels.localizedContext(base))
                    .thenReturn(localized);

            boolean posted = notifications.show(
                    "friend-1", "FRIEND_REQUEST", "Lan", "target-1", "actor-1", 4L);

            assertFalse("muted channel must not claim the system-alert ledger", posted);
            verify(ledger, never()).tryClaim(
                    org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyLong(),
                    org.mockito.ArgumentMatchers.any());
            verify(visibility, never()).isVisible();
        }
    }
}
