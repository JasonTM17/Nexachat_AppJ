package com.nexachat.notification.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.service.notification.StatusBarNotification;
import com.nexachat.core.config.HardeningFlags;
import org.junit.After;
import org.junit.Test;
public final class MessageNotificationsMigrationTest {

    @After
    public void tearDown() {
        HardeningFlags.resetForTest();
    }

    @Test
    public void dismissForSessionEndCancelsBothV2AndLegacyChannels() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        NotificationManager manager = mock(NotificationManager.class);
        when(context.getSystemService(NotificationManager.class)).thenReturn(manager);

        StatusBarNotification sbnV2 = alert(MessageNotifications.CHANNEL_MESSAGES_V2, 101);
        StatusBarNotification sbnLegacy = alert(MessageNotifications.LEGACY_CHANNEL_ID, 102);
        when(manager.getActiveNotifications()).thenReturn(new StatusBarNotification[] { sbnV2, sbnLegacy });

        MessageNotifications notifications = new MessageNotifications(context);
        notifications.dismissForSessionEnd();

        verify(manager).cancel(null, 101);
        verify(manager).cancel(null, 102);
    }

    private static StatusBarNotification alert(String channelId, int id) {
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        Notification n = mock(Notification.class);
        when(n.getChannelId()).thenReturn(channelId);
        when(sbn.getNotification()).thenReturn(n);
        when(sbn.getId()).thenReturn(id);
        when(sbn.getTag()).thenReturn(null);
        return sbn;
    }
}
