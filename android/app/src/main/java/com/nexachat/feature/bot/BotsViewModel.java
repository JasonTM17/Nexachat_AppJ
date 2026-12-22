package com.nexachat.feature.bot;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.network.TokenRefresher;
import dagger.hilt.android.lifecycle.HiltViewModel;
import java.util.Objects;
import java.util.concurrent.Executor;
import javax.inject.Inject;

/** One parent-chat state owner; both callback admission and publication are fenced. */
@HiltViewModel
public final class BotsViewModel extends ViewModel {
    public record SessionStamp(long epoch, boolean active) { }
    public interface SessionListener { void onSession(SessionStamp stamp); }
    public interface SessionSource {
        BotRepository.Cancellable subscribe(SessionListener listener);
        boolean runIfCurrent(SessionStamp expected, Runnable action);
    }
    public record State(@Nullable String conversationId, long sessionEpoch,
                        @Nullable ConversationBotsDto confirmed, boolean loading,
                        @Nullable String pendingUsername, boolean pendingInstalled,
                        @Nullable BotRepository.Failure error, boolean sessionActive) {
        @Nullable public String getConversationId() { return conversationId; }
        public long getSessionEpoch() { return sessionEpoch; }
        @Nullable public ConversationBotsDto getConfirmed() { return confirmed; }
        public boolean isLoading() { return loading; }
        @Nullable public String getPendingUsername() { return pendingUsername; }
        public boolean isPendingInstalled() { return pendingInstalled; }
        public boolean isMutating() { return pendingUsername != null; }
        @Nullable public BotRepository.Failure getError() { return error; }
        public boolean isAvailable() {
            return sessionActive && confirmed != null && confirmed.isAvailable() && !closesAvailability(error);
        }
        public boolean canManage() {
            return isAvailable() && confirmed.canManage() && !isMutating() && error != BotRepository.Failure.NOT_ADMIN;
        }
    }

    private final Object lock = new Object();
    private final BotRepository repository;
    private final SessionSource sessions;
    private final Executor mainExecutor;
    private final MutableLiveData<State> uiState = new MutableLiveData<>();
    private BotRepository.Cancellable sessionRegistration;
    private SessionStamp stamp = new SessionStamp(0L, false);
    private String conversationId;
    private ConversationBotsDto confirmed;
    private BotRepository.Failure error;
    private Request current;
    private Request failed;
    private long generation;
    private long version;
    private boolean cleared;

    @Inject
    public BotsViewModel(BotRepository repository, TokenRefresher refresher) {
        this(repository, new RefresherSessionSource(refresher),
                action -> new Handler(Looper.getMainLooper()).post(action));
    }

    /** Test boundary for ignored cancellation and reordered main-thread publications. */
    public BotsViewModel(BotRepository repository, SessionSource sessions, Executor mainExecutor) {
        this.repository = Objects.requireNonNull(repository);
        this.sessions = Objects.requireNonNull(sessions);
        this.mainExecutor = Objects.requireNonNull(mainExecutor);
        sessionRegistration = sessions.subscribe(this::sessionChanged);
    }

    public LiveData<State> getUiState() { return uiState; }
    public State getCurrentState() { synchronized (lock) { return snapshot(); } }

    public void initialize(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return;
        BotRepository.Cancellable previous;
        synchronized (lock) {
            if (cleared || Objects.equals(this.conversationId, conversationId)) return;
            previous = detach();
            this.conversationId = conversationId;
            confirmed = null;
            error = null;
            failed = null;
            generation++;
            version++;
        }
        cancel(previous);
        publishSnapshot();
        refresh();
    }

    public void refresh() { start(null, false); }
    public boolean setInstalled(String username, boolean installed) {
        if (username == null || username.isBlank()) return false;
        return start(username, installed);
    }
    public void retry() {
        Request retry;
        synchronized (lock) { retry = failed; }
        if (retry != null && retry.username != null && getCurrentState().canManage()) {
            setInstalled(retry.username, retry.installed);
        } else refresh();
    }

    private boolean start(String username, boolean installed) {
        Request request;
        BotRepository.Cancellable previous;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null
                    || (current != null && current.username != null)) return false;
            if (username != null && (!snapshot().canManage() || confirmed.findBot(username) == null)) return false;
            previous = detach();
            request = new Request(++generation, conversationId, stamp, username, installed);
            current = request;
            error = null;
            failed = null;
            version++;
        }
        cancel(previous);
        publishSnapshot();
        synchronized (lock) { if (!isCurrent(request)) return false; }
        BotRepository.Callback callback = new BotRepository.Callback() {
            @Override public void onSuccess(ConversationBotsDto data) {
                ConversationBotsDto copy = data == null ? null : data.verifiedCopy();
                complete(request, copy, copy == null ? BotRepository.Failure.UNKNOWN : null);
            }
            @Override public void onFailure(BotRepository.Failure failure) {
                complete(request, null, failure == null ? BotRepository.Failure.UNKNOWN : failure);
            }
        };
        BotRepository.Cancellable handle;
        try {
            handle = username == null ? repository.load(request.conversationId, callback)
                    : repository.setInstalled(request.conversationId, username, installed, callback);
        } catch (RuntimeException failure) {
            complete(request, null, BotRepository.Failure.UNKNOWN);
            return true;
        }
        boolean obsolete;
        synchronized (lock) {
            obsolete = !isCurrent(request);
            if (!obsolete) request.handle = handle;
        }
        if (obsolete) cancel(handle);
        return true;
    }

    private void complete(Request request, ConversationBotsDto data, BotRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            synchronized (lock) {
                if (!isCurrent(request)) return;
                request.completed = true;
                current = null;
                if (failure == null) { confirmed = data; failed = null; }
                else failed = request;
                error = failure;
                version++;
                uiState.setValue(snapshot());
            }
        }));
    }

    private void sessionChanged(SessionStamp next) {
        BotRepository.Cancellable previous;
        synchronized (lock) {
            if (cleared || stamp.equals(next)) return;
            previous = detach();
            stamp = next;
            confirmed = null;
            error = null;
            failed = null;
            generation++;
            version++;
        }
        cancel(previous);
        publishSnapshot();
        if (next.active()) refresh();
    }

    private void publishSnapshot() {
        final State state;
        final SessionStamp expected;
        final long expectedVersion;
        synchronized (lock) { state = snapshot(); expected = stamp; expectedVersion = version; }
        mainExecutor.execute(() -> sessions.runIfCurrent(expected, () -> {
            synchronized (lock) {
                if (!cleared && version == expectedVersion && stamp.equals(expected)) uiState.setValue(state);
            }
        }));
    }
    private State snapshot() {
        return new State(conversationId, stamp.epoch(), confirmed,
                current != null && current.username == null,
                current == null ? null : current.username,
                current != null && current.installed, error, stamp.active());
    }
    private boolean isCurrent(Request request) {
        return !cleared && current == request && !request.completed && generation == request.generation
                && Objects.equals(conversationId, request.conversationId) && stamp.equals(request.stamp);
    }
    private BotRepository.Cancellable detach() {
        BotRepository.Cancellable handle = current == null ? null : current.handle;
        current = null;
        return handle;
    }
    private static void cancel(BotRepository.Cancellable handle) { if (handle != null) handle.cancel(); }
    private static boolean closesAvailability(BotRepository.Failure failure) {
        return failure == BotRepository.Failure.NOT_MEMBER || failure == BotRepository.Failure.UNAUTHORIZED
                || failure == BotRepository.Failure.BLOCKED || failure == BotRepository.Failure.E2EE
                || failure == BotRepository.Failure.NOT_FOUND;
    }

    @Override protected void onCleared() {
        BotRepository.Cancellable previous;
        synchronized (lock) { cleared = true; generation++; version++; previous = detach(); }
        cancel(previous);
        cancel(sessionRegistration);
        super.onCleared();
    }

    private static final class Request {
        final long generation;
        final String conversationId;
        final SessionStamp stamp;
        final String username;
        final boolean installed;
        BotRepository.Cancellable handle;
        boolean completed;
        Request(long generation, String conversationId, SessionStamp stamp, String username, boolean installed) {
            this.generation = generation; this.conversationId = conversationId; this.stamp = stamp;
            this.username = username; this.installed = installed;
        }
    }

    /** Uses the app's persisted TokenStore admission boundary without main-thread bootstrap IO. */
    private static final class RefresherSessionSource implements SessionSource {
        private final TokenRefresher refresher;
        private SessionStamp current = new SessionStamp(0L, false);
        RefresherSessionSource(TokenRefresher refresher) { this.refresher = refresher; }
        @Override public BotRepository.Cancellable subscribe(SessionListener listener) {
            var subscription = refresher.sessionSignals().subscribe(signal -> {
                synchronized (this) {
                    current = new SessionStamp(signal.epoch(),
                            signal instanceof TokenRefresher.SessionSignal.AdmissionChanged changed && changed.admitted());
                    listener.onSession(current);
                }
            });
            return subscription::dispose;
        }
        @Override public synchronized boolean runIfCurrent(SessionStamp expected, Runnable action) {
            if (!current.equals(expected)) return false;
            if (expected.active()) return refresher.runIfSessionCurrent(expected.epoch(), action);
            action.run(); return true;
        }
    }
}
