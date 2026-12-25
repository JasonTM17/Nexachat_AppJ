package com.nexachat.notification.policy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import com.nexachat.call.service.CallNotifications;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
import com.nexachat.notification.service.MessageNotifications;
import org.junit.Test;
public final class NotificationReliabilityTest {

    @Test
    public void fullScreenPromptAppliesOnlyWhenAndroid14AccessIsMissing() {
        assertTrue(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE, false, true));
        assertFalse(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE, true, true));
        assertFalse(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE, false, false));
        assertFalse(NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION_CODES.TIRAMISU, false, true));
    }

    @Test
    public void channelsHealthyChecksMessageImportanceAndCallChannels() {
        Context context = mock(Context.class);
        NotificationManager manager = mock(NotificationManager.class);
        when(context.getSystemService(NotificationManager.class)).thenReturn(manager);
        NotificationChannel messages = mock(NotificationChannel.class);
        when(manager.getNotificationChannel(MessageNotifications.CHANNEL_MESSAGES_V2))
                .thenReturn(messages);
        when(messages.getImportance()).thenReturn(NotificationManager.IMPORTANCE_HIGH);
        assertTrue(NotificationReliability.channelsHealthy(context));

        when(messages.getImportance()).thenReturn(NotificationManager.IMPORTANCE_DEFAULT);
        assertFalse(NotificationReliability.channelsHealthy(context));
        when(messages.getImportance()).thenReturn(NotificationManager.IMPORTANCE_LOW);
        assertFalse(NotificationReliability.channelsHealthy(context));
        when(messages.getImportance()).thenReturn(NotificationManager.IMPORTANCE_HIGH);

        NotificationChannel mutedCalls = mock(NotificationChannel.class);
        when(mutedCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_NONE);
        when(manager.getNotificationChannel(CallNotifications.CHANNEL_ID))
                .thenReturn(mutedCalls);
        assertFalse(NotificationReliability.channelsHealthy(context));
        when(mutedCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_DEFAULT);
        assertFalse("default-importance calls channel cannot ring with heads-up",
                NotificationReliability.channelsHealthy(context));
        when(mutedCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_HIGH);
        assertTrue(NotificationReliability.channelsHealthy(context));
        when(manager.getNotificationChannel(CallNotifications.CHANNEL_ID)).thenReturn(null);

        NotificationChannel mutedGroupCalls = mock(NotificationChannel.class);
        when(mutedGroupCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_NONE);
        when(manager.getNotificationChannel(GroupCallNotifications.INCOMING_CHANNEL_ID))
                .thenReturn(mutedGroupCalls);
        assertFalse(NotificationReliability.channelsHealthy(context));
        when(mutedGroupCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_DEFAULT);
        assertFalse(NotificationReliability.channelsHealthy(context));
        when(manager.getNotificationChannel(GroupCallNotifications.INCOMING_CHANNEL_ID))
                .thenReturn(null);

        NotificationChannel mutedMissedCalls = mock(NotificationChannel.class);
        when(mutedMissedCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_NONE);
        when(manager.getNotificationChannel(CallNotifications.MISSED_CHANNEL_ID))
                .thenReturn(mutedMissedCalls);
        assertFalse(NotificationReliability.channelsHealthy(context));
        when(mutedMissedCalls.getImportance()).thenReturn(NotificationManager.IMPORTANCE_DEFAULT);
        assertTrue(NotificationReliability.channelsHealthy(context));
    }

    @Test
    public void channelsHealthyUsesLegacyChannelBeforeV2Exists() {
        Context context = mock(Context.class);
        NotificationManager manager = mock(NotificationManager.class);
        when(context.getSystemService(NotificationManager.class)).thenReturn(manager);
        NotificationChannel legacy = mock(NotificationChannel.class);
        when(manager.getNotificationChannel(MessageNotifications.LEGACY_CHANNEL_ID))
                .thenReturn(legacy);
        when(legacy.getImportance()).thenReturn(NotificationManager.IMPORTANCE_HIGH);
        assertTrue(NotificationReliability.channelsHealthy(context));

        when(legacy.getImportance()).thenReturn(NotificationManager.IMPORTANCE_LOW);
        assertFalse(NotificationReliability.channelsHealthy(context));
    }
}
