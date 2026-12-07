package com.nexachat.call.service;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.Manifest;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.core.CallState;
import com.nexachat.call.core.IncomingCallPushAdmission;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.call.ui.CallNotificationActionRouter;
import com.nexachat.call.ui.IncomingCallActivity;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.MaybeSubject;
import java.lang.reflect.Field;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

/** Exercises real service command routing without starting an Android process. */
public final class CallForegroundServiceTest {
    private static final int START_ID = 17;
    private CallForegroundService service;
    private CallManager manager;
    private IncomingCallPushAdmission admission;
    private LiveData<CallSession> published;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        // Mockito skips Android Service's stub constructor on the JVM.
        service = mock(CallForegroundService.class, CALLS_REAL_METHODS);
        manager = mock(CallManager.class);
        admission = mock(IncomingCallPushAdmission.class);
        published = mock(LiveData.class);
        service.callManager = manager;
        service.incomingCallPushAdmission = admission;
        when(manager.session()).thenReturn(published);
        when(published.getValue()).thenReturn(CallSession.idle());
        doNothing().when(service).stopSelf(anyInt());
        setServiceField("pendingIntents", new CompositeDisposable());
    }

    @Test
    public void staleDeclineRetainsLiveForeground() throws Exception {
        CallSession active = call("new", CallSession.Direction.OUTGOING, CallState.ACTIVE);
        when(manager.currentSessionSnapshot()).thenReturn(active);
        setServiceField("foregroundStarted", true);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            decline("old");

            verify(service, never()).stopSelf(anyInt());
            verify(manager, never()).reject(anyString());
            notifications.verify(() -> CallNotifications.showOngoing(service, active));
        }
    }

    @Test
    public void staleDeclinePreservesNewRing() {
        when(manager.currentSessionSnapshot()).thenReturn(
                call("new", CallSession.Direction.INCOMING, CallState.INCOMING_RINGING));

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            decline("old");

            notifications.verify(() -> CallNotifications.clearIncoming(service), never());
            verify(manager, never()).reject(anyString());
            // The action-only service itself does not have to remain running.
            verify(service).stopSelf(START_ID);
        }
    }

    @Test
    public void staleDeclineWithNoLiveCallClearsOnlyTheRetiredNotification() {
        when(manager.currentSessionSnapshot()).thenReturn(CallSession.idle());

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            decline("old");

            notifications.verify(() -> CallNotifications.clearIncomingIfBelongsTo(service, "old"));
            notifications.verify(() -> CallNotifications.clearIncoming(any()), never());
            verify(manager, never()).reject(anyString());
        }
    }

    @Test
    public void matchingDeclineCleans() {
        when(manager.currentSessionSnapshot()).thenReturn(
                call("new", CallSession.Direction.INCOMING, CallState.PENDING_INCOMING));

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            decline("new");

            notifications.verify(() -> CallNotifications.clearIncoming(service));
            verify(manager).reject("new");
            verify(service, never()).stopSelf(anyInt());
        }
    }

    @Test
    public void idleDeclineCleansAndStops() {
        when(manager.currentSessionSnapshot()).thenReturn(CallSession.idle());

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            decline("old");

            notifications.verify(() -> CallNotifications.clearIncomingIfBelongsTo(service, "old"));
            verify(service).stopSelf(START_ID);
            verify(manager, never()).reject(anyString());
        }
    }

    @Test
    public void failedDeferredPushDeclineRetainsNewCall() throws Exception {
        MaybeSubject<Boolean> decision = MaybeSubject.create();
        when(admission.admitAndRunIfCurrent(any(IncomingCallPushData.class), any(Runnable.class)))
                .thenReturn(decision);
        when(manager.currentSessionSnapshot()).thenReturn(CallSession.idle());
        setServiceField("foregroundStarted", true);

        Intent action = pushDeclineAction("old");

        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(action, 0, START_ID));
            CallSession active = call("new", CallSession.Direction.OUTGOING, CallState.CONNECTING);
            when(manager.currentSessionSnapshot()).thenReturn(active);
            decision.onSuccess(false);

            verify(service, never()).stopSelf(anyInt());
            verify(manager, never()).reject(anyString());
            notifications.verify(() -> CallNotifications.showOngoing(service, active));
        } finally {
            RxAndroidPlugins.reset();
        }
    }

    @Test
    public void admittedMatchingPushDeclineCleans() {
        when(manager.currentSessionSnapshot()).thenReturn(
                call("new", CallSession.Direction.INCOMING, CallState.PENDING_INCOMING));
        when(admission.admitAndRunIfCurrent(any(IncomingCallPushData.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    invocation.<Runnable>getArgument(1).run();
                    return Maybe.just(true);
                });

        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(
                    pushDeclineAction("new"), 0, START_ID));

            notifications.verify(() -> CallNotifications.clearIncoming(service));
            verify(manager).reject("new");
            verify(service, never()).stopSelf(anyInt());
        } finally {
            RxAndroidPlugins.reset();
        }
    }

    @Test
    public void staleHangupUsesCurrentSnapshot() throws Exception {
        CallSession active = call("new", CallSession.Direction.OUTGOING, CallState.ACTIVE);
        when(manager.currentSessionSnapshot()).thenReturn(active);
        when(published.getValue()).thenReturn(
                call("old", CallSession.Direction.OUTGOING, CallState.ACTIVE));
        setServiceField("foregroundStarted", true);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(
                    notificationAction(CallNotificationActionRouter.ACTION_HANG_UP, "old"), 0, START_ID));

            verify(manager, never()).hangUp();
            verify(manager, never()).hangUp(anyString());
            verify(service, never()).stopSelf(anyInt());
            notifications.verify(() -> CallNotifications.showOngoing(service, active));
        }
    }

    @Test
    public void matchingHangupRoutesCallIdToStateExecutor() throws Exception {
        CallSession active = call("new", CallSession.Direction.OUTGOING, CallState.ACTIVE);
        when(manager.currentSessionSnapshot()).thenReturn(active);
        setServiceField("foregroundStarted", true);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(
                    notificationAction(CallNotificationActionRouter.ACTION_HANG_UP, "new"), 0, START_ID));

            verify(manager).hangUp("new");
            verify(manager, never()).hangUp();
            verify(service, never()).stopSelf(anyInt());
            notifications.verifyNoInteractions();
        }
    }

    @Test
    public void startActionWhileSessionIsIdleDoesNotImmediatelyTearDownService() throws Exception {
        doNothing().when(service).stopSelf();
        doNothing().when(service).startForeground(anyInt(), any());
        when(published.getValue()).thenReturn(CallSession.idle());
        setServiceField("listener", new CallManager.CallListener() {
            @Override public void onCallChanged(CallSession session) { }
            @Override public void onCallError(com.nexachat.call.core.CallError error) { }
        });

        Intent start = startAction(false);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            notifications.when(() -> CallNotifications.buildOngoing(any(), any()))
                    .thenReturn(mock(android.app.Notification.class));

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(start, 0, START_ID));

            verify(service).startForeground(anyInt(), any());
            verify(service, never()).stopSelf();
            verify(service, never()).stopForeground(anyInt());
        }
    }

    @Test
    public void startActionWhilePriorSessionEndedDoesNotTearDownBeforeOutgoingStarts() throws Exception {
        doNothing().when(service).stopSelf();
        doNothing().when(service).startForeground(anyInt(), any());
        when(published.getValue()).thenReturn(
                call("previous", CallSession.Direction.OUTGOING, CallState.ENDED));

        Intent start = startAction(true);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            compat.when(() -> ContextCompat.checkSelfPermission(service, Manifest.permission.CAMERA))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            notifications.when(() -> CallNotifications.buildOngoing(any(), any()))
                    .thenReturn(mock(android.app.Notification.class));

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(start, 0, START_ID));

            verify(service).startForeground(anyInt(), any());
            verify(service, never()).stopSelf();
            verify(service, never()).stopForeground(anyInt());
        }
    }

    @Test
    public void startForCallWithoutRecordAudioPermissionSkipsStartForegroundService() {
        Context appContext = mock(Context.class);
        try (MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class)) {
            compat.when(() -> ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO))
                    .thenReturn(PackageManager.PERMISSION_DENIED);

            CallForegroundService.startForCall(appContext, true);

            compat.verify(() -> ContextCompat.startForegroundService(any(), any()), never());
        }
    }

    private static Intent startAction(boolean video) {
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(CallForegroundService.ACTION_START);
        when(intent.getBooleanExtra(CallForegroundService.EXTRA_VIDEO, false)).thenReturn(video);
        return intent;
    }

    private void decline(String callId) {
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(
                notificationAction(CallNotificationActionRouter.ACTION_DECLINE, callId), 0, START_ID));
    }

    private static Intent notificationAction(String action, String callId) {
        Intent intent = mock(Intent.class);
        when(intent.getAction()).thenReturn(action);
        when(intent.getStringExtra(IncomingCallActivity.EXTRA_CALL_ID)).thenReturn(callId);
        return intent;
    }

    private static Intent pushDeclineAction(String callId) {
        Intent action = notificationAction(CallNotificationActionRouter.ACTION_DECLINE, callId);
        when(action.hasExtra(anyString())).thenReturn(true);
        when(action.getStringExtra(CallLauncher.EXTRA_CONVERSATION_ID)).thenReturn("conversation");
        when(action.getStringExtra(CallLauncher.EXTRA_PEER_USER_ID)).thenReturn("peer");
        when(action.getStringExtra(IncomingCallActivity.EXTRA_RECIPIENT_ID)).thenReturn("recipient");
        when(action.getLongExtra(IncomingCallActivity.EXTRA_SERVER_TS, 0L)).thenReturn(1000L);
        when(action.getLongExtra(IncomingCallActivity.EXTRA_RING_EXPIRES_AT, 0L)).thenReturn(5000L);
        when(action.getLongExtra(IncomingCallActivity.EXTRA_SESSION_EPOCH, -1L)).thenReturn(9L);
        return action;
    }

    private static CallSession call(String id, CallSession.Direction direction, CallState state) {
        return new CallSession(id, "conversation", "peer", "Peer", direction, state,
                null, 1000L, null, false, false);
    }

    private void setServiceField(String name, Object value) throws Exception {
        Field field = CallForegroundService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }
}
