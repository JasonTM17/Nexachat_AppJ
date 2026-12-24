package com.nexachat.feature.chat.live.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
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
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.lang.reflect.Field;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
/**
 * Verifies the notification Stop action wiring and {@link LiveLocationShareService#ACTION_STOP}
 * teardown path without needing a rooted Android system-bar harness.
 */
public final class LiveLocationShareServiceTest {

    private LiveLocationShareService service;
    private LiveLocationSender sender;
    private Handler handler;
    private Runnable tick;

    @Before
    public void setUp() throws Exception {
        service = mock(LiveLocationShareService.class, CALLS_REAL_METHODS);
        sender = mock(LiveLocationSender.class);
        handler = mock(Handler.class);
        tick = () -> {};
        service.sender = sender;
        setField("subscriptions", new CompositeDisposable());
        setField("handler", handler);
        setField("tick", tick);
        setField("foregroundStarted", true);
        doNothing().when(service).stopForeground(anyInt());
        doNothing().when(service).stopSelf();
    }

    @Test
    public void actionStopCommandStopsSenderRemovesForegroundAndTearsDownService() {
        Intent stopIntent = mock(Intent.class);
        when(stopIntent.getAction()).thenReturn(LiveLocationShareService.ACTION_STOP);

        try (MockedStatic<LiveLocationNotifications> notifications =
                mockStatic(LiveLocationNotifications.class)) {
            int startMode = service.onStartCommand(stopIntent, 0, 1);

            assertEquals(Service.START_NOT_STICKY, startMode);
            verify(sender).stopSharing();
            verify(handler).removeCallbacks(tick);
            verify(service).stopForeground(Service.STOP_FOREGROUND_REMOVE);
            notifications.verify(() -> LiveLocationNotifications.clear(service));
            verify(service).stopSelf();
        }
    }

    @Test
    public void actionStopWhileNotYetForegroundKeepsTheForegroundPromiseBeforeTeardown() throws Exception {
        setField("foregroundStarted", false);
        Intent stopIntent = mock(Intent.class);
        when(stopIntent.getAction()).thenReturn(LiveLocationShareService.ACTION_STOP);

        try (MockedStatic<LiveLocationNotifications> notifications =
                mockStatic(LiveLocationNotifications.class)) {
            notifications.when(() -> LiveLocationNotifications.buildOngoing(
                            any(Context.class), any(LiveLocationSender.Share.class)))
                    .thenReturn(mock(android.app.Notification.class));

            int startMode = service.onStartCommand(stopIntent, 0, 1);

            assertEquals(Service.START_NOT_STICKY, startMode);
            verify(sender).stopSharing();
            // The startForegroundService promise is kept even on the way out.
            verify(service).startForeground(
                    eq(LiveLocationNotifications.NOTIFICATION_ID),
                    any(android.app.Notification.class));
            verify(service).stopSelf();
        }
    }

    @Test
    public void startCommandThatCannotProceedStillKeepsTheForegroundPromise() throws Exception {
        setField("foregroundStarted", false);
        when(sender.current()).thenReturn(LiveLocationSender.Share.idle());
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn("com.nexachat.location.live.OTHER");

        try (MockedStatic<LiveLocationNotifications> notifications =
                mockStatic(LiveLocationNotifications.class);
                MockedStatic<androidx.core.content.ContextCompat> compat =
                        mockStatic(androidx.core.content.ContextCompat.class)) {
            compat.when(() -> androidx.core.content.ContextCompat.checkSelfPermission(
                            any(Context.class), anyString()))
                    .thenReturn(android.content.pm.PackageManager.PERMISSION_GRANTED);
            notifications.when(() -> LiveLocationNotifications.buildOngoing(
                            any(Context.class), any(LiveLocationSender.Share.class)))
                    .thenReturn(mock(android.app.Notification.class));

            int startMode = service.onStartCommand(intent, 0, 1);

            assertEquals(Service.START_NOT_STICKY, startMode);
            verify(service).startForeground(
                    eq(LiveLocationNotifications.NOTIFICATION_ID),
                    any(android.app.Notification.class));
            verify(service).stopSelf();
        }
    }

    @Test
    public void startWithoutLocationPermissionNeverStartsTheForegroundService() {
        Context context = mock(Context.class);
        try (MockedStatic<androidx.core.content.ContextCompat> compat =
                mockStatic(androidx.core.content.ContextCompat.class);
                MockedConstruction<Intent> ctor = mockConstruction(Intent.class)) {
            compat.when(() -> androidx.core.content.ContextCompat.checkSelfPermission(
                            any(Context.class), anyString()))
                    .thenReturn(android.content.pm.PackageManager.PERMISSION_DENIED);

            LiveLocationShareService.start(context);

            assertTrue(ctor.constructed().isEmpty());
            compat.verify(() -> androidx.core.content.ContextCompat.startForegroundService(
                    any(Context.class), any(Intent.class)), never());
        }
    }

    @Test
    public void startWithLocationPermissionStartsTheForegroundService() {
        Context context = mock(Context.class);
        try (MockedStatic<androidx.core.content.ContextCompat> compat =
                mockStatic(androidx.core.content.ContextCompat.class);
                MockedConstruction<Intent> ctor = mockConstruction(Intent.class)) {
            compat.when(() -> androidx.core.content.ContextCompat.checkSelfPermission(
                            any(Context.class), anyString()))
                    .thenReturn(android.content.pm.PackageManager.PERMISSION_GRANTED);

            LiveLocationShareService.start(context);

            assertEquals(1, ctor.constructed().size());
            compat.verify(() -> androidx.core.content.ContextCompat.startForegroundService(
                    eq(context), any(Intent.class)), times(1));
        }
    }

    @Test
    public void stopEndsTheServiceWithStopServiceNotAServiceStart() {
        Context context = mock(Context.class);
        try (MockedConstruction<Intent> ctor = mockConstruction(Intent.class,
                (mockIntent, ctx) -> when(mockIntent.setAction(any())).thenReturn(mockIntent))) {
            LiveLocationShareService.stop(context);

            assertEquals(1, ctor.constructed().size());
            verify(ctor.constructed().get(0)).setAction(LiveLocationShareService.ACTION_STOP);
            verify(context).stopService(any(Intent.class));
            verify(context, never()).startService(any(Intent.class));
            verify(context, never()).startForegroundService(any(Intent.class));
        }
    }

    @Test
    public void notificationStopIntentTargetsServiceWithActionStopAndImmutableFlags() {
        Context context = mock(Context.class);
        PendingIntent expectedPending = mock(PendingIntent.class);

        try (MockedConstruction<Intent> intentCtor = mockConstruction(Intent.class,
                (mockIntent, ctx) -> when(mockIntent.setAction(any())).thenReturn(mockIntent));
             MockedStatic<PendingIntent> pendingStatic = mockStatic(PendingIntent.class)) {
            pendingStatic.when(() -> PendingIntent.getService(
                    eq(context),
                    eq(LiveLocationNotifications.NOTIFICATION_ID + 1),
                    any(Intent.class),
                    eq(PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)))
                    .thenReturn(expectedPending);

            PendingIntent actual = LiveLocationNotifications.stopIntent(context);

            assertSame(expectedPending, actual);
            assertEquals(1, intentCtor.constructed().size());
            Intent built = intentCtor.constructed().get(0);
            verify(built).setAction(LiveLocationShareService.ACTION_STOP);
        }
    }

    private void setField(String name, Object value) throws Exception {
        Field field = LiveLocationShareService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }
}
