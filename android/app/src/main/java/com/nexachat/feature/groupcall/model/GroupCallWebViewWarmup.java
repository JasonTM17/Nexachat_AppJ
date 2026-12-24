package com.nexachat.feature.groupcall.model;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import java.lang.ref.WeakReference;
/**
 * Best-effort, once-per-process WebView warmup for the group-call room.
 *
 * <p>The first {@link WebView} created in a process loads the WebView APK,
 * Chromium native library and provider on the calling (main) thread. On slow
 * devices that can exceed the 5 s input-dispatch budget. This helper creates
 * one throwaway, never-navigated WebView with the application context after
 * the host's first frame and an idle gap, then destroys it immediately. It
 * never loads a URL, enables JavaScript, grants file access, attaches a
 * JavaScript interface, or touches WebView debugging; failures are logged and
 * never crash the app.
 *
 * <p>{@link GroupCallActivity} also shows a lightweight loading screen and
 * defers its own WebView until window focus has settled, so the first call
 * stays responsive even when no warmup has run yet.
 */
public final class GroupCallWebViewWarmup {
    /** Idle gap after the host's first frame (or last interaction) before warming. */
    public static final long IDLE_DELAY_MS = 2_500L;

    public interface WebViewFactory {
        WebView create(Context context);
    }

    private static final GroupCallWarmupState STATE = new GroupCallWarmupState();
    private static final Runnable WARM_RUNNABLE = GroupCallWebViewWarmup::warmNow;
    @Nullable private static Handler mainHandler;
    @Nullable private static WeakReference<Context> appContext;

    private GroupCallWebViewWarmup() {
    }

    private static void rememberContext(@NonNull Context context) {
        Context app = context.getApplicationContext();
        appContext = new WeakReference<>(app == null ? context : app);
    }

    /**
     * Schedules the one-shot warmup after the host's first frame. Only the
     * first call per process schedules; later calls are no-ops unless a pending
     * warmup was cancelled by the call screen.
     */
    public static void scheduleAfterFirstFrame(@NonNull Context context) {
        rememberContext(context);
        Handler handler = mainHandler();
        if (handler == null || !STATE.schedule()) return;
        handler.removeCallbacks(WARM_RUNNABLE);
        handler.postDelayed(WARM_RUNNABLE, IDLE_DELAY_MS);
        GroupCallLog.d("webview warmup scheduled");
    }

    /** Pushes the pending idle warmup back while the user is touching or typing. */
    public static void noteUserInteraction() {
        if (!STATE.postponeOnInteraction()) return;
        Handler handler = mainHandler();
        if (handler == null) return;
        handler.removeCallbacks(WARM_RUNNABLE);
        handler.postDelayed(WARM_RUNNABLE, IDLE_DELAY_MS);
    }

    /** Runs a pending warmup immediately when the app moves to the background. */
    public static void warmInBackground(@NonNull Context context) {
        rememberContext(context);
        if (!STATE.requestImmediate()) return;
        Handler handler = mainHandler();
        if (handler == null) return;
        handler.removeCallbacks(WARM_RUNNABLE);
        handler.post(WARM_RUNNABLE);
    }

    /**
     * Drops a pending warmup when the call screen opens so the timer cannot
     * fire behind a permission dialog or while the room is active. The host
     * reschedules the idle warmup when it resumes if the room never opened.
     */
    public static void cancelPendingForActivity() {
        if (!STATE.cancelForActivity()) return;
        Handler handler = mainHandler();
        if (handler != null) handler.removeCallbacks(WARM_RUNNABLE);
    }

    /** Marks the process warm when the real room is about to create its WebView. */
    public static void cancelPendingForRoom() {
        boolean pending = STATE.cancelForRoom();
        Handler handler = mainHandler();
        if (pending && handler != null) handler.removeCallbacks(WARM_RUNNABLE);
    }

    private static void warmNow() {
        if (!STATE.beginRun()) return;
        WeakReference<Context> ref = appContext;
        Context context = ref == null ? null : ref.get();
        if (context == null) return;
        GroupCallLog.d("webview warmup start");
        try {
            warm(context, WebView::new);
            GroupCallLog.d("webview warmup done");
        } catch (Throwable failure) {
            GroupCallLog.w("webview warmup failed");
        }
    }

    /**
     * Creates, locks down and destroys one throwaway WebView. Package-visible
     * with an injectable factory so JVM tests can prove the settings, the
     * unconditional destroy, and that no navigation is ever started.
     */
    @VisibleForTesting
    @SuppressWarnings("deprecation") // setDatabaseEnabled is deprecated but still honored by WebView.
    public static void warm(@NonNull Context context, @NonNull WebViewFactory factory) {
        WebView webView = null;
        try {
            webView = factory.create(context);
            if (webView == null) return;
            WebSettings settings = webView.getSettings();
            if (settings != null) {
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setJavaScriptEnabled(false);
                settings.setDomStorageEnabled(false);
                settings.setDatabaseEnabled(false);
                settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
                settings.setMediaPlaybackRequiresUserGesture(true);
            }
        } finally {
            if (webView != null) {
                try {
                    webView.destroy();
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup; the throwaway view is never attached to a window.
                }
            }
        }
    }

    @Nullable
    private static Handler mainHandler() {
        try {
            if (mainHandler == null) {
                Looper main = Looper.getMainLooper();
                if (main == null || Looper.myLooper() != main) return null;
                mainHandler = new Handler(main);
            }
            return mainHandler;
        } catch (RuntimeException ignored) {
            // JVM unit tests run against the stubbed Android Looper.
            return null;
        }
    }
}
