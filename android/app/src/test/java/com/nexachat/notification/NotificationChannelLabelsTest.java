package com.nexachat.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Build;
import com.nexachat.R;
import com.nexachat.call.service.CallNotifications;
import com.nexachat.feature.chat.live.LiveLocationNotifications;
import org.junit.Test;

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
                LiveLocationNotifications.CHANNEL_ID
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
        assertEquals(R.string.live_location_channel,
                NotificationChannelLabels.nameResFor(LiveLocationNotifications.CHANNEL_ID));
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
