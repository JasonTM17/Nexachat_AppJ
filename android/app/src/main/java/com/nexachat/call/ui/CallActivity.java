package com.nexachat.call.ui;

import android.annotation.SuppressLint;
import android.Manifest;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.Lifecycle;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.TooltipCompat;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.core.CallCameraPolicy;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallError;
import com.nexachat.call.core.CallManager;
import com.nexachat.core.network.client.SettingsRepositoryEntryPoint;
import com.nexachat.core.ui.theme.AppPalette;
import dagger.hilt.android.EntryPointAccessors;
import com.nexachat.call.core.CallMediaEngine;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.media.CallMediaEngineProvider;
import com.nexachat.call.service.CallForegroundService;
import com.nexachat.call.service.CallNotifications;
import com.nexachat.call.ui.CallPermissionHelper.Decision;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.realtime.ephemeral.EphemeralStateSource;
import com.nexachat.core.realtime.ephemeral.FirebaseEphemeralStateSource;
import com.nexachat.core.ui.policy.MessageUiRules;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.disposables.Disposable;
import javax.inject.Inject;

/** Classic XML call screen; the singleton manager owns state across rotation. */
@AndroidEntryPoint
public class CallActivity extends ComponentActivity {
    private static final int REQUEST_MICROPHONE = 7210;
    private static final int REQUEST_NOTIFICATIONS = 7211;
    private static final int REQUEST_CAMERA = 7212;
    private static final String PREFS = "call_permissions";
    private static final String PREF_CAMERA_REQUESTED = "call.cameraRequested";
    private static final long ENDED_SCREEN_MS = 1600L;
    /** Upper bound so a missed release can never hold the screen off forever. */
    private static final long PROXIMITY_WAKE_LOCK_TIMEOUT_MS =
            java.util.concurrent.TimeUnit.HOURS.toMillis(8);
    @Nullable private AlertDialog activeDialog;
    private static final String STATE_PENDING_PERMISSION = "call.pendingPermission";
    private static final String STATE_CALL_ID = "call.callId";
    private static final String STATE_REMOTE_VIDEO_SEEN = "call.remoteVideoSeen";
    private static final long CONTROLS_HIDE_DELAY_MS = 5_000L;
    private static final long CONTROLS_REVEAL_DURATION_MS = 150L;

    private enum PendingOperation { NONE, START_OUTGOING, ACCEPT_INCOMING }

    @Inject CallManager callManager;
    @Inject FirebaseEphemeralStateSource firebaseEphemeralStateSource;
    @Inject FirebaseCallStatusDisplayAdapter firebaseCallStatusDisplayAdapter;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            if (currentSession != null && currentSession.getState() == CallState.ACTIVE) {
                renderTimer();
                mainHandler.postDelayed(this, 1000L);
            }
        }
    };
    private final Runnable finishEndedScreen = this::finish;

    private TextView peerName;
    private TextView peerInitials;
    private TextView status;
    private TextView timer;
    private View videoHeader;
    private TextView videoPeerName;
    private TextView videoDetail;
    private TextView videoPlaceholder;
    private TextView e2eeBadgeCenter;
    private TextView e2eeBadgeHeader;
    private boolean videoHeaderInUse;
    private Button muteButton;
    private Button speakerButton;
    private Button hangUpButton;
    private View pulseRing;
    private android.animation.AnimatorSet pulseAnimator;
    private View avatarWrap;
    private org.webrtc.SurfaceViewRenderer remoteVideoView;
    private org.webrtc.SurfaceViewRenderer localVideoView;
    private View localPreviewCard;
    private Button cameraButton;
    private Button switchCameraButton;
    private View controlsRow;
    private boolean controlsHidden;
    private boolean touchInProgress;
    private boolean revealingControlsGesture;
    private boolean autoHideScheduled;
    private long controlsRevealedByKeyboardAtMs = -1L;
    private AccessibilityManager accessibilityManager;
    private final AccessibilityManager.AccessibilityStateChangeListener accessibilityStateListener =
            enabled -> syncAutoHide(this.currentSession);
    private final ViewTreeObserver.OnTouchModeChangeListener touchModeListener =
            this::onTouchModeChanged;
    private boolean renderersInitialized;
    private boolean localVideoBound;
    private boolean remoteVideoBound;
    private final RemoteVideoFlow remoteFlow = new RemoteVideoFlow();
    private boolean remoteFlowShowing;
    private boolean remoteVideoShowing;
    private boolean remoteVideoSeen;
    private static final long BLACK_CHECK_MS = 1000L;
    private volatile boolean remoteFrameBlack;
    private volatile long remoteBlackCheckMs;
    private boolean cameraSettingsOpened;
    private final org.webrtc.VideoSink remoteFlowSink = frame -> {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - remoteBlackCheckMs >= BLACK_CHECK_MS) {
            remoteBlackCheckMs = now;
            remoteFrameBlack = BlackFrameDetector.isBlack(frame);
        }
        // A peer that keeps sending black frames after turning its camera off counts as stopped.
        if (remoteFrameBlack) return;
        if (remoteFlow.onFrame(now)) {
            mainHandler.post(() -> {
                if (!isFinishing() && !isDestroyed()) renderCurrent();
            });
        }
    };
    private final Runnable remoteFlowWatcher = new Runnable() {
        @Override public void run() {
            if (!remoteVideoBound) return;
            boolean flowing = remoteFlow.isFlowing(android.os.SystemClock.elapsedRealtime());
            if (flowing != remoteFlowShowing) renderCurrent();
            mainHandler.postDelayed(this, 500L);
        }
    };
    private Object localVideoTrack;
    private Object remoteVideoTrack;
    private CallMediaType requestedMediaType = CallMediaType.AUDIO;
    private boolean deviceHasCamera = true;
    private boolean canSwitchCamera;
    private boolean frontFacingCamera = true;
    private CallSession currentSession;
    private CallManager.CallListener listener;
    private FirebaseCallStatusDisplaySession firebaseCallStatusDisplaySession;
    private Disposable firebaseStatusEvents;
    private PendingOperation pendingOperation = PendingOperation.NONE;
    private boolean startRequested;
    private String requestedCallId;
    /** Terminal call the manager still held when this outgoing screen opened. */
    @Nullable private String callIdBeforeLaunch;
    private CallActivityLaunchPolicy.Decision launchDecision;
    private boolean callErrorDialogShown;
    private PowerManager.WakeLock proximityWakeLock;

    @Override protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        AppPalette.apply(this, EntryPointAccessors.fromApplication(
                getApplicationContext(), SettingsRepositoryEntryPoint.class)
                .settingsRepository().currentAppColor());
        super.onCreate(savedInstanceState);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (!handleCallBack()) {
                    setEnabled(false);
                    try {
                        getOnBackPressedDispatcher().onBackPressed();
                    } finally {
                        setEnabled(true);
                    }
                }
            }
        });
        // Keep an active call screen awake; voice earpiece calls still use the
        // proximity wake lock to blank the display near the user's ear.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat bars =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);
        setContentView(R.layout.activity_call);
        bindViews();
        applyCallWindowInsets();
        getWindow().setCallback(new CallWindowCallback(getWindow().getCallback(), this::interceptCallKey));
        accessibilityManager = getSystemService(AccessibilityManager.class);
        firebaseCallStatusDisplaySession = new FirebaseCallStatusDisplaySession(
                firebaseCallStatusDisplayAdapter,
                firebaseEphemeralStateSource::listenToCallStatus,
                ignored -> mainHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed()) render(currentSession);
                }));
        deviceHasCamera = detectCameraHardware();
        requestedMediaType = CallMediaType.parse(
                getIntent().getStringExtra(CallLauncher.EXTRA_MEDIA_TYPE));
        if (savedInstanceState != null) {
            pendingOperation = PendingOperation.values()[Math.max(0, Math.min(
                    PendingOperation.values().length - 1,
                    savedInstanceState.getInt(STATE_PENDING_PERMISSION, 0)))];
            requestedCallId = savedInstanceState.getString(STATE_CALL_ID);
            remoteVideoSeen = savedInstanceState.getBoolean(STATE_REMOTE_VIDEO_SEEN);
        }
        callManager.attachMediaEngine(CallMediaEngineProvider.get(getApplicationContext()));
        if (requestedCallId == null) {
            requestedCallId = getIntent().getStringExtra(IncomingCallActivity.EXTRA_CALL_ID);
        }
        CallSession managerSession = callManager.session().getValue();
        boolean freshOutgoingRequest = hasOutgoingIntent()
                && !CallNotificationActionRouter.ACTION_OPEN.equals(getIntent().getAction());
        launchDecision = CallActivityLaunchPolicy.decide(
                freshOutgoingRequest,
                savedInstanceState != null,
                pendingOperation == PendingOperation.START_OUTGOING,
                requestedCallId,
                getIntent().getStringExtra(CallLauncher.EXTRA_CONVERSATION_ID),
                getIntent().getStringExtra(CallLauncher.EXTRA_PEER_USER_ID),
                managerSession);
        if (launchDecision == CallActivityLaunchPolicy.Decision.FINISH) {
            finish();
            return;
        }
        if (launchDecision == CallActivityLaunchPolicy.Decision.START_OUTGOING
                && managerSession != null && managerSession.getState() == CallState.ENDED) {
            callIdBeforeLaunch = managerSession.getCallId();
        }
        currentSession = launchDecision == CallActivityLaunchPolicy.Decision.ATTACH_TO_LIVE_CALL
                ? managerSession : null;
        startRequested = currentSession != null;
        render(currentSession);
        if (launchDecision == CallActivityLaunchPolicy.Decision.START_OUTGOING) {
            // A call placed from the missed-call alert's Call Back action retires
            // that alert: the user is acting on it, so it must not linger.
            if (getIntent().getBooleanExtra(CallNotifications.EXTRA_FROM_MISSED_CALLBACK, false)) {
                CallNotifications.clearMissed(this);
            }
            requestOperation(PendingOperation.START_OUTGOING);
        }
        bindActions();
        updateProximityWakeLock();
    }

    @Override protected void onStart() {
        super.onStart();
        if (launchDecision == CallActivityLaunchPolicy.Decision.FINISH || isFinishing()) return;
        if (accessibilityManager != null) {
            accessibilityManager.addAccessibilityStateChangeListener(accessibilityStateListener);
        }
        controlsRow.getViewTreeObserver().addOnTouchModeChangeListener(touchModeListener);
        setControlsHidden(false);
        startFirebaseCallStatusDisplay();
        if (remoteVideoBound) {
            mainHandler.removeCallbacks(remoteFlowWatcher);
            mainHandler.postDelayed(remoteFlowWatcher, 500L);
        }
        listener = new CallManager.CallListener() {
            @Override public void onCallChanged(CallSession session) {
                if (CallActivityLaunchPolicy.isStaleEnded(callIdBeforeLaunch, session)) return;
                if (CallActivityLaunchPolicy.shouldFinishOnIdle(currentSession, session)) {
                    currentSession = session;
                    firebaseCallStatusDisplaySession.onCallChanged(session);
                    detachVideoSinks();
                    mainHandler.removeCallbacks(finishEndedScreen);
                    finish();
                    return;
                }
                currentSession = session;
                firebaseCallStatusDisplaySession.onCallChanged(session);
                render(session);
                updateProximityWakeLock();
                if (session != null && session.getState() == CallState.ENDED) {
                    mainHandler.removeCallbacks(finishEndedScreen);
                    mainHandler.postDelayed(finishEndedScreen, ENDED_SCREEN_MS);
                } else {
                    mainHandler.removeCallbacks(finishEndedScreen);
                }
            }

            @Override public void onCallError(CallError error) {
                showCallError(error);
            }
        };
        callManager.addListener(listener);
        callManager.setCallVideoListener(new CallManager.CallVideoListener() {
            @Override public void onLocalVideoTrack(@Nullable Object videoTrack, boolean frontFacing) {
                CallActivity.this.onLocalVideoTrack(videoTrack, frontFacing);
            }

            @Override public void onRemoteVideoTrack(@Nullable Object videoTrack) {
                CallActivity.this.onRemoteVideoTrack(videoTrack);
            }
        });
        CallSession latestSession = callManager.session().getValue();
        if (launchDecision == CallActivityLaunchPolicy.Decision.ATTACH_TO_LIVE_CALL) {
            if (!CallActivityLaunchPolicy.matchesLiveCall(
                    requestedCallId,
                    getIntent().getStringExtra(CallLauncher.EXTRA_CONVERSATION_ID),
                    getIntent().getStringExtra(CallLauncher.EXTRA_PEER_USER_ID),
                    latestSession)) {
                finish();
                return;
            }
            currentSession = latestSession;
        } else if (launchDecision == CallActivityLaunchPolicy.Decision.START_OUTGOING) {
            if (CallActivityLaunchPolicy.isLive(latestSession)) {
                if (!CallActivityLaunchPolicy.matchesLiveCall(
                        requestedCallId,
                        getIntent().getStringExtra(CallLauncher.EXTRA_CONVERSATION_ID),
                        getIntent().getStringExtra(CallLauncher.EXTRA_PEER_USER_ID),
                        latestSession)) {
                    finish();
                    return;
                }
                launchDecision = CallActivityLaunchPolicy.Decision.ATTACH_TO_LIVE_CALL;
                currentSession = latestSession;
                startRequested = true;
            } else {
                // The manager still holds the previous call's ENDED session until the new
                // call is published; adopting it would close this screen after 1.6 s.
                currentSession = CallActivityLaunchPolicy.endedSessionToAdopt(
                        startRequested, callIdBeforeLaunch, latestSession);
            }
        }
        render(currentSession);
        firebaseCallStatusDisplaySession.onCallChanged(currentSession);
        if (currentSession != null && currentSession.getState() == CallState.ENDED) {
            mainHandler.removeCallbacks(finishEndedScreen);
            mainHandler.postDelayed(finishEndedScreen, ENDED_SCREEN_MS);
        } else {
            mainHandler.removeCallbacks(finishEndedScreen);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updateProximityWakeLock();
        if (cameraSettingsOpened) {
            cameraSettingsOpened = false;
            if (!isFinishing() && !startRequested
                    && pendingOperation == PendingOperation.START_OUTGOING) {
                requestCameraThenNotifications();
            }
        }
    }

    @Override protected void onStop() {
        if (accessibilityManager != null) {
            accessibilityManager.removeAccessibilityStateChangeListener(accessibilityStateListener);
        }
        controlsRow.getViewTreeObserver().removeOnTouchModeChangeListener(touchModeListener);
        cancelAutoHide();
        touchInProgress = false;
        revealingControlsGesture = false;
        controlsRevealedByKeyboardAtMs = -1L;
        if (firebaseStatusEvents != null) {
            firebaseStatusEvents.dispose();
            firebaseStatusEvents = null;
        }
        firebaseCallStatusDisplaySession.stop();
        // Stop ticking the on-screen duration while backgrounded; onStart() calls
        // render(), which re-arms the tick and recomputes from answeredAtMs.
        mainHandler.removeCallbacks(timerTick);
        mainHandler.removeCallbacks(remoteFlowWatcher);
        detachVideoSinks();
        callManager.setCallVideoListener(null);
        if (listener != null) {
            callManager.removeListener(listener);
            listener = null;
        }
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        releaseProximityWakeLock();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (activeDialog != null) {
            activeDialog.setOnDismissListener(null);
            activeDialog.dismiss();
            activeDialog = null;
        }
        if (firebaseStatusEvents != null) firebaseStatusEvents.dispose();
        if (firebaseCallStatusDisplaySession != null) {
            firebaseCallStatusDisplaySession.stop();
        }
        mainHandler.removeCallbacks(timerTick);
        mainHandler.removeCallbacks(finishEndedScreen);
        cancelAutoHide();
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        releaseProximityWakeLock();
        releaseVideoRenderers();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        CallSession session = callManager.session().getValue();
        if (CallActivityLaunchPolicy.isLive(session) && session.getCallId() != null) {
            outState.putString(STATE_CALL_ID, session.getCallId());
            outState.putBoolean(STATE_REMOTE_VIDEO_SEEN, remoteVideoSeen);
        }
        outState.putInt(STATE_PENDING_PERMISSION, pendingOperation.ordinal());
        super.onSaveInstanceState(outState);
    }

    @Override public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_MICROPHONE) {
            if (granted(grantResults)) {
                requestCameraThenNotifications();
            } else {
                denyPendingOperation();
            }
        } else if (requestCode == REQUEST_CAMERA) {
            if (granted(grantResults)) {
                requestNotificationPermissionThenContinue();
            } else {
                boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                        this, Manifest.permission.CAMERA);
                showCameraFallbackDialog(!rationale);
            }
        } else if (requestCode == REQUEST_NOTIFICATIONS) {
            if (!granted(grantResults)) {
                Toast.makeText(this, R.string.call_notifications_permission_needed,
                        Toast.LENGTH_LONG).show();
            }
            continuePendingOperation();
        }
    }

    private void bindViews() {
        peerName = findViewById(R.id.call_peer_name);
        peerInitials = findViewById(R.id.call_peer_initials);
        status = findViewById(R.id.call_status);
        timer = findViewById(R.id.call_timer);
        videoHeader = findViewById(R.id.call_video_header);
        videoPeerName = findViewById(R.id.call_video_peer_name);
        videoDetail = findViewById(R.id.call_video_detail);
        videoPlaceholder = findViewById(R.id.call_video_placeholder);
        e2eeBadgeCenter = findViewById(R.id.call_e2ee_badge_center);
        e2eeBadgeHeader = findViewById(R.id.call_e2ee_badge_header);
        muteButton = findViewById(R.id.call_mute);
        speakerButton = findViewById(R.id.call_speaker);
        hangUpButton = findViewById(R.id.call_hang_up);
        pulseRing = findViewById(R.id.call_pulse_ring);
        avatarWrap = findViewById(R.id.call_avatar_wrap);
        remoteVideoView = findViewById(R.id.call_remote_video);
        localVideoView = findViewById(R.id.call_local_video);
        localPreviewCard = findViewById(R.id.call_local_preview);
        cameraButton = findViewById(R.id.call_camera);
        switchCameraButton = findViewById(R.id.call_camera_switch);
        controlsRow = findViewById(R.id.call_controls_row);
    }

    private void applyCallWindowInsets() {
        View root = findViewById(R.id.call_root);
        View scroll = findViewById(R.id.call_scroll);
        if (root == null) return;
        final int headerStart = videoHeader.getPaddingStart();
        final int headerTop = videoHeader.getPaddingTop();
        final int headerEnd = videoHeader.getPaddingEnd();
        final int headerBottom = videoHeader.getPaddingBottom();
        final android.view.ViewGroup.MarginLayoutParams previewLp =
                localPreviewCard.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams m
                        ? m : null;
        final int previewTop = previewLp == null ? 0 : previewLp.topMargin;
        final int previewEnd = previewLp == null ? 0 : previewLp.getMarginEnd();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            if (scroll != null) {
                scroll.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            boolean rtl = ViewCompat.getLayoutDirection(root) == ViewCompat.LAYOUT_DIRECTION_RTL;
            videoHeader.setPaddingRelative(
                    headerStart + (rtl ? safe.right : safe.left),
                    headerTop + safe.top,
                    headerEnd + (rtl ? safe.left : safe.right),
                    headerBottom);
            if (previewLp != null) {
                previewLp.topMargin = previewTop + safe.top;
                previewLp.setMarginEnd(previewEnd + (rtl ? safe.left : safe.right));
                localPreviewCard.setLayoutParams(previewLp);
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void startFirebaseCallStatusDisplay() {
        firebaseCallStatusDisplaySession.start();
        if (!firebaseCallStatusDisplayAdapter.isEnabled()) return;
        firebaseStatusEvents = firebaseEphemeralStateSource.statusUpdates().subscribe(
                sourceStatus -> mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (sourceStatus instanceof EphemeralStateSource.SourceStatus.Ready) {
                        firebaseCallStatusDisplaySession.onSourceReady();
                    } else {
                        firebaseCallStatusDisplaySession.onSourceUnavailable();
                    }
                    render(currentSession);
                }), ignored -> mainHandler.post(() ->
                        firebaseCallStatusDisplaySession.onSourceUnavailable()));
    }

    private void bindActions() {
        muteButton.setOnClickListener(view -> {
            if (currentSession != null) callManager.setMuted(!currentSession.isMuted());
        });
        speakerButton.setOnClickListener(view -> {
            if (currentSession != null) callManager.setSpeaker(!currentSession.isSpeakerOn());
        });
        if (cameraButton != null) {
            cameraButton.setOnClickListener(view -> {
                if (currentSession != null) {
                    callManager.setCameraEnabled(!currentSession.isCameraOn());
                }
            });
        }
        if (switchCameraButton != null) {
            switchCameraButton.setOnClickListener(view -> callManager.switchCamera());
        }
        hangUpButton.setOnClickListener(view -> callManager.hangUp());
        View.OnFocusChangeListener focusListener = (view, focused) -> syncAutoHide(currentSession);
        for (View control : new View[]{muteButton, speakerButton, cameraButton, switchCameraButton, hangUpButton}) {
            if (control != null) control.setOnFocusChangeListener(focusListener);
        }
    }

    /** Controls and the elapsed-time header share the same inactivity deadline. */
    private final Runnable autoHideTick = () -> {
        autoHideScheduled = false;
        if (canAutoHide(currentSession)) setControlsHidden(true);
    };

    private boolean canAutoHide(@Nullable CallSession session) {
        return session != null && CallAutoHidePolicy.shouldAutoHide(
                session.getMediaType(), session.getState(), remoteVideoShowing)
                && (controlsRow.isInTouchMode() || !controlsRow.hasFocus())
                && (accessibilityManager == null || !accessibilityManager.isEnabled());
    }

    private void scheduleAutoHide() {
        if (autoHideScheduled || touchInProgress) return;
        autoHideScheduled = true;
        mainHandler.removeCallbacks(autoHideTick);
        long delay = CONTROLS_HIDE_DELAY_MS;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && accessibilityManager != null) {
            delay = accessibilityManager.getRecommendedTimeoutMillis((int) CONTROLS_HIDE_DELAY_MS,
                    AccessibilityManager.FLAG_CONTENT_TEXT | AccessibilityManager.FLAG_CONTENT_ICONS
                            | AccessibilityManager.FLAG_CONTENT_CONTROLS);
        }
        mainHandler.postDelayed(autoHideTick, delay);
    }

    private void cancelAutoHide() {
        autoHideScheduled = false;
        mainHandler.removeCallbacks(autoHideTick);
    }

    private void setControlsHidden(boolean hidden) {
        if (controlsHidden == hidden) return;
        controlsHidden = hidden;
        setOverlayVisibility(controlsRow, hidden ? View.INVISIBLE : View.VISIBLE);
        updateVideoHeaderVisibility();
        if (!hidden && videoHeaderInUse && currentSession != null
                && currentSession.getState() == CallState.ACTIVE) {
            renderTimer();
        }
    }

    private void setOverlayVisibility(View overlay, int visibility) {
        if (overlay.getVisibility() == visibility) return;
        overlay.animate().cancel();
        boolean reveal = overlay.getVisibility() == View.INVISIBLE && visibility == View.VISIBLE
                && android.animation.ValueAnimator.areAnimatorsEnabled();
        overlay.setAlpha(reveal ? 0f : 1f);
        overlay.setVisibility(visibility);
        if (reveal) overlay.animate().alpha(1f).setDuration(CONTROLS_REVEAL_DURATION_MS).start();
    }

    /** Reconciles the auto-hide overlay with the latest session state. */
    private void syncAutoHide(CallSession session) {
        if (!canAutoHide(session)) {
            cancelAutoHide();
            if (controlsHidden) setControlsHidden(false);
            return;
        }
        if (!controlsHidden) scheduleAutoHide();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touchInProgress = true;
            cancelAutoHide();
            revealingControlsGesture = controlsHidden && canAutoHide(currentSession);
            if (revealingControlsGesture) setControlsHidden(false);
        }
        // The first tap after hiding exposes the controls without triggering one.
        boolean handled = revealingControlsGesture || super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            revealingControlsGesture = false;
            touchInProgress = false;
            syncAutoHide(currentSession);
        }
        return handled;
    }

    private boolean interceptCallKey(KeyEvent event) {
        int keyCode = event.getKeyCode();
        boolean activationKey = isControlActivationKey(keyCode);
        if (controlsHidden && event.getAction() == KeyEvent.ACTION_DOWN
                && (activationKey || isFocusNavigationKey(keyCode))) {
            revealControlsFromKeyboard();
        }
        // The key that uncovered the controls cannot also activate a newly visible action.
        return activationKey && event.getDownTime() <= controlsRevealedByKeyboardAtMs;
    }

    private void onTouchModeChanged(boolean inTouchMode) {
        // Android can consume the first navigation key to leave touch mode.
        if (!inTouchMode && controlsHidden) {
            revealControlsFromKeyboard();
        }
    }

    private void revealControlsFromKeyboard() {
        controlsRevealedByKeyboardAtMs = SystemClock.uptimeMillis();
        setControlsHidden(false);
        // Give the framework its first focus pass before targeting any call action.
        controlsRow.post(() -> {
            if (isResumed() && !controlsHidden && !controlsRow.isInTouchMode()
                    && !controlsRow.hasFocus()) {
                muteButton.requestFocus();
            }
        });
        syncAutoHide(currentSession);
    }

    private static boolean isControlActivationKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_SPACE;
    }

    private static boolean isFocusNavigationKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_TAB || keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    private void renderCurrent() {
        render(currentSession);
    }

    private void render(CallSession session) {
        if (peerName == null) return;
        if (session == null || session.getState() == CallState.IDLE) {
            remoteVideoShowing = false;
            videoPlaceholder.setVisibility(View.GONE);
            setVideoHeaderInUse(false);
            renderE2eeBadge(null, false);
            syncAutoHide(null);
            timer.setVisibility(View.GONE);
            mainHandler.removeCallbacks(timerTick);
            String requestedName = getIntent().getStringExtra(CallLauncher.EXTRA_PEER_NAME);
            if (requestedName == null || requestedName.trim().isEmpty()) {
                requestedName = getString(R.string.call_peer_fallback);
            }
            peerName.setText(requestedName);
            peerInitials.setText(MessageUiRules.extractInitials(
                    peerName.getText() == null ? null : peerName.getText().toString()));
            status.setText(requestedMediaType == CallMediaType.VIDEO
                    ? R.string.call_state_calling_video : R.string.call_state_calling);
            status.setContentDescription(status.getText());
            updatePulseAnimation(true);
            return;
        }
        currentSession = session;
        boolean isLive = session.getState() == CallState.ACTIVE
                || session.getState() == CallState.OUTGOING_RINGING
                || session.getState() == CallState.CONNECTING
                || session.getState() == CallState.RECONNECTING_NETWORK;
        if (!isLive) detachVideoSinks();

        String name = session.getPeerDisplayName();
        if (name == null || name.trim().isEmpty()) name = getString(R.string.call_peer_fallback);
        peerInitials.setText(MessageUiRules.extractInitials(name));
        CallAvatarColorResolver.apply(this, peerInitials, name);
        CallUiModel model = CallUiModelMapper.map(
                session, firebaseCallStatusDisplaySession == null
                        ? null : firebaseCallStatusDisplaySession.display());
        boolean videoCall = session.getMediaType() == CallMediaType.VIDEO;
        boolean answered = session.getAnsweredAtMs() != null;
        boolean active = session.getState() == CallState.ACTIVE;
        boolean showTimer = model.isShowTimer() && answered;
        boolean showVideoHeader = videoCall && showTimer;
        boolean showDuration = showTimer && (!showVideoHeader || active);
        setVideoHeaderInUse(showVideoHeader);
        renderE2eeBadge(session, showVideoHeader);
        TextView visibleName = showVideoHeader ? videoPeerName : peerName;
        visibleName.setText(name);
        TextView callStatus = showVideoHeader ? videoDetail : status;
        if (!showVideoHeader || !active) {
            int statusRes = model.getSubtitleRes() != 0 ? model.getSubtitleRes() : model.getTitleRes();
            callStatus.setText(statusRes);
            callStatus.setContentDescription(callStatus.getText());
        }
        if (model.getTitleRes() != lastAnnouncedStatus) {
            View announcementSource = showVideoHeader && active ? visibleName : callStatus;
            announcementSource.announceForAccessibility(getString(model.getTitleRes()));
            lastAnnouncedStatus = model.getTitleRes();
        }
        timer.setVisibility(showTimer && !showVideoHeader ? View.VISIBLE : View.GONE);
        mainHandler.removeCallbacks(timerTick);
        if (showDuration) renderTimer();
        if (showDuration && active) mainHandler.postDelayed(timerTick, 1000L);
        muteButton.setVisibility(model.isShowMute() ? View.VISIBLE : View.GONE);
        speakerButton.setVisibility(model.isShowSpeaker() ? View.VISIBLE : View.GONE);
        hangUpButton.setVisibility(model.isShowHangUp() ? View.VISIBLE : View.GONE);
        updateToggleControl(muteButton, session.isMuted(),
                R.drawable.ic_mic_off, R.drawable.ic_mic,
                R.string.call_unmute, R.string.call_mute,
                R.string.call_mic_muted_state, R.string.call_mic_on_state);
        updateToggleControl(speakerButton, session.isSpeakerOn(),
                R.drawable.ic_volume_up, R.drawable.ic_volume_down,
                R.string.call_earpiece, R.string.call_speaker,
                R.string.call_speaker_on_state, R.string.call_speaker_off_state);
        if (model.getHangUpLabelRes() != 0) {
            setControlLabel(hangUpButton, model.getHangUpLabelRes());
        }
        remoteFlowShowing = remoteFlow.isFlowing(android.os.SystemClock.elapsedRealtime());
        remoteVideoShowing = videoCall && remoteVideoBound && isLive && remoteFlowShowing;
        if (remoteVideoShowing) remoteVideoSeen = true;
        // The scrim protects text over remote video. The fallback stage is already dark.
        videoHeader.getBackground().mutate().setAlpha(remoteVideoShowing ? 255 : 0);
        if (remoteVideoView != null) {
            remoteVideoView.setVisibility(remoteVideoShowing ? View.VISIBLE : View.GONE);
        }
        if (avatarWrap != null) {
            avatarWrap.setVisibility(remoteVideoShowing ? View.GONE : View.VISIBLE);
        }
        updatePulseAnimation(isLive && !remoteVideoShowing && (!videoCall || !active));
        updateVideoPlaceholder(videoCall && active && answered && !remoteVideoShowing);
        boolean showLocalPreview = videoCall && isLive && localVideoBound && session.isCameraOn();
        if (localPreviewCard != null) {
            localPreviewCard.setVisibility(showLocalPreview ? View.VISIBLE : View.GONE);
        }
        boolean showCameraControls = videoCall && isLive && deviceHasCamera;
        if (cameraButton != null) {
            cameraButton.setVisibility(showCameraControls ? View.VISIBLE : View.GONE);
            updateToggleControl(cameraButton, !session.isCameraOn(),
                    R.drawable.ic_videocam_off, R.drawable.ic_videocam,
                    R.string.call_camera_on, R.string.call_camera_off,
                    R.string.call_camera_off_state, R.string.call_camera_on_state);
        }
        if (switchCameraButton != null) {
            switchCameraButton.setVisibility(showCameraControls && canSwitchCamera ? View.VISIBLE : View.GONE);
            switchCameraButton.setEnabled(session.isCameraOn() && localVideoBound);
            setControlLabel(switchCameraButton, frontFacingCamera
                    ? R.string.call_switch_to_back_camera : R.string.call_switch_to_front_camera);
        }
        syncAutoHide(session);
    }

    /** Shows the lock + SAS badge only while media E2EE is active on a live call. */
    private void renderE2eeBadge(@Nullable CallSession session, boolean showVideoHeader) {
        CallE2eeBadgePolicy.Placement placement =
                CallE2eeBadgePolicy.placement(session, showVideoHeader);
        if (e2eeBadgeCenter != null) {
            boolean show = placement == CallE2eeBadgePolicy.Placement.CENTER;
            e2eeBadgeCenter.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) applyE2eeBadgeText(e2eeBadgeCenter, session);
        }
        if (e2eeBadgeHeader != null) {
            boolean show = placement == CallE2eeBadgePolicy.Placement.HEADER;
            e2eeBadgeHeader.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) applyE2eeBadgeText(e2eeBadgeHeader, session);
        }
    }

    private void applyE2eeBadgeText(TextView badge, @Nullable CallSession session) {
        String code = session == null ? null : session.getE2eeCode();
        String text = code == null || code.trim().isEmpty()
                ? getString(R.string.call_e2ee_badge_generic)
                : getString(R.string.call_e2ee_badge, code.trim());
        if (!TextUtils.equals(text, badge.getText())) badge.setText(text);
    }

    private void updateVideoPlaceholder(boolean showing) {
        if (showing) {
            String message = getString(remoteVideoSeen
                    ? R.string.call_remote_video_unavailable : R.string.call_remote_video_waiting);
            if (!TextUtils.equals(message, videoPlaceholder.getText())) videoPlaceholder.setText(message);
        }
        videoPlaceholder.setVisibility(showing ? View.VISIBLE : View.GONE);
    }

    private void updateToggleControl(Button button, boolean selected, int selectedIcon, int defaultIcon,
            @StringRes int selectedAction, @StringRes int defaultAction,
            @StringRes int selectedState, @StringRes int defaultState) {
        if (button instanceof MaterialButton materialButton) {
            materialButton.setIconResource(selected ? selectedIcon : defaultIcon);
        }
        button.setSelected(selected);
        setControlLabel(button, selected ? selectedAction : defaultAction);
        ViewCompat.setStateDescription(button, getString(selected ? selectedState : defaultState));
    }

    private void setControlLabel(Button button, @StringRes int label) {
        String description = getString(label);
        if (!TextUtils.equals(description, button.getContentDescription())) {
            button.setContentDescription(description);
        }
        if (!TextUtils.equals(description, button.getTooltipText())) {
            TooltipCompat.setTooltipText(button, description);
        }
    }

    private void setVideoHeaderInUse(boolean inUse) {
        videoHeaderInUse = inUse;
        updateVideoHeaderVisibility();
        int centerVisibility = inUse ? View.GONE : View.VISIBLE;
        peerName.setVisibility(centerVisibility);
        status.setVisibility(centerVisibility);
    }

    private void updateVideoHeaderVisibility() {
        setOverlayVisibility(videoHeader, !videoHeaderInUse ? View.GONE
                : controlsHidden ? View.INVISIBLE : View.VISIBLE);
    }

    private void updatePulseAnimation(boolean isLive) {
        if (pulseRing == null) return;
        float scale = 1.0f;
        try {
            scale = android.provider.Settings.Global.getFloat(
                    getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f);
        } catch (Exception ignored) { }
        boolean enabled = android.animation.ValueAnimator.areAnimatorsEnabled();
        boolean shouldAnimate = CallPulseAnimationPolicy.shouldAnimate(scale, enabled, isLive);

        if (shouldAnimate) {
            if (pulseAnimator == null || !pulseAnimator.isStarted()) {
                android.animation.ObjectAnimator scaleX =
                        android.animation.ObjectAnimator.ofFloat(pulseRing, "scaleX", 0.95f, 1.18f);
                android.animation.ObjectAnimator scaleY =
                        android.animation.ObjectAnimator.ofFloat(pulseRing, "scaleY", 0.95f, 1.18f);
                android.animation.ObjectAnimator alpha =
                        android.animation.ObjectAnimator.ofFloat(pulseRing, "alpha", 0.45f, 0.10f);
                scaleX.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                scaleX.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                scaleY.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                scaleY.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                alpha.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                alpha.setRepeatMode(android.animation.ValueAnimator.REVERSE);

                pulseAnimator = new android.animation.AnimatorSet();
                pulseAnimator.playTogether(scaleX, scaleY, alpha);
                pulseAnimator.setDuration(1600L);
                pulseAnimator.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
                pulseAnimator.start();
                pulseRing.setVisibility(View.VISIBLE);
            }
        } else {
            if (pulseAnimator != null) {
                pulseAnimator.cancel();
                pulseAnimator = null;
            }
            pulseRing.setScaleX(1.0f);
            pulseRing.setScaleY(1.0f);
            pulseRing.setAlpha(0.25f);
            pulseRing.setVisibility(isLive ? View.VISIBLE : View.GONE);
        }
    }

    private int lastAnnouncedStatus = 0;

    private void renderTimer() {
        if (currentSession == null || currentSession.getAnsweredAtMs() == null
                || (videoHeaderInUse && controlsHidden)) return;
        long elapsedSeconds = Math.max(0L,
                (System.currentTimeMillis() - currentSession.getAnsweredAtMs()) / 1000L);
        String formatted = CallTimerFormatter.formatSeconds(
                elapsedSeconds, getString(R.string.time_duration_mm_ss));
        TextView visibleTimer = videoHeaderInUse ? videoDetail : timer;
        visibleTimer.setText(formatted);
        visibleTimer.setContentDescription(getString(R.string.call_timer_content_description, formatted));
    }

    private boolean hasOutgoingIntent() {
        return getIntent().hasExtra(CallLauncher.EXTRA_CONVERSATION_ID)
                && getIntent().hasExtra(CallLauncher.EXTRA_PEER_USER_ID);
    }

    private void requestOperation(PendingOperation operation) {
        pendingOperation = operation;
        boolean granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                this, Manifest.permission.RECORD_AUDIO);
        Decision decision = CallPermissionHelper.microphoneDecision(granted, rationale);
        if (decision == Decision.GRANTED) {
            requestCameraThenNotifications();
        } else if (decision == Decision.SHOW_RATIONALE) {
            trackDialog(new MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.call_mic_rationale)
                    .setPositiveButton(R.string.call_permission_continue,
                            (dialog, which) -> requestMicrophonePermission())
                    .setNegativeButton(R.string.call_permission_cancel,
                            (dialog, which) -> denyPendingOperation())
                    .setOnCancelListener(dialog -> denyPendingOperation())
                    .show());
        } else {
            requestMicrophonePermission();
        }
    }

    private void requestMicrophonePermission() {
        ActivityCompat.requestPermissions(
                this, new String[] {Manifest.permission.RECORD_AUDIO}, REQUEST_MICROPHONE);
    }

    /** Camera is optional: voice flow unchanged; video requests CAMERA then falls back to voice. */
    private void requestCameraThenNotifications() {
        boolean videoRequest = pendingOperation == PendingOperation.START_OUTGOING
                && requestedMediaType == CallMediaType.VIDEO;
        if (CallCameraPolicy.shouldOfferVoiceOnly(videoRequest, deviceHasCamera)) {
            showNoCameraFallbackDialog();
            return;
        }
        if (!CallCameraPolicy.shouldRequestCamera(videoRequest, deviceHasCamera)) {
            requestNotificationPermissionThenContinue();
            return;
        }
        boolean granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                this, Manifest.permission.CAMERA);
        Decision decision = CallPermissionHelper.cameraDecision(
                granted, rationale, cameraRequestedBefore());
        if (decision == Decision.GRANTED) {
            requestNotificationPermissionThenContinue();
        } else if (decision == Decision.SHOW_RATIONALE) {
            trackDialog(new MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.call_camera_rationale)
                    .setPositiveButton(R.string.call_permission_continue,
                            (dialog, which) -> requestCameraPermission())
                    .setNegativeButton(R.string.call_permission_cancel,
                            (dialog, which) -> cancelPendingOperation())
                    .setOnCancelListener(dialog -> cancelPendingOperation())
                    .show());
        } else if (decision == Decision.OPEN_SETTINGS) {
            showCameraFallbackDialog(true);
        } else {
            requestCameraPermission();
        }
    }

    private void requestCameraPermission() {
        markCameraRequested();
        ActivityCompat.requestPermissions(
                this, new String[] {Manifest.permission.CAMERA}, REQUEST_CAMERA);
    }

    /** A video request cannot run as video on a camera-less device; offer voice. */
    private void showNoCameraFallbackDialog() {
        if (isFinishing()) return;
        trackDialog(new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.call_camera_unavailable_voice)
                .setPositiveButton(R.string.call_start_as_voice, (dialog, which) -> {
                    requestedMediaType = CallMediaType.AUDIO;
                    requestNotificationPermissionThenContinue();
                })
                .setNegativeButton(R.string.call_permission_cancel,
                        (dialog, which) -> cancelPendingOperation())
                .setOnCancelListener(dialog -> cancelPendingOperation())
                .show());
    }

    private boolean detectCameraHardware() {
        boolean feature = getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY);
        try {
            CameraManager manager = getSystemService(CameraManager.class);
            if (manager != null) {
                String[] ids = manager.getCameraIdList();
                canSwitchCamera = ids.length > 1 && hasOppositeCameras(manager, ids);
                return CallCameraPolicy.hasCamera(feature, ids.length);
            }
        } catch (CameraAccessException | RuntimeException ignored) {
            // Fall back to the manifest feature when the camera service cannot answer.
        }
        canSwitchCamera = feature && declaresFrontAndRearCameras();
        return feature;
    }

    private boolean hasOppositeCameras(CameraManager manager, String[] ids) {
        int[] facings = new int[ids.length];
        try {
            for (int i = 0; i < ids.length; i++) {
                Integer facing = manager.getCameraCharacteristics(ids[i])
                        .get(CameraCharacteristics.LENS_FACING);
                if (facing == null) return declaresFrontAndRearCameras();
                facings[i] = facing;
            }
            return CallCameraPolicy.canSwitchCamera(facings);
        } catch (CameraAccessException | RuntimeException unavailable) {
            return declaresFrontAndRearCameras();
        }
    }

    // This fallback specifically needs a rear lens. Any camera still enables video calls.
    @android.annotation.SuppressLint("UnsupportedChromeOsCameraSystemFeature")
    private boolean declaresFrontAndRearCameras() {
        PackageManager features = getPackageManager();
        return features.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
                && features.hasSystemFeature(PackageManager.FEATURE_CAMERA);
    }

    /** Denied camera demotes the requested video call to voice or closes the screen. */
    private void showCameraFallbackDialog(boolean permanentDeny) {
        if (isFinishing()) return;
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.call_camera_permission_needed)
                .setPositiveButton(R.string.call_start_as_voice, (dialog, which) -> {
                    requestedMediaType = CallMediaType.AUDIO;
                    requestNotificationPermissionThenContinue();
                })
                .setNegativeButton(R.string.call_permission_cancel,
                        (dialog, which) -> cancelPendingOperation())
                .setOnCancelListener(dialog -> cancelPendingOperation());
        if (permanentDeny) {
            builder.setNeutralButton(R.string.call_open_settings, (dialog, which) -> {
                cameraSettingsOpened = true;
                openAppSettings();
            });
        }
        trackDialog(builder.show());
    }

    private void cancelPendingOperation() {
        pendingOperation = PendingOperation.NONE;
        finish();
    }

    private boolean cameraRequestedBefore() {
        return getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(PREF_CAMERA_REQUESTED, false);
    }

    private void markCameraRequested() {
        getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit().putBoolean(PREF_CAMERA_REQUESTED, true).apply();
    }

    private void openAppSettings() {
        Intent settings = new Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException ignored) { }
    }

    @SuppressLint("InlinedApi")
    private void requestNotificationPermissionThenContinue() {
        boolean granted = Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        boolean rationale = Build.VERSION.SDK_INT >= 33
                && ActivityCompat.shouldShowRequestPermissionRationale(
                        this, Manifest.permission.POST_NOTIFICATIONS);
        Decision decision = CallPermissionHelper.notificationDecision(
                Build.VERSION.SDK_INT, granted, rationale);
        if (decision == Decision.REQUEST) {
            ActivityCompat.requestPermissions(
                    this, new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        } else if (decision == Decision.SHOW_RATIONALE) {
            trackDialog(new MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.call_notifications_rationale)
                    .setPositiveButton(R.string.call_permission_continue,
                            (dialog, which) -> ActivityCompat.requestPermissions(
                                    this, new String[] {Manifest.permission.POST_NOTIFICATIONS},
                                    REQUEST_NOTIFICATIONS))
                    .setNegativeButton(R.string.call_permission_cancel, (dialog, which) -> {
                        Toast.makeText(this, R.string.call_notifications_permission_needed,
                                Toast.LENGTH_LONG).show();
                        continuePendingOperation();
                    })
                    .setOnCancelListener(dialog -> {
                        Toast.makeText(this, R.string.call_notifications_permission_needed,
                                Toast.LENGTH_LONG).show();
                        continuePendingOperation();
                    })
                    .show());
        } else {
            continuePendingOperation();
        }
    }

    private void continuePendingOperation() {
        PendingOperation operation = pendingOperation;
        pendingOperation = PendingOperation.NONE;
        if (operation == PendingOperation.START_OUTGOING) {
            if (startRequested) return;
            startRequested = true;
            CallForegroundService.startForCall(this, requestedMediaType == CallMediaType.VIDEO);
            callManager.startOutgoing(
                    getIntent().getStringExtra(CallLauncher.EXTRA_CONVERSATION_ID),
                    getIntent().getStringExtra(CallLauncher.EXTRA_PEER_USER_ID),
                    getIntent().getStringExtra(CallLauncher.EXTRA_PEER_NAME),
                    requestedMediaType,
                    getIntent().getBooleanExtra(CallLauncher.EXTRA_E2EE_REQUIRED, false));
        } else if (operation == PendingOperation.ACCEPT_INCOMING && currentSession != null) {
            CallForegroundService.startForCall(this,
                    currentSession.getMediaType() == CallMediaType.VIDEO);
            callManager.accept(currentSession.getCallId());
        }
    }

    private void denyPendingOperation() {
        PendingOperation operation = pendingOperation;
        pendingOperation = PendingOperation.NONE;
        if (operation == PendingOperation.ACCEPT_INCOMING && currentSession != null) {
            callManager.reject(currentSession.getCallId());
        }
        showPhoneFallbackDialog(CallFailureDialogCopy.forPermissionDenied());
    }

    private void showCallError(CallError error) {
        showPhoneFallbackDialog(CallFailureDialogCopy.forCode(
                error == null ? null : error.getCode()));
    }

    private void showPhoneFallbackDialog(CallFailureDialogCopy copy) {
        if (callErrorDialogShown || isFinishing()) return;
        callErrorDialogShown = true;
        mainHandler.removeCallbacks(finishEndedScreen);
        String phone = getIntent().getStringExtra(CallLauncher.EXTRA_PEER_PHONE);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(copy.getTitleResource())
                .setMessage(copy.getReasonResource())
                .setNegativeButton(R.string.action_cancel, (dialog, which) -> finish());
        if (CallPermissionHelper.hasPhoneFallback(phone)) {
            builder.setPositiveButton(R.string.call_via_phone,
                    (dialog, which) -> dialPhone(phone));
        }
        AlertDialog shown = trackDialog(builder.show());
        shown.setOnDismissListener(dialog -> {
            if (activeDialog == shown) {
                activeDialog = null;
            }
            if (!isChangingConfigurations() && !isFinishing() && !isDestroyed()) finish();
        });
    }

    private AlertDialog trackDialog(AlertDialog opened) {
        if (activeDialog != null) {
            activeDialog.setOnDismissListener(null);
            activeDialog.dismiss();
        }
        activeDialog = opened;
        opened.setOnDismissListener(ignored -> {
            if (activeDialog == opened) {
                activeDialog = null;
            }
        });
        return opened;
    }

    private void dialPhone(String phoneNumber) {
        if (!CallPermissionHelper.hasPhoneFallback(phoneNumber)) return;
        Intent dial = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber, null));
        try {
            startActivity(dial);
        } catch (ActivityNotFoundException ignored) {
            // The number was validated; the failure means no dialer app exists.
            Toast.makeText(this, R.string.call_no_dialer_app, Toast.LENGTH_LONG).show();
        }
        finish();
    }

    private void updateProximityWakeLock() {
        if (currentSession != null && currentSession.getState() == CallState.ACTIVE
                && !currentSession.isSpeakerOn()
                && currentSession.getMediaType() != CallMediaType.VIDEO
                && isResumed()) {
            acquireProximityWakeLock();
        } else {
            releaseProximityWakeLock();
        }
    }

    private boolean isResumed() {
        return getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    private void acquireProximityWakeLock() {
        if (proximityWakeLock != null && proximityWakeLock.isHeld()) return;
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        if (powerManager == null) return;
        try {
            proximityWakeLock = powerManager.newWakeLock(
                    PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, getPackageName() + ":call-proximity");
            proximityWakeLock.setReferenceCounted(false);
            proximityWakeLock.acquire(PROXIMITY_WAKE_LOCK_TIMEOUT_MS);
        } catch (RuntimeException ignored) {
            proximityWakeLock = null;
        }
    }

    private void releaseProximityWakeLock() {
        if (proximityWakeLock != null && proximityWakeLock.isHeld()) {
            proximityWakeLock.release();
        }
        proximityWakeLock = null;
    }

    private void onLocalVideoTrack(@Nullable Object track, boolean frontFacing) {
        frontFacingCamera = frontFacing;
        if (localVideoBound && localVideoTrack != track) {
            safeRemoveSink(localVideoTrack, localVideoView);
            localVideoBound = false;
        }
        localVideoTrack = track;
        if (track instanceof org.webrtc.VideoTrack) {
            ensureVideoRenderers();
            if (renderersInitialized) {
                localVideoView.setMirror(frontFacing);
                if (!localVideoBound) {
                    ((org.webrtc.VideoTrack) track).addSink(localVideoView);
                    localVideoBound = true;
                }
            }
        }
        render(currentSession);
    }

    private void onRemoteVideoTrack(@Nullable Object track) {
        if (remoteVideoBound) {
            safeRemoveSink(remoteVideoTrack, remoteVideoView);
            safeRemoveSink(remoteVideoTrack, remoteFlowSink);
            remoteVideoBound = false;
        }
        remoteFlow.reset();
        remoteFrameBlack = false;
        remoteBlackCheckMs = 0L;
        mainHandler.removeCallbacks(remoteFlowWatcher);
        remoteVideoTrack = track;
        if (track instanceof org.webrtc.VideoTrack) {
            ensureVideoRenderers();
            if (renderersInitialized) {
                ((org.webrtc.VideoTrack) track).addSink(remoteVideoView);
                ((org.webrtc.VideoTrack) track).addSink(remoteFlowSink);
                remoteVideoBound = true;
                mainHandler.postDelayed(remoteFlowWatcher, 500L);
            }
        }
        render(currentSession);
    }

    private void ensureVideoRenderers() {
        if (renderersInitialized || remoteVideoView == null || localVideoView == null) return;
        if (isFinishing() || isDestroyed()) return;
        CallSession session = currentSession;
        if (session == null || session.getState() == CallState.ENDED
                || session.getState() == CallState.IDLE) {
            return;
        }
        CallMediaEngine engine = CallMediaEngineProvider.get(getApplicationContext());
        Object eglContext = engine == null ? null : engine.videoEglContext();
        if (!(eglContext instanceof org.webrtc.EglBase.Context)) return;
        org.webrtc.EglBase.Context sharedContext = (org.webrtc.EglBase.Context) eglContext;
        try {
            remoteVideoView.init(sharedContext, null);
            remoteVideoView.setScalingType(org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            localVideoView.init(sharedContext, null);
            // SurfaceView needs an explicit overlay z-order to float above the remote surface.
            localVideoView.setZOrderMediaOverlay(true);
            localVideoView.setScalingType(org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            renderersInitialized = true;
        } catch (RuntimeException ignored) {
            releaseVideoRenderers();
        }
    }

    private void detachVideoSinks() {
        if (localVideoBound && localVideoView != null) {
            safeRemoveSink(localVideoTrack, localVideoView);
        }
        if (remoteVideoBound && remoteVideoView != null) {
            safeRemoveSink(remoteVideoTrack, remoteVideoView);
            safeRemoveSink(remoteVideoTrack, remoteFlowSink);
        }
        mainHandler.removeCallbacks(remoteFlowWatcher);
        remoteFlow.reset();
        remoteFrameBlack = false;
        remoteBlackCheckMs = 0L;
        localVideoBound = false;
        remoteVideoBound = false;
        localVideoTrack = null;
        remoteVideoTrack = null;
    }

    private static void safeRemoveSink(
            @Nullable Object track, @Nullable org.webrtc.VideoSink sink) {
        if (!(track instanceof org.webrtc.VideoTrack) || sink == null) return;
        try {
            ((org.webrtc.VideoTrack) track).removeSink(sink);
        } catch (IllegalStateException ignored) {
            // MediaExecutor may dispose native MediaStreamTrack before UI detach runs.
        }
    }

    private void releaseVideoRenderers() {
        detachVideoSinks();
        if (remoteVideoView != null) remoteVideoView.release();
        if (localVideoView != null) localVideoView.release();
        renderersInitialized = false;
    }

    private static boolean granted(int[] grantResults) {
        return grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
    }

    private boolean handleCallBack() {
        if (currentSession == null) {
            finish();
            return true;
        }
        CallState state = currentSession.getState();
        if (state == CallState.OUTGOING_RINGING || state == CallState.INCOMING_RINGING) return true;
        if (state == CallState.CONNECTING || state == CallState.ACTIVE
                || state == CallState.RECONNECTING_NETWORK) {
            moveTaskToBack(true);
            return true;
        }
        return false;
    }
}
