package com.nexachat.notification.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import com.nexachat.R;
import com.nexachat.call.service.CallNotifications;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.feature.chat.live.service.LiveLocationNotifications;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
import org.junit.Test;
import org.mockito.MockedStatic;
import com.nexachat.notification.service.AdminTestNotifications;
import com.nexachat.notification.service.AppUpdateNotifications;
import com.nexachat.notification.service.MessageNotifications;
public final class NotificationChannelLabelsTest {

    @Test
    public void everyChannelThatCanShowNotificationTextHasALabelMapping() {
        String[] ids = {
                MessageNotifications.LEGACY_CHANNEL_ID,
                MessageNotifications.CHANNEL_MESSAGES_V2,
                "reminders",
                "social_activity",
                "friend_requests",
                "push_sync",
                CallNotifications.CHANNEL_ID,
                CallNotifications.ONGOING_CHANNEL_ID,
                CallNotifications.MISSED_CHANNEL_ID,
                GroupCallNotifications.CHANNEL_ID,
                GroupCallNotifications.INCOMING_CHANNEL_ID,
                LiveLocationNotifications.CHANNEL_ID,
                AppUpdateNotifications.CHANNEL_ID,
                AdminTestNotifications.CHANNEL_ID
        };
        for (String id : ids) {
            assertTrue("missing label mapping for " + id,
                    NotificationChannelLabels.nameResFor(id) != 0);
        }
    }

    @Test
    public void channelLabelsMatchTheirLocalizedStrings() {
        assertEquals(R.string.message_notification_channel,
                NotificationChannelLabels.nameResFor(MessageNotifications.CHANNEL_MESSAGES_V2));
        assertEquals(R.string.reminder_notification_channel,
                NotificationChannelLabels.nameResFor("reminders"));
        assertEquals(R.string.activity_notification_channel,
                NotificationChannelLabels.nameResFor("social_activity"));
        assertEquals(R.string.friend_request_notification_channel,
                NotificationChannelLabels.nameResFor("friend_requests"));
        assertEquals(R.string.push_sync_notification_channel,
                NotificationChannelLabels.nameResFor("push_sync"));
        assertEquals(R.string.call_notification_channel,
                NotificationChannelLabels.nameResFor(CallNotifications.CHANNEL_ID));
        assertEquals(R.string.group_call_notification_channel,
                NotificationChannelLabels.nameResFor(GroupCallNotifications.CHANNEL_ID));
        assertEquals(R.string.group_call_notification_channel_description,
                NotificationChannelLabels.descriptionResFor(GroupCallNotifications.CHANNEL_ID));
        assertEquals(R.string.group_call_incoming_channel,
                NotificationChannelLabels.nameResFor(GroupCallNotifications.INCOMING_CHANNEL_ID));
        assertEquals(R.string.group_call_incoming_channel_description,
                NotificationChannelLabels.descriptionResFor(GroupCallNotifications.INCOMING_CHANNEL_ID));
        assertEquals(R.string.live_location_channel,
                NotificationChannelLabels.nameResFor(LiveLocationNotifications.CHANNEL_ID));
        assertEquals(R.string.app_update_notification_channel,
                NotificationChannelLabels.nameResFor(AppUpdateNotifications.CHANNEL_ID));
        assertEquals(R.string.app_update_notification_channel_description,
                NotificationChannelLabels.descriptionResFor(AppUpdateNotifications.CHANNEL_ID));
    }

    @Test
    public void refreshAllRelabelsExistingGroupCallChannelsAfterLanguageSwitch() {
        Context base = mock(Context.class);
        Context localized = mock(Context.class);
        NotificationManager manager = mock(NotificationManager.class);
        NotificationChannel ongoing = mock(NotificationChannel.class);
        NotificationChannel incoming = mock(NotificationChannel.class);
        when(base.getApplicationContext()).thenReturn(base);
        when(base.getSystemService(NotificationManager.class)).thenReturn(manager);
        when(manager.getNotificationChannel(GroupCallNotifications.CHANNEL_ID)).thenReturn(ongoing);
        when(manager.getNotificationChannel(GroupCallNotifications.INCOMING_CHANNEL_ID))
                .thenReturn(incoming);
        when(ongoing.getName()).thenReturn("Cuộc gọi nhóm");
        when(incoming.getName()).thenReturn("Cuộc gọi nhóm đến");
        when(localized.getString(R.string.group_call_notification_channel)).thenReturn("Group calls");
        when(localized.getString(R.string.group_call_notification_channel_description))
                .thenReturn("Ongoing group calls");
        when(localized.getString(R.string.group_call_incoming_channel)).thenReturn("Incoming group calls");
        when(localized.getString(R.string.group_call_incoming_channel_description))
                .thenReturn("Alerts when a group call starts");

        try (MockedStatic<AppLocaleManager> locale = mockStatic(AppLocaleManager.class)) {
            locale.when(() -> AppLocaleManager.wrapContext(base)).thenReturn(localized);
            NotificationChannelLabels.refreshAll(base);
        }

        verify(ongoing).setName("Group calls");
        verify(ongoing).setDescription("Ongoing group calls");
        verify(manager).createNotificationChannel(ongoing);
        verify(incoming).setName("Incoming group calls");
        verify(incoming).setDescription("Alerts when a group call starts");
        verify(manager).createNotificationChannel(incoming);
    }

    @Test
    public void unknownChannelAndMissingNotificationServiceAreNoOps() {
        assertEquals(0, NotificationChannelLabels.nameResFor("unknown"));
        assertEquals(0, NotificationChannelLabels.descriptionResFor("unknown"));
        android.content.Context context = org.mockito.Mockito.mock(android.content.Context.class);
        NotificationChannelLabels.refreshAll(context);
        org.mockito.Mockito.verify(context).getSystemService(android.app.NotificationManager.class);
        org.mockito.Mockito.verifyNoMoreInteractions(context);
    }
}
