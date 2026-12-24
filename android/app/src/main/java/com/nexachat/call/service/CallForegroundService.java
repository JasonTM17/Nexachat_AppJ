package com.nexachat.call.service;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.core.IncomingCallPushAdmission;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.call.ui.CallNotificationActionRouter;
import com.nexachat.call.ui.IncomingCallIntentCodec;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import dagger.hilt.android.AndroidEntryPoint;
import javax.inject.Inject;
/** Keeps an accepted or outgoing microphone call visible with a hang-up notification action. */
@AndroidEntryPoint
public class CallForegroundService extends Service {
    public static final String ACTION_START = "com.nexachat.call.START";
    public static final String ACTION_STOP = "com.nexachat.call.STOP";
    /** Set when the call about to start needs the camera foreground-service type. */
    static final String EXTRA_VIDEO = "com.nexachat.call.VIDEO";

    @Inject CallManager callManager;
    @Inject IncomingCallPushAdmission incomingCallPushAdmission;

    private boolean foregroundStarted;
    private int pendingDeclines;
    private CallManager.CallListener listener;
    private final CompositeDisposable pendingIntents = new CompositeDisposable();

    public static void startForCall(Context context) {
        startForCall(context, false);
    }

    /**
     * The type is fixed when the service enters the foreground, which for an outgoing call is
     * before the session exists, so the caller states whether the camera will be used.
     */
    public static void startForCall(Context context, boolean video) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Intent intent = new Intent(context, CallForegroundService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_VIDEO, video);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, CallForegroundService.class).setAction(ACTION_STOP));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        listener = new CallManager.CallListener() {
            @Override public void onCallChanged(CallSession session) {
                onSessionChanged(session);
            }

            @Override public void onCallError(com.nexachat.call.model.CallError error) { }
        };
        callManager.addListener(listener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (CallNotificationActionRouter.ACTION_HANG_UP.equals(action)) {
            String requestedCallId = intent.getStringExtra(
                    com.nexachat.call.ui.IncomingCallActivity.EXTRA_CALL_ID);
            CallSession session = callManager.currentSessionSnapshot();
            if (session != null && session.getCallId() != null
                    && session.getCallId().equals(requestedCallId)) {
                callManager.hangUp(requestedCallId);
            } else {
                retainLiveCallOrStop(startId, session);
            }
            return START_NOT_STICKY;
        }
        if (CallNotificationActionRouter.ACTION_DECLINE.equals(action)) {
            String requestedCallId = intent.getStringExtra(
                    com.nexachat.call.ui.IncomingCallActivity.EXTRA_CALL_ID);
            IncomingCallPushData pushData = IncomingCallIntentCodec.readPushData(intent);
            if (pushData != null) {
                if (!pushData.getCallId().equals(requestedCallId)) {
                    discardIncomingDecline(startId, requestedCallId);
                    return START_NOT_STICKY;
                }
                pendingDeclines++;
                pendingIntents.add(incomingCallPushAdmission.admitAndRunIfCurrent(
                        pushData, () -> declineAdmittedCall(requestedCallId))
                        .observeOn(AndroidSchedulers.mainThread())
                        .doFinally(() -> {
                            pendingDeclines = Math.max(0, pendingDeclines - 1);
                            CallSession current = callManager.currentSessionSnapshot();
                            if (!foregroundStarted && pendingDeclines == 0 && !isLiveCall(current)) {
                                stopSelf(startId);
                            }
                        })
                        .subscribe(declined -> {
                            if (!declined) {
                                discardIncomingDecline(startId, requestedCallId);
                            }
                        }, ignored -> discardIncomingDecline(startId, requestedCallId),
                                () -> discardIncomingDecline(startId, requestedCallId)));
                return START_NOT_STICKY;
            }
            CallSession session = callManager.currentSessionSnapshot();
            if (isIncomingRinging(session) && requestedCallId != null
                    && requestedCallId.equals(session.getCallId())) {
                CallNotifications.clearIncoming(this);
                callManager.reject(requestedCallId);
            } else {
                discardIncomingDecline(startId, requestedCallId);
            }
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        startForegroundForCurrentCall(intent != null && intent.getBooleanExtra(EXTRA_VIDEO, false));
        CallSession session = callManager.session().getValue();
        // startForCall runs before startOutgoing updates IDLE or replaces a prior ENDED session;
        // lifecycle teardowns arrive asynchronously via CallListener.onCallChanged.
        if (foregroundStarted && isLiveCall(session)) {
            CallNotifications.showOngoing(this, session);
        }
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        pendingIntents.clear();
        if (listener != null) callManager.removeListener(listener);
        if (foregroundStarted) stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @SuppressLint("InlinedApi")
    private void startForegroundForCurrentCall(boolean video) {
        if (foregroundStarted) return;
        boolean hasMic = ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean videoWithCamera = video && ContextCompat.checkSelfPermission(
                this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        CallSession session = callManager.session().getValue();
        android.app.Notification notification = CallNotifications.buildOngoing(this, session);
        if (!hasMic) {
            // Enter and exit foreground cleanly when started without mic permission so
            // Android 12+ does not throw ForegroundServiceDidNotStartInTimeException.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    if (videoWithCamera) {
                        startForeground(CallNotifications.ONGOING_NOTIFICATION_ID, notification,
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
                        stopForeground(STOP_FOREGROUND_REMOVE);
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(CallNotifications.ONGOING_NOTIFICATION_ID, notification, 0);
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    startForeground(CallNotifications.ONGOING_NOTIFICATION_ID, notification);
                    stopForeground(STOP_FOREGROUND_REMOVE);
                }
            } catch (RuntimeException ignored) {
            }
            stopSelf();
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int foregroundType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                // API 34 throws when the camera type is declared without CAMERA granted;
                // a voice fallback still keeps the microphone type.
                if (videoWithCamera) {
                    foregroundType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
                }
                startForeground(CallNotifications.ONGOING_NOTIFICATION_ID, notification,
                        foregroundType);
            } else {
                startForeground(CallNotifications.ONGOING_NOTIFICATION_ID, notification);
            }
            foregroundStarted = true;
        } catch (RuntimeException failure) {
            stopSelf();
        }
    }

    private void onSessionChanged(CallSession session) {
        if (session == null) return;
        if (session.getState() == CallState.IDLE) {
            CallNotifications.clearIncoming(this);
            CallNotifications.clearOngoing(this);
            if (foregroundStarted) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                foregroundStarted = false;
                stopSelf();
            } else if (pendingDeclines == 0) {
                stopSelf();
            }
            return;
        }
        if (session.getState() == CallState.ENDED) {
            CallNotifications.clearIncoming(this);
            CallNotifications.clearOngoing(this);
            if (foregroundStarted) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                foregroundStarted = false;
            }
            stopSelf();
            return;
        }
        if (foregroundStarted) CallNotifications.showOngoing(this, session);
    }

    private void retainLiveCallOrStop(int startId, @Nullable CallSession session) {
        if (foregroundStarted && isLiveCall(session)) {
            CallNotifications.showOngoing(this, session);
        } else {
            stopSelf(startId);
        }
    }

    private static boolean isLiveCall(@Nullable CallSession session) {
        return session != null
                && session.getState() != CallState.IDLE
                && session.getState() != CallState.ENDED;
    }

    private void declineAdmittedCall(String callId) {
        CallNotifications.clearIncoming(this);
        callManager.reject(callId);
        CallSession current = callManager.currentSessionSnapshot();
        if (!foregroundStarted && !isLiveCall(current)) {
            stopSelf();
        }
    }

    private void discardIncomingDecline(int startId, @Nullable String requestedCallId) {
        // Re-admission can fail after another call has already started. The incoming
        // notification ID is shared, so only clear it when no current call is ringing
        // and the posted notification still belongs to the retired call: a newer
        // push can post its ring before CallManager publishes the new session.
        CallSession session = callManager.currentSessionSnapshot();
        if (!isIncomingRinging(session)) {
            CallNotifications.clearIncomingIfBelongsTo(this, requestedCallId);
        }
        retainLiveCallOrStop(startId, session);
    }

    private static boolean isIncomingRinging(@Nullable CallSession session) {
        return session != null && session.getDirection() == CallSession.Direction.INCOMING
                && (session.getState() == CallState.INCOMING_RINGING
                    || session.getState() == CallState.PENDING_INCOMING);
    }
}
