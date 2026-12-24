package com.nexachat.notification.policy;

import android.annotation.SuppressLint;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.api.PresenceApi;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;
/**
 * Tracks the visible chat so its own push cannot interrupt the active
 * conversation, and reports that account focus to the server. Android
 * suppresses message alerts only for that foreground conversation; other
 * visible screens still receive heads-up/bubble notifications.
 *
 * <p>Reports are fire-and-forget. While a conversation stays open, a repeating refresh keeps
 * the report fresh past the TTL; leaving the chat clears it immediately.
 */
@Singleton
public final class ForegroundConversationTracker {

    /** Refresh cadence; comfortably inside the server's report TTL. */
    public static final long REFRESH_INTERVAL_MS = 60_000L;

    private final AtomicReference<String> currentConversation = new AtomicReference<>();
    @Nullable private final PresenceApi presenceApi;
    private final ScheduledExecutorService refreshExecutor;
    private final AtomicReference<ScheduledFuture<?>> refreshTask = new AtomicReference<>();

    @Inject
    public ForegroundConversationTracker(@NonNull PresenceApi presenceApi) {
        this(presenceApi, defaultRefreshExecutor());
    }

    public ForegroundConversationTracker(
            @NonNull PresenceApi presenceApi,
            @NonNull ScheduledExecutorService refreshExecutor) {
        this.presenceApi = presenceApi;
        this.refreshExecutor = refreshExecutor;
    }

    public void onConversationResumed(@NonNull String conversationId) {
        if (conversationId.isBlank()) {
            return;
        }
        currentConversation.set(conversationId);
        reportToServer(conversationId);
        scheduleRefresh(conversationId);
    }

    public void onConversationPaused(@NonNull String conversationId) {
        // Only the conversation that still owns the tracker may cancel its refresh
        // or clear the server-side report; a stale fragment must not un-focus a
        // newer chat or stop that chat's focus refresh.
        if (currentConversation.compareAndSet(conversationId, null)) {
            cancelRefresh();
            clearOnServer();
        }
    }

    public boolean isForegroundConversation(@Nullable String conversationId) {
        return conversationId != null && conversationId.equals(currentConversation.get());
    }

    private void reportToServer(@NonNull String conversationId) {
        PresenceApi api = presenceApi;
        if (api == null) {
            return;
        }
        try {
            Call<Void> call = api.report(new PresenceApi.ActiveConversationRequest(conversationId));
            call.enqueue(SWALLOW);
        } catch (RuntimeException ignored) {
            // Reporting is best-effort; the TTL makes silence safe.
        }
    }

    private void clearOnServer() {
        PresenceApi api = presenceApi;
        if (api == null) {
            return;
        }
        try {
            api.clear().enqueue(SWALLOW);
        } catch (RuntimeException ignored) {
            // The server TTL also expires on its own.
        }
    }

    @SuppressLint("LambdaLast")
    private void scheduleRefresh(@NonNull String conversationId) {
        cancelRefresh();
        ScheduledFuture<?> task = refreshExecutor.scheduleWithFixedDelay(
                () -> {
                    if (conversationId.equals(currentConversation.get())) {
                        reportToServer(conversationId);
                    }
                },
                REFRESH_INTERVAL_MS,
                REFRESH_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
        if (!refreshTask.compareAndSet(null, task)) {
            task.cancel(false);
        }
    }

    private void cancelRefresh() {
        ScheduledFuture<?> task = refreshTask.getAndSet(null);
        if (task != null) {
            task.cancel(false);
        }
    }

    private static ScheduledExecutorService defaultRefreshExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nexachat-focus-refresh");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Fire-and-forget callback: any transport outcome is acceptable. */
    private static final Callback<Void> SWALLOW = new Callback<Void>() {
        @Override
        public void onResponse(@NonNull Call<Void> call, @NonNull Response<Void> response) {
        }

        @Override
        public void onFailure(@NonNull Call<Void> call, @NonNull Throwable throwable) {
        }
    };
}
