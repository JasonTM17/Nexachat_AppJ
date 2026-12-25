package com.nexachat.feature.groupcall.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.Manifest;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import java.lang.reflect.Field;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
/** Start/stop policy and action routing for the group-call foreground service. */
public final class GroupCallForegroundServiceTest {
    private GroupCallForegroundService service;

    @Before
    public void setUp() {
        service = mock(GroupCallForegroundService.class, CALLS_REAL_METHODS);
        doNothing().when(service).stopSelf();
        doNothing().when(service).stopSelf(anyInt());
        doNothing().when(service).stopForeground(anyInt());
        doNothing().when(service).startForeground(anyInt(), any(Notification.class));
        doNothing().when(service).startForeground(anyInt(), any(Notification.class), anyInt());
        doNothing().when(service).sendBroadcast(any(Intent.class));
    }

    @Test
    public void startWithoutMicPermissionNeverStartsForegroundService() {
        Context context = mock(Context.class);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedConstruction<Intent> intents = mockConstruction(Intent.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_DENIED);

            GroupCallForegroundService.start(context, "conv-1", true);

            assertTrue(intents.constructed().isEmpty());
            compat.verify(() -> ContextCompat.startForegroundService(any(), any()), never());
        }
    }

    @Test
    public void startWithoutConversationIdNeverStartsForegroundService() {
        Context context = mock(Context.class);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedConstruction<Intent> intents = mockConstruction(Intent.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);

            GroupCallForegroundService.start(context, "   ", true);

            assertTrue(intents.constructed().isEmpty());
            compat.verify(() -> ContextCompat.startForegroundService(any(), any()), never());
        }
    }

    @Test
    public void startWithMicPermissionRequestsForegroundServiceWithExtras() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedConstruction<Intent> intents = mockConstruction(Intent.class,
                     (mockIntent, mockContext) -> {
                         when(mockIntent.setAction(anyString())).thenReturn(mockIntent);
                         when(mockIntent.putExtra(anyString(), anyString())).thenReturn(mockIntent);
                         when(mockIntent.putExtra(anyString(), anyBoolean())).thenReturn(mockIntent);
                     })) {
            compat.when(() -> ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);

            GroupCallForegroundService.start(context, "conv-1", true);

            assertEquals(1, intents.constructed().size());
            Intent intent = intents.constructed().get(0);
            verify(intent).setAction(GroupCallForegroundService.ACTION_START);
            verify(intent).putExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID, "conv-1");
            verify(intent).putExtra(GroupCallForegroundService.EXTRA_VIDEO, true);
            compat.verify(() -> ContextCompat.startForegroundService(eq(context), eq(intent)));
        }
    }

    @Test
    public void startCommandEntersForegroundOnceWithOngoingNotification() {
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_START);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID)).thenReturn("conv-1");
        when(intent.getBooleanExtra(GroupCallForegroundService.EXTRA_VIDEO, false)).thenReturn(true);
        Notification notification = mock(Notification.class);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(
                            service, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            compat.when(() -> ContextCompat.checkSelfPermission(service, Manifest.permission.CAMERA))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            notifications.when(() -> GroupCallNotifications.buildOngoing(service, "conv-1", true))
                    .thenReturn(notification);

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1));
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 2));

            verify(service, times(1)).startForeground(
                    eq(GroupCallNotifications.NOTIFICATION_ID), eq(notification));
            verify(service, never()).stopSelf(anyInt());
        }
    }

    @Test
    public void startCommandWithoutMicPermissionKeepsForegroundPromiseThenStops() {
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_START);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID)).thenReturn("conv-1");
        Notification notification = mock(Notification.class);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(any(Context.class), anyString()))
                    .thenReturn(PackageManager.PERMISSION_DENIED);
            notifications.when(() -> GroupCallNotifications.buildOngoing(service, "conv-1", false))
                    .thenReturn(notification);

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 7));

            verify(service).startForeground(GroupCallNotifications.NOTIFICATION_ID, notification);
            verify(service).stopForeground(Service.STOP_FOREGROUND_REMOVE);
            verify(service).stopSelf();
            verify(service).stopSelf(7);
        }
    }

    @Test
    public void startCommandWithoutConversationStopsWithoutStartingForeground() {
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_START);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID)).thenReturn(null);

        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 3));

        verify(service, never()).startForeground(anyInt(), any(Notification.class));
        verify(service).stopSelf(3);
    }

    @Test
    public void leaveActionBroadcastsRoomRequestAndRemovesNotification() throws Exception {
        setField("conversationId", "conv-9");
        setField("foregroundStarted", true);
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_LEAVE);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID)).thenReturn("conv-9");
        try (MockedConstruction<Intent> intents = mockConstruction(Intent.class,
                (mockIntent, mockContext) -> {
                    when(mockIntent.setPackage(anyString())).thenReturn(mockIntent);
                    when(mockIntent.putExtra(anyString(), anyString())).thenReturn(mockIntent);
                });
             MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class)) {
            org.mockito.Mockito.doReturn("com.nexachat.debug").when(service).getPackageName();
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 4));

            assertEquals(1, intents.constructed().size());
            Intent broadcast = intents.constructed().get(0);
            verify(broadcast).setPackage("com.nexachat.debug");
            verify(broadcast).putExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID, "conv-9");
            verify(service).sendBroadcast(broadcast);
            verify(service).stopForeground(Service.STOP_FOREGROUND_REMOVE);
            notifications.verify(() -> GroupCallNotifications.clear(service));
            verify(service).stopSelf();
        }
    }

    @Test
    public void leaveWithoutKnownRoomStopsServiceWithoutBroadcast() throws Exception {
        setField("foregroundStarted", true);
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_LEAVE);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID))
                .thenReturn("conv-9");
        try (MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 6));

            verify(service, never()).sendBroadcast(any(Intent.class));
            verify(service).stopForeground(Service.STOP_FOREGROUND_REMOVE);
            notifications.verify(() -> GroupCallNotifications.clear(service));
            verify(service).stopSelf();
        }
    }

    @Test
    public void staleLeaveActionForAnotherRoomIsIgnored() throws Exception {
        setField("conversationId", "conv-9");
        setField("foregroundStarted", true);
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_LEAVE);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID)).thenReturn("conv-old");

        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 5));

        verify(service, never()).sendBroadcast(any(Intent.class));
        verify(service, never()).stopForeground(anyInt());
        verify(service, never()).stopSelf();
        verify(service, never()).stopSelf(anyInt());
    }

    @Test
    public void stopStopsServiceAndClearsNotification() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        try (MockedConstruction<Intent> intents = mockConstruction(Intent.class);
             MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class)) {
            GroupCallForegroundService.stop(context);

            assertEquals(1, intents.constructed().size());
            verify(context).stopService(intents.constructed().get(0));
            notifications.verify(() -> GroupCallNotifications.clear(context));
        }
    }

    @Test
    public void updateRequestsServiceStartWithUpdateActionAndExtras() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        try (MockedConstruction<Intent> intents = mockConstruction(Intent.class,
                (mockIntent, mockContext) -> {
                    when(mockIntent.setAction(anyString())).thenReturn(mockIntent);
                    when(mockIntent.putExtra(anyString(), anyString())).thenReturn(mockIntent);
                    when(mockIntent.putExtra(anyString(), anyBoolean())).thenReturn(mockIntent);
                })) {
            GroupCallForegroundService.update(context, "conv-1", false);

            assertEquals(1, intents.constructed().size());
            Intent intent = intents.constructed().get(0);
            verify(intent).setAction(GroupCallForegroundService.ACTION_UPDATE);
            verify(intent).putExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID, "conv-1");
            verify(intent).putExtra(GroupCallForegroundService.EXTRA_VIDEO, false);
            verify(context).startService(intent);
        }
    }

    @Test
    public void updateWithoutConversationOrWhenStartRejectedIsSafeNoOp() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        try (MockedConstruction<Intent> intents = mockConstruction(Intent.class)) {
            GroupCallForegroundService.update(context, null, false);
            GroupCallForegroundService.update(context, "  ", true);
            assertTrue(intents.constructed().isEmpty());
            verify(context, never()).startService(any(Intent.class));
        }
        try (MockedConstruction<Intent> intents = mockConstruction(Intent.class,
                (mockIntent, mockContext) -> {
                    when(mockIntent.setAction(anyString())).thenReturn(mockIntent);
                    when(mockIntent.putExtra(anyString(), anyString())).thenReturn(mockIntent);
                    when(mockIntent.putExtra(anyString(), anyBoolean())).thenReturn(mockIntent);
                })) {
            when(context.startService(any(Intent.class)))
                    .thenThrow(new IllegalStateException("background start blocked"));
            GroupCallForegroundService.update(context, "conv-1", true);
            assertEquals(1, intents.constructed().size());
        }
    }

    @Test
    public void updateActionRebuildsOngoingNotificationInPlaceWithoutRestartingForeground()
            throws Exception {
        setField("conversationId", "conv-1");
        setField("foregroundStarted", true);
        setField("video", true);
        Intent voiceIntent = mock(Intent.class);
        when(voiceIntent.getAction()).thenReturn(GroupCallForegroundService.ACTION_UPDATE);
        when(voiceIntent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID))
                .thenReturn("conv-1");
        when(voiceIntent.getBooleanExtra(GroupCallForegroundService.EXTRA_VIDEO, false))
                .thenReturn(false);
        Notification audioNotification = mock(Notification.class);
        Notification videoNotification = mock(Notification.class);
        NotificationManagerCompat compat = mock(NotificationManagerCompat.class);
        try (MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class);
             MockedStatic<NotificationManagerCompat> managers =
                     mockStatic(NotificationManagerCompat.class)) {
            notifications.when(() -> GroupCallNotifications.canPost(service)).thenReturn(true);
            notifications.when(() -> GroupCallNotifications.buildOngoing(service, "conv-1", false))
                    .thenReturn(audioNotification);
            notifications.when(() -> GroupCallNotifications.buildOngoing(service, "conv-1", true))
                    .thenReturn(videoNotification);
            managers.when(() -> NotificationManagerCompat.from(service)).thenReturn(compat);

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(voiceIntent, 0, 11));

            notifications.verify(() -> GroupCallNotifications.buildOngoing(service, "conv-1", false));
            verify(compat).notify(GroupCallNotifications.NOTIFICATION_ID, audioNotification);
            verify(service, never()).startForeground(anyInt(), any(Notification.class));
            verify(service, never()).startForeground(anyInt(), any(Notification.class), anyInt());
            verify(service, never()).stopForeground(anyInt());
            verify(service, never()).stopSelf();
            verify(service, never()).stopSelf(anyInt());
            assertEquals(Boolean.FALSE, getField("video"));
            assertEquals(Boolean.TRUE, getField("foregroundStarted"));

            Intent videoIntent = mock(Intent.class);
            when(videoIntent.getAction()).thenReturn(GroupCallForegroundService.ACTION_UPDATE);
            when(videoIntent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID))
                    .thenReturn("conv-1");
            when(videoIntent.getBooleanExtra(GroupCallForegroundService.EXTRA_VIDEO, false))
                    .thenReturn(true);

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(videoIntent, 0, 12));

            notifications.verify(() -> GroupCallNotifications.buildOngoing(service, "conv-1", true));
            verify(compat).notify(GroupCallNotifications.NOTIFICATION_ID, videoNotification);
            verify(service, never()).startForeground(anyInt(), any(Notification.class));
            verify(service, never()).startForeground(anyInt(), any(Notification.class), anyInt());
            assertEquals(Boolean.TRUE, getField("video"));
        }
    }

    @Test
    public void updateActionForAnotherConversationIsIgnored() throws Exception {
        setField("conversationId", "conv-1");
        setField("foregroundStarted", true);
        setField("video", true);
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_UPDATE);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID))
                .thenReturn("conv-old");
        when(intent.getBooleanExtra(GroupCallForegroundService.EXTRA_VIDEO, false)).thenReturn(false);
        try (MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class);
             MockedStatic<NotificationManagerCompat> managers =
                     mockStatic(NotificationManagerCompat.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 13));

            notifications.verifyNoInteractions();
            managers.verifyNoInteractions();
            verify(service, never()).startForeground(anyInt(), any(Notification.class));
            verify(service, never()).startForeground(anyInt(), any(Notification.class), anyInt());
            verify(service, never()).stopForeground(anyInt());
            verify(service, never()).stopSelf();
            verify(service, never()).stopSelf(anyInt());
            assertEquals(Boolean.TRUE, getField("video"));
        }
    }

    @Test
    public void updateActionWithoutRunningForegroundStopsItselfWithoutPosting() throws Exception {
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(GroupCallForegroundService.ACTION_UPDATE);
        when(intent.getStringExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID))
                .thenReturn("conv-1");
        try (MockedStatic<GroupCallNotifications> notifications =
                     mockStatic(GroupCallNotifications.class);
             MockedStatic<NotificationManagerCompat> managers =
                     mockStatic(NotificationManagerCompat.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 14));

            notifications.verifyNoInteractions();
            managers.verifyNoInteractions();
            verify(service, never()).startForeground(anyInt(), any(Notification.class));
            verify(service, never()).startForeground(anyInt(), any(Notification.class), anyInt());
            verify(service).stopSelf(14);
        }
    }

    @Test
    public void foregroundTypeAddsCameraOnlyForGrantedVideo() {
        int mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        int camera = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        assertEquals(mic | camera, GroupCallForegroundService.foregroundType(34, true, true));
        assertEquals(mic, GroupCallForegroundService.foregroundType(34, true, false));
        assertEquals(mic, GroupCallForegroundService.foregroundType(34, false, true));
        assertEquals(mic | camera, GroupCallForegroundService.foregroundType(30, true, true));
        assertEquals(mic, GroupCallForegroundService.foregroundType(30, false, true));
        assertEquals(0, GroupCallForegroundService.foregroundType(29, true, true));
        assertEquals(0, GroupCallForegroundService.foregroundType(29, false, true));
    }

    private void setField(String name, Object value) throws Exception {
        Field field = GroupCallForegroundService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private Object getField(String name) throws Exception {
        Field field = GroupCallForegroundService.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(service);
    }
}
