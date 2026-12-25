package com.nexachat.feature.groupcall.model;

import android.annotation.SuppressLint;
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
 * one never-navigated WebView with the application context after the host's
 * first frame and an idle gap. It never loads a URL, enables JavaScript,
 * grants file access, attaches a JavaScript interface, or touches WebView
 * debugging; failures are logged and never crash the app.
 *
 * <p>The warmed view is parked for the lifetime of the process and never
 * destroyed here. Destroying the last {@link WebView} in a process makes
 * Chromium run {@code AwContentsLifecycleNotifier.onLastWebViewDestroyed} on
 * the main thread, which synchronously calls
 * {@code ConnectivityManager.unregisterNetworkCallback()}. That binder call
 * can stall for tens of seconds on a busy device or emulator, blocking the
 * main looper long enough to time out JobScheduler's
 * {@code SystemJobService.onStartJob} (and trigger an ANR) right after cold
 * start. Keeping the locked-down, unattached warm view parked avoids that
 * last-WebView teardown path for the whole process.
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
    /**
     * Locked-down warm view (application context, never attached, never navigated) kept
     * until process death so Chromium skips its last-WebView network-callback teardown.
     */
    @SuppressLint("StaticFieldLeak") // deliberate process-lifetime park; destroying it is the ANR (OPS-01)
    @Nullable private static WebView parkedView;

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
     * Creates, locks down and parks one WebView for the process lifetime.
     * Package-visible with an injectable factory so JVM tests can prove the
     * lockdown settings, that the warm view is never destroyed (which would run
     * Chromium's main-thread network-callback teardown), and that no navigation
     * is ever started.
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
                // Never destroy the warm view: Chromium's last-WebView teardown unregisters its
                // network callback through a main-thread binder call that can ANR the process.
                parkedView = webView;
            }
        }
    }

    /** The parked warm view, or {@code null} before warmup has created one. */
    @VisibleForTesting
    @Nullable
    static WebView parkedViewForTests() {
        return parkedView;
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
