package com.nexachat.feature.groupcall.ui;


import com.nexachat.feature.groupcall.service.GroupCallChannel;
import com.nexachat.feature.groupcall.model.GroupCallDiagnostics;
import com.nexachat.feature.groupcall.model.GroupCallEvents;
import com.nexachat.feature.groupcall.service.GroupCallForegroundService;
import com.nexachat.feature.groupcall.model.GroupCallLog;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
import com.nexachat.feature.groupcall.model.GroupCallPermissionPolicy;
import com.nexachat.feature.groupcall.model.GroupCallWebViewWarmup;
import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.BuildConfig;
import com.nexachat.R;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.network.client.SettingsRepositoryEntryPoint;
import com.nexachat.core.ui.theme.AppPalette;
import dagger.hilt.android.EntryPointAccessors;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import javax.inject.Inject;
import okhttp3.OkHttpClient;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Foreground-hosted group room kept alive across background/app switches and
 * configuration changes by {@link GroupCallForegroundService}. The room ends on
 * explicit Leave/Close, session invalidation, a direct-call conflict, or when
 * the OS/user destroys the screen or process.
 */
@AndroidEntryPoint
public final class GroupCallActivity extends AppCompatActivity {
    private static final String ORIGIN = "https://appassets.androidplatform.net";
    private static final String PATH = ORIGIN + "/group-call/";
    private static final String INDEX = PATH + "index.html";
    private static final String HTML = """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <link rel="stylesheet" href="group-call.css">
            <script type="module" src="group-call.js"></script></head><body></body></html>
            """;
    private static final String MICROPHONE = Manifest.permission.RECORD_AUDIO;
    private static final String CAMERA = Manifest.permission.CAMERA;
    /** Bounded wait for the window focus event before opening without it (e.g. unfocused multi-window). */
    public static final long ROOM_FOCUS_FALLBACK_MS = 750L;
    public static final String CONVERSATION = "conversation";
    public static final String VIDEO = "video";

    @Inject public OkHttpClient http;
    @Inject public TokenStore tokens;
    @Inject public SessionEvents events;
    @Inject public CallManager directCalls;
    @Inject public GroupCallEvents groupCallEvents;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase));
    }

    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final GroupCallDiagnostics diagnostics = new GroupCallDiagnostics(BuildConfig.DEBUG);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private UUID conversation;
    private boolean video;
    private long epoch;
    private WebView screen;
    private GroupCallChannel channel;
    private boolean ready;
    private boolean roomOpened;
    private boolean roomRequested;
    private boolean openRoomPosted;
    private boolean firstFrameDrawn;
    private boolean windowFocused;
    private boolean roomFocusFallbackScheduled;
    private boolean roomFocusFallbackElapsed;
    @Nullable private BroadcastReceiver leaveReceiver;
    @Nullable private AlertDialog leaveConfirmDialog;
    @Nullable private AlertDialog activePermissionDialog;
    private final Runnable roomFocusFallback = () -> {
        roomFocusFallbackScheduled = false;
        roomFocusFallbackElapsed = true;
        maybeOpenRoom();
    };
    private final Runnable openRoomRunnable = this::openRoomNow;
    private final Runnable startupTimeoutRunnable = () -> {
        if (screen != null && !ready) fail(R.string.group_call_failed);
    };
    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            ignored -> onPermissionResult());

    public static void start(@NonNull Context context, @NonNull String conversationId, boolean video) {
        context.startActivity(new Intent(context, GroupCallActivity.class)
                .putExtra(CONVERSATION, conversationId).putExtra(VIDEO, video));
    }

    /** Single-top return-to-call intent used by the ongoing notification. */
    public static Intent roomIntent(@NonNull Context context, @NonNull String conversationId, boolean video) {
        return new Intent(context, GroupCallActivity.class)
                .putExtra(CONVERSATION, conversationId)
                .putExtra(VIDEO, video)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        AppPalette.apply(this, EntryPointAccessors.fromApplication(
                getApplicationContext(), SettingsRepositoryEntryPoint.class)
                .settingsRepository().currentAppColor());
        super.onCreate(savedInstanceState);
        // Never rejoin or start capture automatically after process death.
        // Normal configuration changes are handled in place via configChanges.
        if (savedInstanceState != null) {
            GroupCallForegroundService.stop(this);
            finish();
            return;
        }
        String raw = getIntent().getStringExtra(CONVERSATION);
        try {
            conversation = UUID.fromString(raw == null ? "" : raw);
        } catch (IllegalArgumentException e) {
            fail(R.string.group_call_failed);
            return;
        }
        video = getIntent().getBooleanExtra(VIDEO, false);
        if (busy(directCalls.currentSessionSnapshot())) {
            fail(R.string.call_state_busy);
            return;
        }
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                onBackPressedInCall();
            }
        });
        showLoading();
        // Never let a pending idle warmup fire behind the permission dialog or room.
        GroupCallWebViewWarmup.cancelPendingForActivity();
        registerLeaveReceiver();
        directCalls.session().observe(this, call -> {
            if (busy(call)) finish();
        });
        subscriptions.add(events.getEvents().mergeWith(events.getLifecycleEvents())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(event -> {
                    if (event instanceof SessionEvents.Event.SessionClosing
                            || event instanceof SessionEvents.Event.LoggedOut
                            || event instanceof SessionEvents.Event.ReauthenticationRequired) finish();
                }, ignored -> finish()));
        subscriptions.add(tokens.readSessionSnapshot()
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(snapshot -> {
                    if (snapshot.getLifecycle() != SessionSnapshot.Lifecycle.ACTIVE) {
                        finish();
                        return;
                    }
                    epoch = snapshot.getEpoch();
                    if (allowed(MICROPHONE) && (!video || allowed(CAMERA))) requestOpenRoom();
                    else permissions.launch(video ? new String[]{MICROPHONE, CAMERA} : new String[]{MICROPHONE});
                }, ignored -> finish()));
    }

    private void registerLeaveReceiver() {
        leaveReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null || conversation == null) return;
                String requested = intent.getStringExtra(
                        GroupCallForegroundService.EXTRA_CONVERSATION_ID);
                if (conversation.toString().equals(requested)) {
                    GroupCallLog.d("leave from notification");
                    disposeRoom();
                    finish();
                }
            }
        };
        ContextCompat.registerReceiver(this, leaveReceiver,
                new IntentFilter(GroupCallForegroundService.ACTION_LEAVE_REQUEST),
                ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private static boolean busy(CallSession call) {
        return call != null && call.getState() != CallState.IDLE && call.getState() != CallState.ENDED;
    }

    private boolean allowed(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Routes the permission result: a first mic denial keeps the existing
     * toast-and-close flow, a permanently denied mic opens a Settings dialog,
     * and a denied camera (optional for video) offers a voice-only join.
     */
    private void onPermissionResult() {
        if (isFinishing() || isDestroyed()) return;
        GroupCallPermissionPolicy.Outcome outcome = GroupCallPermissionPolicy.afterPermissionResult(
                allowed(MICROPHONE),
                video,
                allowed(CAMERA),
                ActivityCompat.shouldShowRequestPermissionRationale(this, MICROPHONE),
                ActivityCompat.shouldShowRequestPermissionRationale(this, CAMERA));
        switch (outcome) {
            case OPEN_ROOM -> requestOpenRoom();
            case MIC_DENIED -> fail(R.string.call_mic_permission_needed);
            case MIC_SETTINGS -> showMicSettingsDialog();
            case CAMERA_VOICE_FALLBACK -> showCameraVoiceFallbackDialog(false);
            case CAMERA_SETTINGS_FALLBACK -> showCameraVoiceFallbackDialog(true);
        }
    }

    private void dismissPermissionDialog() {
        if (activePermissionDialog != null) {
            activePermissionDialog.setOnCancelListener(null);
            activePermissionDialog.setOnDismissListener(null);
            activePermissionDialog.dismiss();
            activePermissionDialog = null;
        }
    }

    private void showMicSettingsDialog() {
        if (isFinishing() || isDestroyed()) return;
        dismissPermissionDialog();
        activePermissionDialog = new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.group_call_mic_permission_settings)
                .setPositiveButton(R.string.call_open_settings, (dialog, which) -> {
                    openAppSettings();
                    finish();
                })
                .setNegativeButton(R.string.call_permission_cancel,
                        (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .show();
        activePermissionDialog.setOnDismissListener(ignored -> activePermissionDialog = null);
    }

    /** Camera is optional: continue voice-only, with Settings when permanently denied. */
    private void showCameraVoiceFallbackDialog(boolean permanentDeny) {
        if (isFinishing() || isDestroyed()) return;
        dismissPermissionDialog();
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.call_camera_permission_needed)
                .setPositiveButton(R.string.call_start_as_voice, (dialog, which) -> {
                    video = false;
                    requestOpenRoom();
                })
                .setNegativeButton(R.string.call_permission_cancel,
                        (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish());
        if (permanentDeny) {
            builder.setNeutralButton(R.string.call_open_settings, (dialog, which) -> {
                openAppSettings();
                finish();
            });
        }
        activePermissionDialog = builder.show();
        activePermissionDialog.setOnDismissListener(ignored -> activePermissionDialog = null);
    }

    private void openAppSettings() {
        Intent settings = new Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException ignored) {
            // Devices without a settings handler keep the current screen.
        }
    }

    private void fail(int message) {
        if (!isFinishing() && !isDestroyed()) {
            GroupCallLog.w("room failed res=" + message);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    /**
     * Paints a lightweight loading screen synchronously so the activity window
     * can draw and take focus without constructing a WebView. The room WebView
     * is created only after the first frame and window focus have settled.
     */
    private void showLoading() {
        setContentView(R.layout.activity_group_call_loading);
        View root = findViewById(R.id.groupCallLoading);
        if (root == null) return;
        int horizontalPadding = getResources().getDimensionPixelSize(R.dimen.space_lg);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bounds = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bounds.left + horizontalPadding, bounds.top,
                    bounds.right + horizontalPadding, bounds.bottom);
            return insets;
        });
        root.getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener() {
            private boolean handled;

            @Override public void onDraw() {
                if (handled || firstFrameDrawn) return;
                handled = true;
                firstFrameDrawn = true;
                GroupCallLog.d("loading frame drawn");
                // API 36 throws when removeOnDrawListener runs inside dispatchOnDraw.
                root.post(() -> {
                    ViewTreeObserver observer = root.getViewTreeObserver();
                    if (observer.isAlive()) observer.removeOnDrawListener(this);
                });
                maybeOpenRoom();
            }
        });
    }

    /** Records that the room should open once the loading window has drawn and settled focus. */
    private void requestOpenRoom() {
        if (isFinishing() || isDestroyed() || roomRequested) return;
        roomRequested = true;
        GroupCallLog.d("room requested");
        maybeOpenRoom();
        if (firstFrameDrawn && !windowFocused) scheduleRoomFocusFallback();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        if (hasFocus) maybeOpenRoom();
        else if (roomRequested && firstFrameDrawn) scheduleRoomFocusFallback();
    }

    private void scheduleRoomFocusFallback() {
        if (roomFocusFallbackScheduled || roomFocusFallbackElapsed || openRoomPosted) return;
        roomFocusFallbackScheduled = true;
        mainHandler.postDelayed(roomFocusFallback, ROOM_FOCUS_FALLBACK_MS);
    }

    /**
     * Opens the room only after the loading frame has been drawn and the window
     * focus event has been handled. Creating the first WebView in a process can
     * block the main thread for several seconds while Chromium loads; doing it
     * before focus settles makes WindowManager time out waiting for the focus
     * event and show an ANR dialog over the call. The fallback keeps unfocused
     * windows (for example unfocused multi-window) from waiting forever.
     */
    private void maybeOpenRoom() {
        if (!roomRequested || openRoomPosted || screen != null
                || isFinishing() || isDestroyed() || !firstFrameDrawn) return;
        if (!windowFocused && !roomFocusFallbackElapsed) {
            scheduleRoomFocusFallback();
            return;
        }
        openRoomPosted = true;
        roomFocusFallbackScheduled = false;
        mainHandler.removeCallbacks(roomFocusFallback);
        GroupCallLog.d("room open posted");
        mainHandler.post(openRoomRunnable);
    }

    // Script execution is confined to two signed APK assets. All navigation,
    // subresources, popups and permissions outside this origin are denied.
    @SuppressLint("SetJavaScriptEnabled")
    private void openRoomNow() {
        if (isFinishing() || isDestroyed() || screen != null || !roomRequested) return;
        GroupCallLog.d("room open begin video=" + video);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (WebView.getCurrentWebViewPackage() == null) {
            fail(R.string.group_call_failed);
            return;
        }
        diagnostics.enableWebViewDebugging();
        // The real room WebView supersedes any pending warmup; never let a
        // warmup timer fire behind the active call.
        GroupCallWebViewWarmup.cancelPendingForRoom();
        try {
            screen = new WebView(this);
        } catch (RuntimeException failure) {
            GroupCallLog.w("webview create failed");
            fail(R.string.group_call_failed);
            return;
        }
        WebSettings settings = screen.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setJavaScriptEnabled(true);
        screen.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        screen.setWebViewClient(new RoomClient());
        screen.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) {
                String[] resources = request.getResources();
                Uri origin = request.getOrigin();
                if (screen == null || isFinishing() || origin == null || !INDEX.equals(screen.getUrl())
                        || !"https".equals(origin.getScheme())
                        || !"appassets.androidplatform.net".equals(origin.getAuthority())) {
                    request.deny();
                    return;
                }
                for (String resource : resources) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource) && allowed(MICROPHONE)) continue;
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource) && video && allowed(CAMERA)) continue;
                    request.deny();
                    return;
                }
                request.grant(resources);
            }

            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                if (message != null) {
                    String line = diagnostics.consoleLine(
                            message.messageLevel() == null ? "" : message.messageLevel().name(),
                            message.message(), message.sourceId(), message.lineNumber());
                    if (line != null) GroupCallLog.d(line);
                }
                // Suppress WebView's own console logging; debug builds log the bounded line above.
                return true;
            }
        });
        // Keep the loading screen attached while the WebView is being created so
        // a cold Chromium start shows progress instead of a blank window.
        FrameLayout frame = new FrameLayout(this);
        ViewCompat.setOnApplyWindowInsetsListener(frame, (view, insets) -> {
            Insets bounds = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bounds.left, bounds.top, bounds.right, bounds.bottom);
            return insets;
        });
        frame.addView(screen, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        setContentView(frame);
        GroupCallLog.d("room open video=" + video);
        roomOpened = true;
        if (groupCallEvents != null && conversation != null) {
            groupCallEvents.enterRoom(conversation.toString());
        }
        if (conversation != null) {
            GroupCallNotifications.cancelIncoming(this, conversation.toString());
        }
        // Permissions are verified before the room opens, so the microphone service can start.
        GroupCallForegroundService.start(this, conversation.toString(), video);
        screen.loadUrl(INDEX);
        mainHandler.removeCallbacks(startupTimeoutRunnable);
        mainHandler.postDelayed(startupTimeoutRunnable, 12_000);
    }

    /**
     * Follows the script's effective media flag (for example camera fallback to
     * voice): updates native state and rebuilds the ongoing notification so its
     * copy and return intent match the room. Runs on the main thread.
     */
    private void onEffectiveVideoChanged(boolean nextVideo) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread(() -> onEffectiveVideoChanged(nextVideo));
            return;
        }
        if (isFinishing() || isDestroyed() || video == nextVideo) return;
        video = nextVideo;
        GroupCallLog.d("room effective video=" + video);
        if (roomOpened && conversation != null) {
            GroupCallForegroundService.update(this, conversation.toString(), video);
        }
    }

    private final class RoomClient extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (INDEX.equals(url) && request.isForMainFrame()) {
                return new WebResourceResponse("text/html", "utf-8", 200, "OK", Map.of(
                        "Cache-Control", "no-store",
                        "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                                + "media-src blob:; frame-src 'none'; base-uri 'none'; form-action 'none'"),
                        new ByteArrayInputStream(HTML.getBytes(StandardCharsets.UTF_8)));
            }
            // Exact filenames only; group-call.js imports the shared call-e2ee.js module.
            if (!request.isForMainFrame()
                    && ((PATH + "group-call.css").equals(url)
                            || (PATH + "group-call.js").equals(url)
                            || (PATH + "call-e2ee.js").equals(url))) {
                try {
                    return new WebResourceResponse(url.endsWith(".js") ? "text/javascript" : "text/css",
                            "utf-8", getAssets().open(request.getUrl().getLastPathSegment()));
                } catch (IOException ignored) {
                    // No network fallback. The startup timer reports missing assets.
                }
            }
            return new WebResourceResponse("text/plain", "utf-8", 403, "Forbidden",
                    Map.of(), new ByteArrayInputStream(new byte[0]));
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (view != screen || !INDEX.equals(url) || channel != null || isFinishing()) return;
            try {
                JSONObject options = new JSONObject().put("conversationId", conversation.toString())
                        .put("video", video)
                        .put("lang", getResources().getConfiguration().getLocales().get(0).getLanguage());
                WebMessagePort[] ports = view.createWebMessageChannel();
                channel = new GroupCallChannel(
                        http, conversation, epoch, video, GroupCallActivity.this::onEffectiveVideoChanged);
                channel.connect(ports[0], () -> ready = true, GroupCallActivity.this::finish);
                view.postWebMessage(new WebMessage(options.toString(), new WebMessagePort[]{ports[1]}),
                        Uri.parse(ORIGIN));
            } catch (JSONException | IllegalStateException e) {
                fail(R.string.group_call_failed);
            }
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            disposeRoom();
            fail(R.string.group_call_failed);
            return true;
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null) setIntent(intent);
        // singleTop: tapping the ongoing notification returns to the live room.
    }

    private void disposeRoom() {
        mainHandler.removeCallbacks(openRoomRunnable);
        mainHandler.removeCallbacks(startupTimeoutRunnable);
        if (!roomOpened && channel == null && screen == null) return;
        GroupCallLog.d("room dispose");
        boolean wasOpened = roomOpened;
        roomOpened = false;
        if (wasOpened && groupCallEvents != null && conversation != null) {
            groupCallEvents.leaveRoom(conversation.toString());
        }
        if (channel != null) channel.close();
        channel = null;
        ready = false;
        if (screen != null) {
            WebView current = screen;
            screen = null;
            current.stopLoading();
            if (current.getParent() instanceof ViewGroup parent) parent.removeView(current);
            current.destroy();
        }
        if (wasOpened) GroupCallForegroundService.stop(this);
    }

    private void onBackPressedInCall() {
        if (!roomOpened) {
            disposeRoom();
            finish();
            return;
        }
        if (isFinishing() || isDestroyed()) return;
        if (leaveConfirmDialog != null && leaveConfirmDialog.isShowing()) return;
        leaveConfirmDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.group_call_leave_confirm_title)
                .setMessage(R.string.group_call_leave_confirm_message)
                .setPositiveButton(R.string.group_call_notification_leave, (dialog, which) -> {
                    disposeRoom();
                    finish();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .setOnDismissListener(dialog -> leaveConfirmDialog = null)
                .show();
    }

    @Override protected void onDestroy() {
        mainHandler.removeCallbacks(roomFocusFallback);
        mainHandler.removeCallbacks(openRoomRunnable);
        mainHandler.removeCallbacks(startupTimeoutRunnable);
        dismissPermissionDialog();
        if (leaveConfirmDialog != null) {
            leaveConfirmDialog.setOnDismissListener(null);
            leaveConfirmDialog.dismiss();
            leaveConfirmDialog = null;
        }
        subscriptions.clear();
        disposeRoom();
        if (leaveReceiver != null) {
            try {
                unregisterReceiver(leaveReceiver);
            } catch (IllegalArgumentException ignored) {
                // Already unregistered.
            }
            leaveReceiver = null;
        }
        super.onDestroy();
    }
}
