package com.nexachat.feature.groupcall.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import androidx.core.app.NotificationCompat;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import com.nexachat.feature.groupcall.ui.GroupCallActivity;
/** Builder contract for the silent ongoing group-call notification and its channel. */
public final class GroupCallNotificationsTest {
    private static final String CONV = "11111111-2222-3333-4444-555555555555";
    private static final String TITLE_AUDIO = "Group voice call in progress";
    private static final String TITLE_VIDEO = "Group video call in progress";
    private static final String TEXT = "Tap to return to the call";
    private static final String LEAVE = "Leave call";
    private static final String SHORT_CRITICAL = "Call";

    @Test
    public void ongoingTitleResMatchesMediaFlag() {
        assertEquals(R.string.group_call_notification_title_audio,
                GroupCallNotifications.ongoingTitleRes(false));
        assertEquals(R.string.group_call_notification_title_video,
                GroupCallNotifications.ongoingTitleRes(true));
    }

    @Test
    public void buildOngoingAudioFallbackUsesVoiceCopyAndSilentCallFlags() throws Exception {
        assertOngoing(false, TITLE_AUDIO);
    }

    @Test
    public void buildOngoingVideoUsesVideoCopyAndSilentCallFlags() throws Exception {
        assertOngoing(true, TITLE_VIDEO);
    }

    @Test
    public void ensureChannelStaysLowImportanceSilentAndPrivate() {
        Context context = mock(Context.class);
        when(context.getString(R.string.group_call_notification_channel)).thenReturn("Group calls");
        when(context.getString(R.string.group_call_notification_channel_description))
                .thenReturn("Ongoing group calls");
        NotificationManager manager = mock(NotificationManager.class);
        when(context.getSystemService(NotificationManager.class)).thenReturn(manager);
        List<List<?>> constructorArgs = new ArrayList<>();
        try (MockedConstruction<NotificationChannel> channels = mockConstruction(
                NotificationChannel.class,
                (mockChannel, mockContext) -> constructorArgs.add(mockContext.arguments()))) {
            GroupCallNotifications.ensureChannel(context);

            assertEquals(1, channels.constructed().size());
            NotificationChannel channel = channels.constructed().get(0);
            assertEquals(List.of(GroupCallNotifications.CHANNEL_ID, "Group calls",
                    NotificationManager.IMPORTANCE_LOW), constructorArgs.get(0));
            verify(manager).createNotificationChannel(channel);
            verify(channel).setDescription("Ongoing group calls");
            verify(channel).setShowBadge(false);
            verify(channel).enableVibration(false);
            verify(channel).setSound(null, null);
            verify(channel).setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        }
    }

    private static void assertOngoing(boolean video, String expectedTitle) {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        when(context.getString(anyInt())).thenAnswer(invocation -> {
            int res = invocation.getArgument(0);
            if (res == R.string.group_call_notification_title_audio) return TITLE_AUDIO;
            if (res == R.string.group_call_notification_title_video) return TITLE_VIDEO;
            if (res == R.string.group_call_notification_text) return TEXT;
            if (res == R.string.group_call_notification_leave) return LEAVE;
            if (res == R.string.group_call_notification_short_critical) return SHORT_CRITICAL;
            return "unexpected";
        });
        PendingIntent open = mock(PendingIntent.class);
        PendingIntent leave = mock(PendingIntent.class);
        Notification notification = mock(Notification.class);
        int immutableUpdate = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        try (MockedStatic<AppLocaleManager> locale = mockStatic(AppLocaleManager.class);
             MockedStatic<PendingIntent> pending = mockStatic(PendingIntent.class);
             MockedConstruction<Intent> intents = mockConstruction(Intent.class,
                     (mockIntent, mockContext) -> stubIntent(mockIntent));
             MockedConstruction<NotificationCompat.Builder> builders = mockConstruction(
                     NotificationCompat.Builder.class,
                     (mockBuilder, mockContext) -> stubBuilder(mockBuilder, notification))) {
            locale.when(() -> AppLocaleManager.wrapContext(context)).thenReturn(context);
            pending.when(() -> PendingIntent.getActivity(
                            any(Context.class), anyInt(), any(Intent.class), anyInt()))
                    .thenReturn(open);
            pending.when(() -> PendingIntent.getService(
                            any(Context.class), anyInt(), any(Intent.class), anyInt()))
                    .thenReturn(leave);

            Notification built = GroupCallNotifications.buildOngoing(context, CONV, video);
            assertSame(notification, built);

            assertEquals(1, builders.constructed().size());
            NotificationCompat.Builder builder = builders.constructed().get(0);
            verify(builder).setSmallIcon(R.drawable.ic_notification);
            verify(builder).setContentTitle(expectedTitle);
            verify(builder).setContentText(TEXT);
            verify(builder).setCategory(NotificationCompat.CATEGORY_CALL);
            verify(builder).setPriority(NotificationCompat.PRIORITY_LOW);
            verify(builder).setVisibility(NotificationCompat.VISIBILITY_PRIVATE);
            verify(builder).setOngoing(true);
            verify(builder).setOnlyAlertOnce(true);
            verify(builder).setShowWhen(false);
            verify(builder).setSilent(true);
            verify(builder).setForegroundServiceBehavior(
                    NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);
            verify(builder).setRequestPromotedOngoing(true);
            verify(builder).setShortCriticalText(SHORT_CRITICAL);
            verify(builder).setContentIntent(open);
            verify(builder).addAction(android.R.drawable.ic_menu_close_clear_cancel, LEAVE, leave);
            verify(builder).build();

            ArgumentCaptor<Intent> openIntent = ArgumentCaptor.forClass(Intent.class);
            pending.verify(() -> PendingIntent.getActivity(eq(context), anyInt(),
                    openIntent.capture(), eq(immutableUpdate)));
            Intent room = openIntent.getValue();
            verify(room).putExtra(GroupCallActivity.CONVERSATION, CONV);
            verify(room).putExtra(GroupCallActivity.VIDEO, video);
            verify(room).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);

            ArgumentCaptor<Intent> leaveIntent = ArgumentCaptor.forClass(Intent.class);
            pending.verify(() -> PendingIntent.getService(eq(context), anyInt(),
                    leaveIntent.capture(), eq(immutableUpdate)));
            Intent leaveTarget = leaveIntent.getValue();
            verify(leaveTarget).setAction(GroupCallForegroundService.ACTION_LEAVE);
            verify(leaveTarget).putExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID, CONV);
        }
    }

    private static void stubIntent(Intent intent) {
        when(intent.setAction(anyString())).thenReturn(intent);
        when(intent.putExtra(anyString(), anyString())).thenReturn(intent);
        when(intent.putExtra(anyString(), anyBoolean())).thenReturn(intent);
        when(intent.addFlags(anyInt())).thenReturn(intent);
    }

    private static void stubBuilder(NotificationCompat.Builder builder, Notification notification) {
        when(builder.setSmallIcon(anyInt())).thenReturn(builder);
        when(builder.setContentTitle(any(CharSequence.class))).thenReturn(builder);
        when(builder.setContentText(any(CharSequence.class))).thenReturn(builder);
        when(builder.setCategory(anyString())).thenReturn(builder);
        when(builder.setPriority(anyInt())).thenReturn(builder);
        when(builder.setVisibility(anyInt())).thenReturn(builder);
        when(builder.setOngoing(anyBoolean())).thenReturn(builder);
        when(builder.setOnlyAlertOnce(anyBoolean())).thenReturn(builder);
        when(builder.setShowWhen(anyBoolean())).thenReturn(builder);
        when(builder.setSilent(anyBoolean())).thenReturn(builder);
        when(builder.setForegroundServiceBehavior(anyInt())).thenReturn(builder);
        when(builder.setRequestPromotedOngoing(anyBoolean())).thenReturn(builder);
        when(builder.setShortCriticalText(anyString())).thenReturn(builder);
        when(builder.setContentIntent(any(PendingIntent.class))).thenReturn(builder);
        when(builder.addAction(anyInt(), any(CharSequence.class), any(PendingIntent.class)))
                .thenReturn(builder);
        when(builder.build()).thenReturn(notification);
    }
}
