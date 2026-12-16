package com.nexachat.feature.groupcall;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.WindowManager;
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
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.nexachat.R;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.core.CallState;
import com.nexachat.core.network.SessionEvents;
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

/** Foreground-only group room. Leaving this screen also leaves the call. */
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
    private static final String CONVERSATION = "conversation";
    private static final String VIDEO = "video";

    @Inject OkHttpClient http;
    @Inject TokenStore tokens;
    @Inject SessionEvents events;
    @Inject CallManager directCalls;

    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private UUID conversation;
    private boolean video;
    private long epoch;
    private WebView screen;
    private GroupCallChannel channel;
    private boolean ready;
    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), ignored -> {
                if (!allowed(MICROPHONE)) fail(R.string.call_mic_permission_needed);
                else if (video && !allowed(CAMERA)) fail(R.string.call_camera_permission_needed);
                else openRoom();
            });

    public static void start(@NonNull Context context, @NonNull String conversationId, boolean video) {
        context.startActivity(new Intent(context, GroupCallActivity.class)
                .putExtra(CONVERSATION, conversationId).putExtra(VIDEO, video));
    }

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Never rejoin or start capture automatically after process death.
        if (savedInstanceState != null) {
            finish();
            return;
        }
        String raw = getIntent().getStringExtra(CONVERSATION);
        try {
            conversation = UUID.fromString(raw == null ? "" : raw);
        } catch (IllegalArgumentException e) {
            fail(R.string.call_state_failed);
            return;
        }
        video = getIntent().getBooleanExtra(VIDEO, false);
        if (busy(directCalls.currentSessionSnapshot())) {
            fail(R.string.call_state_busy);
            return;
        }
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
                    if (allowed(MICROPHONE) && (!video || allowed(CAMERA))) openRoom();
                    else permissions.launch(video ? new String[]{MICROPHONE, CAMERA} : new String[]{MICROPHONE});
                }, ignored -> finish()));
    }

    private static boolean busy(CallSession call) {
        return call != null && call.getState() != CallState.IDLE && call.getState() != CallState.ENDED;
    }

    private boolean allowed(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void fail(int message) {
        if (!isFinishing() && !isDestroyed()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    // Script execution is confined to two signed APK assets. All navigation,
    // subresources, popups and permissions outside this origin are denied.
    @SuppressLint("SetJavaScriptEnabled")
    private void openRoom() {
        if (isFinishing() || isDestroyed() || screen != null) return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout frame = new FrameLayout(this);
        ViewCompat.setOnApplyWindowInsetsListener(frame, (view, insets) -> {
            Insets bounds = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bounds.left, bounds.top, bounds.right, bounds.bottom);
            return insets;
        });
        setContentView(frame);
        if (WebView.getCurrentWebViewPackage() == null) {
            fail(R.string.call_state_failed);
            return;
        }
        screen = new WebView(this);
        frame.addView(screen, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        WebSettings settings = screen.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setJavaScriptEnabled(true);
        screen.setWebViewClient(new RoomClient());
        screen.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) {
                String[] resources = request.getResources();
                Uri origin = request.getOrigin();
                if (screen == null || isFinishing() || !INDEX.equals(screen.getUrl())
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
        });
        screen.loadUrl(INDEX);
        screen.postDelayed(() -> {
            if (screen != null && !ready) fail(R.string.call_state_failed);
        }, 12_000);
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
            if (!request.isForMainFrame()
                    && ((PATH + "group-call.css").equals(url) || (PATH + "group-call.js").equals(url))) {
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
                channel = new GroupCallChannel(http, conversation, epoch, video);
                channel.connect(ports[0], () -> ready = true, GroupCallActivity.this::finish);
                view.postWebMessage(new WebMessage(options.toString(), new WebMessagePort[]{ports[1]}),
                        Uri.parse(ORIGIN));
            } catch (JSONException | IllegalStateException e) {
                fail(R.string.call_state_failed);
            }
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            disposeRoom();
            fail(R.string.call_state_failed);
            return true;
        }
    }

    @Override protected void onStop() {
        if (screen != null) {
            disposeRoom();
            finish();
        }
        super.onStop();
    }

    private void disposeRoom() {
        if (channel != null) channel.close();
        channel = null;
        if (screen != null) {
            WebView current = screen;
            screen = null;
            if (current.getParent() instanceof ViewGroup parent) parent.removeView(current);
            current.destroy();
        }
    }

    @Override protected void onDestroy() {
        subscriptions.clear();
        disposeRoom();
        super.onDestroy();
    }
}
