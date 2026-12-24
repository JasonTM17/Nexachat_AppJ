package com.nexachat.feature.bot.viewmodel;


import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.BotPageDto;
import com.nexachat.feature.bot.repository.BotRepository;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import com.nexachat.feature.bot.repository.RetrofitBotRepository;
import com.nexachat.feature.bot.model.SlashCommandRules;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.network.client.TokenRefresher;
import dagger.hilt.android.lifecycle.HiltViewModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;

/** One parent-chat state owner; conversation and discovery callbacks are fenced separately. */
@HiltViewModel
public final class BotsViewModel extends ViewModel {
    public static final int DISCOVERY_PAGE_SIZE = 20;
    public static final long DISCOVERY_DEBOUNCE_MS = 300L;

    private static final ScheduledExecutorService DEBOUNCE =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "bot-discovery-debounce");
                thread.setDaemon(true);
                return thread;
            });

    public record SessionStamp(long epoch, boolean active) { }
    public interface SessionListener { void onSession(SessionStamp stamp); }
    public interface SessionSource {
        BotRepository.Cancellable subscribe(SessionListener listener);
        boolean runIfCurrent(SessionStamp expected, Runnable action);
    }
    public interface Scheduler {
        BotRepository.Cancellable schedule(long delayMillis, Runnable task);
    }

    /** Separately tracked username-prefix discovery page state. */
    public record Discovery(String query, List<BotDto> items, @Nullable String nextCursor,
                            boolean loading, boolean loadingMore,
                            @Nullable BotRepository.Failure error,
                            @Nullable BotRepository.Failure loadMoreError) {
        public String getQuery() { return query; }
        public List<BotDto> getItems() { return items; }
        @Nullable public String getNextCursor() { return nextCursor; }
        public boolean isLoading() { return loading; }
        public boolean isLoadingMore() { return loadingMore; }
        @Nullable public BotRepository.Failure getError() { return error; }
        @Nullable public BotRepository.Failure getLoadMoreError() { return loadMoreError; }
        public boolean hasMore() { return nextCursor != null; }
        public boolean canLoadMore() { return nextCursor != null && !loading && !loadingMore; }
        public static Discovery empty(String query) {
            return new Discovery(query == null ? "" : query, List.of(), null, false, false, null, null);
        }
    }

    public record State(@Nullable String conversationId, long sessionEpoch,
                        @Nullable ConversationBotsDto confirmed, boolean loading,
                        @Nullable String pendingUsername, boolean pendingInstalled,
                        @Nullable BotRepository.Failure error, boolean sessionActive,
                        Discovery discovery) {
        /** Source-compatible constructor for callers/tests predating discovery state. */
        public State(@Nullable String conversationId, long sessionEpoch,
                     @Nullable ConversationBotsDto confirmed, boolean loading,
                     @Nullable String pendingUsername, boolean pendingInstalled,
                     @Nullable BotRepository.Failure error, boolean sessionActive) {
            this(conversationId, sessionEpoch, confirmed, loading, pendingUsername,
                    pendingInstalled, error, sessionActive, Discovery.empty(""));
        }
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
        public Discovery getDiscovery() { return discovery; }
        public String getDiscoveryQuery() { return discovery.getQuery(); }
        public List<BotDto> getDiscoveryItems() { return discovery.getItems(); }
        @Nullable public String getDiscoveryNextCursor() { return discovery.getNextCursor(); }
        public boolean isDiscoveryLoading() { return discovery.isLoading(); }
        public boolean isDiscoveryLoadingMore() { return discovery.isLoadingMore(); }
        @Nullable public BotRepository.Failure getDiscoveryError() { return discovery.getError(); }
        @Nullable public BotRepository.Failure getDiscoveryLoadMoreError() {
            return discovery.getLoadMoreError();
        }
    }

    /** Opaque selection fence: revalidated against latest confirmed metadata on insertion. */
    public record CommandSelection(long generation, String conversationId, long sessionEpoch,
                                   String botId, String username, String command) {
        public long getGeneration() { return generation; }
        public String getConversationId() { return conversationId; }
        public long getSessionEpoch() { return sessionEpoch; }
        public String getBotId() { return botId; }
        public String getUsername() { return username; }
        public String getCommand() { return command; }
    }

    private final Object lock = new Object();
    private final BotRepository repository;
    private final SessionSource sessions;
    private final Executor mainExecutor;
    private final Scheduler scheduler;
    private final MutableLiveData<State> uiState = new MutableLiveData<>();
    private final Map<String, Long> metadataVersions = new HashMap<>();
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

    private String discoveryQuery = "";
    private boolean discoveryQueryValid = true;
    private List<BotDto> discoveryItems = List.of();
    @Nullable private String discoveryNextCursor;
    @Nullable private BotRepository.Failure discoveryError;
    @Nullable private BotRepository.Failure discoveryLoadMoreError;
    private DiscoveryRequest discoveryCurrent;
    private long discoveryGeneration;
    @Nullable private BotRepository.Cancellable scheduledDiscovery;
    private long scheduledDiscoveryToken;

    private long selectionGeneration;
    private long ownerMetadataRevision;
    private long ownerMetadataHandled;
    private boolean resumeHandled;

    @Inject
    public BotsViewModel(BotRepository repository, TokenRefresher refresher) {
        this(repository, new RefresherSessionSource(refresher),
                action -> new Handler(Looper.getMainLooper()).post(action));
    }

    /** Test boundary for ignored cancellation and reordered main-thread publications. */
    public BotsViewModel(BotRepository repository, SessionSource sessions, Executor mainExecutor) {
        this(repository, sessions, mainExecutor, delayed(mainExecutor));
    }

    /** Test boundary with explicit deterministic discovery debounce scheduling. */
    public BotsViewModel(BotRepository repository, SessionSource sessions, Executor mainExecutor,
                         Scheduler scheduler) {
        this.repository = Objects.requireNonNull(repository);
        this.sessions = Objects.requireNonNull(sessions);
        this.mainExecutor = Objects.requireNonNull(mainExecutor);
        this.scheduler = Objects.requireNonNull(scheduler);
        sessionRegistration = sessions.subscribe(this::sessionChanged);
    }

    private static Scheduler delayed(Executor mainExecutor) {
        return (delayMillis, task) -> {
            ScheduledFuture<?> future = DEBOUNCE.schedule(
                    () -> mainExecutor.execute(task), delayMillis, TimeUnit.MILLISECONDS);
            return () -> future.cancel(false);
        };
    }

    public LiveData<State> getUiState() { return uiState; }
    public State getCurrentState() { synchronized (lock) { return snapshot(); } }

    public void initialize(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return;
        BotRepository.Cancellable previous;
        BotRepository.Cancellable previousDiscovery;
        BotRepository.Cancellable scheduled;
        synchronized (lock) {
            if (cleared || Objects.equals(this.conversationId, conversationId)) return;
            previous = detach();
            previousDiscovery = detachDiscovery();
            scheduled = detachScheduled();
            this.conversationId = conversationId;
            confirmed = null;
            error = null;
            failed = null;
            metadataVersions.clear();
            resetDiscoveryLocked("");
            generation++;
            version++;
            selectionGeneration++;
            resumeHandled = false;
        }
        cancel(previous);
        cancel(previousDiscovery);
        cancel(scheduled);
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

    // ---- Discovery: separate q/page/cursor state, never installed state ----

    public void setDiscoveryQueryDraft(@Nullable String raw) {
        String normalized;
        boolean valid;
        try {
            normalized = RetrofitBotRepository.normalizeDiscoveryQuery(raw);
            valid = true;
        } catch (IllegalArgumentException invalid) {
            normalized = fallbackNormalize(raw);
            valid = false;
        }
        BotRepository.Cancellable scheduled;
        BotRepository.Cancellable previousDiscovery;
        synchronized (lock) {
            if (cleared) return;
            scheduled = detachScheduled();
            previousDiscovery = detachDiscovery();
            discoveryQuery = normalized;
            discoveryQueryValid = valid;
            discoveryItems = List.of();
            discoveryNextCursor = null;
            discoveryLoadMoreError = null;
            discoveryError = valid ? null : BotRepository.Failure.VALIDATION;
            discoveryGeneration++;
            version++;
        }
        cancel(scheduled);
        cancel(previousDiscovery);
        publishSnapshot();
    }

    /** Bounded 300ms coalescing debounce; never issues a network call per keystroke. */
    public void scheduleDiscoveryQuery(@Nullable String raw) {
        setDiscoveryQueryDraft(raw);
        boolean valid;
        try {
            RetrofitBotRepository.normalizeDiscoveryQuery(raw);
            valid = true;
        } catch (IllegalArgumentException invalid) {
            valid = false;
        }
        if (!valid) return;
        final long token;
        final String expectedQuery;
        final String expectedConversation;
        final SessionStamp expectedStamp;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null) return;
            token = ++scheduledDiscoveryToken;
            expectedQuery = discoveryQuery;
            expectedConversation = conversationId;
            expectedStamp = stamp;
        }
        BotRepository.Cancellable handle = scheduler.schedule(DISCOVERY_DEBOUNCE_MS, () -> {
            synchronized (lock) {
                if (cleared || scheduledDiscoveryToken != token || !stamp.equals(expectedStamp)
                        || !Objects.equals(conversationId, expectedConversation)
                        || !Objects.equals(discoveryQuery, expectedQuery)
                        || !discoveryQueryValid) return;
            }
            submitDiscoveryQuery();
        });
        boolean stale;
        synchronized (lock) {
            stale = cleared || scheduledDiscoveryToken != token;
            if (!stale) scheduledDiscovery = handle;
        }
        if (stale) cancel(handle);
    }

    /** Explicit search submit; resets page state and starts one bounded first-page request. */
    public boolean submitDiscoveryQuery() {
        BotRepository.Cancellable scheduled;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null) return false;
            scheduled = detachScheduled();
        }
        cancel(scheduled);
        String query;
        synchronized (lock) {
            if (!discoveryQueryValid) return false;
            query = discoveryQuery;
        }
        return startDiscovery(query, null, false);
    }

    public boolean searchDiscovery(@Nullable String raw) {
        setDiscoveryQueryDraft(raw);
        return submitDiscoveryQuery();
    }

    public boolean loadMoreDiscovery() {
        String query;
        String cursor;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null || discoveryCurrent != null
                    || discoveryNextCursor == null || discoveryNextCursor.isEmpty()
                    || !discoveryQueryValid) return false;
            query = discoveryQuery;
            cursor = discoveryNextCursor;
        }
        return startDiscovery(query, cursor, true);
    }

    public boolean retryDiscovery() {
        String query;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null || discoveryError == null
                    || discoveryCurrent != null || !discoveryQueryValid) return false;
            query = discoveryQuery;
        }
        return startDiscovery(query, null, false);
    }

    public boolean retryDiscoveryLoadMore() {
        String query;
        String cursor;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null || discoveryLoadMoreError == null
                    || discoveryCurrent != null || discoveryNextCursor == null
                    || discoveryNextCursor.isEmpty() || !discoveryQueryValid) return false;
            query = discoveryQuery;
            cursor = discoveryNextCursor;
        }
        return startDiscovery(query, cursor, true);
    }

    private boolean startDiscovery(String query, @Nullable String cursor, boolean append) {
        DiscoveryRequest request;
        BotRepository.Cancellable previous;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null) return false;
            if (!Objects.equals(query, discoveryQuery) || !discoveryQueryValid) return false;
            if (append) {
                if (discoveryCurrent != null || discoveryNextCursor == null
                        || !Objects.equals(cursor, discoveryNextCursor)) return false;
                discoveryLoadMoreError = null;
            } else {
                discoveryError = null;
            }
            previous = detachDiscovery();
            discoveryGeneration++;
            request = new DiscoveryRequest(discoveryGeneration, conversationId, stamp,
                    query, cursor, append);
            discoveryCurrent = request;
            version++;
        }
        cancel(previous);
        publishSnapshot();
        synchronized (lock) { if (!isCurrentDiscovery(request)) return false; }
        BotRepository.DiscoveryCallback callback = new BotRepository.DiscoveryCallback() {
            @Override public void onSuccess(BotPageDto page) {
                BotPageDto copy = page == null ? null : page.verifiedCopy();
                completeDiscovery(request, copy, copy == null ? BotRepository.Failure.UNKNOWN : null);
            }
            @Override public void onFailure(BotRepository.Failure failure) {
                completeDiscovery(request, null, failure == null ? BotRepository.Failure.UNKNOWN : failure);
            }
        };
        BotRepository.Cancellable handle;
        try {
            handle = repository.discover(request.query, DISCOVERY_PAGE_SIZE, request.cursor, callback);
        } catch (RuntimeException failure) {
            completeDiscovery(request, null, BotRepository.Failure.UNKNOWN);
            return true;
        }
        boolean obsolete;
        synchronized (lock) {
            obsolete = !isCurrentDiscovery(request);
            if (!obsolete) request.handle = handle;
        }
        if (obsolete) cancel(handle);
        return true;
    }

    private void completeDiscovery(DiscoveryRequest request, @Nullable BotPageDto page,
                                   @Nullable BotRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            synchronized (lock) {
                if (!isCurrentDiscovery(request)) return;
                request.completed = true;
                discoveryCurrent = null;
                BotRepository.Failure resultFailure = failure;
                if (resultFailure == null) {
                    if (page == null) {
                        resultFailure = BotRepository.Failure.UNKNOWN;
                    } else if (page.getNextCursor() != null
                            && page.getNextCursor().equals(request.cursor)) {
                        resultFailure = BotRepository.Failure.UNKNOWN;
                    } else if (request.append && page.getItems().isEmpty()
                            && page.getNextCursor() != null) {
                        resultFailure = BotRepository.Failure.UNKNOWN;
                    }
                }
                if (resultFailure == null) {
                    discoveryItems = overlayConfirmed(request.append
                            ? mergeDiscovery(discoveryItems, page.getItems())
                            : mergeDiscovery(List.of(), page.getItems()));
                    discoveryNextCursor = page.getNextCursor();
                    discoveryError = null;
                    discoveryLoadMoreError = null;
                } else if (request.append) {
                    discoveryLoadMoreError = resultFailure;
                } else {
                    discoveryError = resultFailure;
                }
                version++;
                uiState.setValue(snapshot());
            }
        }));
    }

    // ---- Selection revalidation: latest confirmed install/identity/command only ----

    @Nullable
    public CommandSelection selectCommand(String conversationId, long sessionEpoch,
                                           @Nullable SlashCommandRules.Candidate candidate) {
        if (candidate == null) return null;
        return selectCommand(conversationId, sessionEpoch, candidate.getBotId(),
                candidate.getUsername(), candidate.getCommand());
    }

    @Nullable
    public CommandSelection selectCommand(String conversationId, long sessionEpoch,
                                           @Nullable String botId, @Nullable String username,
                                           @Nullable String command) {
        synchronized (lock) {
            if (cleared || conversationId == null || !conversationId.equals(this.conversationId)
                    || !stamp.active() || stamp.epoch() != sessionEpoch || confirmed == null
                    || !snapshot().isAvailable()) return null;
            SlashCommandRules.Candidate current = SlashCommandRules.currentCandidate(
                    confirmed, botId, username, command);
            if (current == null) return null;
            return new CommandSelection(selectionGeneration, conversationId, sessionEpoch,
                    current.getBotId(), current.getUsername(), current.getCommand());
        }
    }

    @Nullable
    public SlashCommandRules.Candidate currentCommandCandidate(@Nullable String botId,
                                                                @Nullable String username,
                                                                @Nullable String command) {
        synchronized (lock) {
            if (cleared || !stamp.active() || confirmed == null || !snapshot().isAvailable()) return null;
            return SlashCommandRules.currentCandidate(confirmed, botId, username, command);
        }
    }

    @Nullable
    public SlashCommandRules.Insertion insertSelected(String text, @Nullable CommandSelection selection) {
        return insertSelected(text, selection,
                new SlashCommandRules.Eligibility(false, false, false, false, false));
    }

    /** Revalidates selection scope/generation and freshest installed metadata before insertion. */
    @Nullable
    public SlashCommandRules.Insertion insertSelected(String text, @Nullable CommandSelection selection,
                                                       @Nullable SlashCommandRules.Eligibility eligibility) {
        if (selection == null || eligibility == null || !eligibility.isEligible()) return null;
        synchronized (lock) {
            if (cleared || !stamp.active() || selection.generation != selectionGeneration
                    || !Objects.equals(conversationId, selection.conversationId)
                    || stamp.epoch() != selection.sessionEpoch || confirmed == null) return null;
            State state = snapshot();
            if (!state.isAvailable() || state.isMutating() || state.isLoading()) return null;
            SlashCommandRules.Candidate current = SlashCommandRules.currentCandidate(
                    confirmed, selection.botId, selection.username, selection.command);
            if (current == null) return null;
            return SlashCommandRules.insert(text, current);
        }
    }

    // ---- Lifecycle/owner metadata refresh fences ----

    /** Owner profile/commands/lifecycle change: refetch complete metadata once, never undo older GETs. */
    public void notifyOwnerMetadataChanged(@Nullable String botId) {
        boolean startNow;
        synchronized (lock) {
            if (cleared) return;
            ownerMetadataRevision++;
            selectionGeneration++;
            startNow = current == null && stamp.active() && conversationId != null;
            // A read in flight or a pending mutation completes first; completion then starts
            // at most one follow-up for the newer revision. Older GET responses cannot undo.
        }
        if (startNow) start(null, false);
    }

    /** Lifecycle resume hook: refetch once per resume without per-keystroke/slash traffic. */
    public void onHostResume() {
        boolean startNow;
        synchronized (lock) {
            if (cleared || resumeHandled) return;
            resumeHandled = true;
            startNow = stamp.active() && conversationId != null && current == null;
        }
        if (startNow) refresh();
    }

    public void onHostPause() {
        synchronized (lock) { resumeHandled = false; }
    }

    private boolean start(String username, boolean installed) {
        Request request;
        BotRepository.Cancellable previous;
        synchronized (lock) {
            if (cleared || !stamp.active() || conversationId == null
                    || (current != null && current.username != null)) return false;
            if (username != null && (!snapshot().canManage() || !isKnownInstallTarget(username))) return false;
            previous = detach();
            request = new Request(++generation, conversationId, stamp, username, installed);
            request.metadataRevision = ownerMetadataRevision;
            if (username == null) ownerMetadataHandled = ownerMetadataRevision;
            selectionGeneration++;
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

    /** Confirmed rows and the current discovery page are the only valid username targets. */
    private boolean isKnownInstallTarget(String username) {
        if (confirmed != null && confirmed.findBot(username) != null) return true;
        for (BotDto item : discoveryItems) {
            if (item != null && username.equals(item.getUsername())) return true;
        }
        return failed != null && username.equals(failed.username);
    }

    private void complete(Request request, ConversationBotsDto data, BotRepository.Failure failure) {
        mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
            boolean metadataFollowUp = false;
            synchronized (lock) {
                if (!isCurrent(request)) return;
                request.completed = true;
                current = null;
                BotRepository.Failure resultFailure = failure;
                if (resultFailure == null && (data == null || !acceptMetadata(data))) {
                    resultFailure = BotRepository.Failure.UNKNOWN;
                }
                if (resultFailure == null) {
                    confirmed = data;
                    failed = null;
                    selectionGeneration++;
                    mergeDiscoveryWithConfirmed();
                } else {
                    failed = request;
                }
                error = resultFailure;
                version++;
                if (ownerMetadataRevision > ownerMetadataHandled && stamp.active()
                        && conversationId != null) {
                    metadataFollowUp = true;
                }
                uiState.setValue(snapshot());
            }
            if (metadataFollowUp) start(null, false);
        }));
    }

    /** Rejects any complete response containing per-bot metadata older than already confirmed. */
    private boolean acceptMetadata(ConversationBotsDto data) {
        for (BotDto bot : data.getBots()) {
            String id = bot.getId();
            Long version = bot.getMetadataVersion();
            if (id == null || version == null) return false;
            Long seen = metadataVersions.get(id);
            if (seen != null && version < seen) return false;
        }
        for (BotDto bot : data.getBots()) {
            metadataVersions.merge(bot.getId(), bot.getMetadataVersion(), Math::max);
        }
        return true;
    }

    private void sessionChanged(SessionStamp next) {
        BotRepository.Cancellable previous;
        BotRepository.Cancellable previousDiscovery;
        BotRepository.Cancellable scheduled;
        synchronized (lock) {
            if (cleared || stamp.equals(next)) return;
            previous = detach();
            previousDiscovery = detachDiscovery();
            scheduled = detachScheduled();
            stamp = next;
            confirmed = null;
            error = null;
            failed = null;
            metadataVersions.clear();
            resetDiscoveryLocked("");
            generation++;
            version++;
            selectionGeneration++;
            resumeHandled = false;
        }
        cancel(previous);
        cancel(previousDiscovery);
        cancel(scheduled);
        publishSnapshot();
        if (next.active()) refresh();
    }

    private void resetDiscoveryLocked(String query) {
        discoveryQuery = query == null ? "" : query;
        discoveryQueryValid = true;
        discoveryItems = List.of();
        discoveryNextCursor = null;
        discoveryError = null;
        discoveryLoadMoreError = null;
        discoveryGeneration++;
    }

    private List<BotDto> mergeDiscovery(List<BotDto> first, List<BotDto> second) {
        Map<String, BotDto> byId = new LinkedHashMap<>();
        for (BotDto bot : first) {
            if (bot != null && bot.getId() != null) byId.put(bot.getId(), bot);
        }
        for (BotDto bot : second) {
            if (bot == null || bot.getId() == null) continue;
            BotDto existing = byId.get(bot.getId());
            if (existing == null) {
                byId.put(bot.getId(), bot);
            } else if (versionOf(bot) > versionOf(existing)) {
                byId.put(bot.getId(), bot);
            }
        }
        return List.copyOf(byId.values());
    }

    /** Mutation/confirmation merges row status by UUID; discovery never replaces installed state. */
    private void mergeDiscoveryWithConfirmed() {
        if (discoveryItems.isEmpty()) return;
        discoveryItems = overlayConfirmed(discoveryItems);
    }

    private List<BotDto> overlayConfirmed(List<BotDto> items) {
        if (confirmed == null) return List.copyOf(items);
        List<BotDto> merged = new ArrayList<>(items.size());
        for (BotDto item : items) {
            BotDto fresh = confirmed.findBotById(item.getId());
            if (fresh == null) {
                merged.add(item.withInstalled(false));
            } else if (versionOf(fresh) >= versionOf(item)) {
                merged.add(fresh);
            } else {
                merged.add(item.withInstalled(true));
            }
        }
        return List.copyOf(merged);
    }

    private static long versionOf(BotDto bot) {
        Long version = bot.getMetadataVersion();
        return version == null ? 0L : version;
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
                current != null && current.installed, error, stamp.active(),
                new Discovery(discoveryQuery, discoveryItems, discoveryNextCursor,
                        discoveryCurrent != null && !discoveryCurrent.append,
                        discoveryCurrent != null && discoveryCurrent.append,
                        discoveryError, discoveryLoadMoreError));
    }
    private boolean isCurrent(Request request) {
        return !cleared && current == request && !request.completed && generation == request.generation
                && Objects.equals(conversationId, request.conversationId) && stamp.equals(request.stamp);
    }
    private boolean isCurrentDiscovery(DiscoveryRequest request) {
        return !cleared && discoveryCurrent == request && !request.completed
                && discoveryGeneration == request.generation
                && Objects.equals(conversationId, request.conversationId)
                && stamp.equals(request.stamp)
                && Objects.equals(discoveryQuery, request.query)
                && (!request.append || Objects.equals(discoveryNextCursor, request.cursor));
    }
    private BotRepository.Cancellable detach() {
        BotRepository.Cancellable handle = current == null ? null : current.handle;
        current = null;
        return handle;
    }
    private BotRepository.Cancellable detachDiscovery() {
        BotRepository.Cancellable handle = discoveryCurrent == null ? null : discoveryCurrent.handle;
        discoveryCurrent = null;
        return handle;
    }
    private BotRepository.Cancellable detachScheduled() {
        BotRepository.Cancellable handle = scheduledDiscovery;
        scheduledDiscovery = null;
        scheduledDiscoveryToken++;
        return handle;
    }
    private static String fallbackNormalize(@Nullable String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.startsWith("@")) value = value.substring(1);
        return value.toLowerCase(Locale.ROOT);
    }
    private static void cancel(BotRepository.Cancellable handle) { if (handle != null) handle.cancel(); }
    private static boolean closesAvailability(BotRepository.Failure failure) {
        return failure == BotRepository.Failure.NOT_MEMBER || failure == BotRepository.Failure.UNAUTHORIZED
                || failure == BotRepository.Failure.BLOCKED || failure == BotRepository.Failure.E2EE
                || failure == BotRepository.Failure.NOT_FOUND;
    }

    @Override protected void onCleared() {
        BotRepository.Cancellable previous;
        BotRepository.Cancellable previousDiscovery;
        BotRepository.Cancellable scheduled;
        synchronized (lock) {
            cleared = true;
            generation++;
            discoveryGeneration++;
            version++;
            previous = detach();
            previousDiscovery = detachDiscovery();
            scheduled = detachScheduled();
        }
        cancel(previous);
        cancel(previousDiscovery);
        cancel(scheduled);
        cancel(sessionRegistration);
        super.onCleared();
    }

    private static final class Request {
        final long generation;
        final String conversationId;
        final SessionStamp stamp;
        final String username;
        final boolean installed;
        long metadataRevision;
        BotRepository.Cancellable handle;
        boolean completed;
        Request(long generation, String conversationId, SessionStamp stamp, String username, boolean installed) {
            this.generation = generation; this.conversationId = conversationId; this.stamp = stamp;
            this.username = username; this.installed = installed;
        }
    }

    private static final class DiscoveryRequest {
        final long generation;
        final String conversationId;
        final SessionStamp stamp;
        final String query;
        final String cursor;
        final boolean append;
        BotRepository.Cancellable handle;
        boolean completed;
        DiscoveryRequest(long generation, String conversationId, SessionStamp stamp,
                         String query, String cursor, boolean append) {
            this.generation = generation;
            this.conversationId = conversationId;
            this.stamp = stamp;
            this.query = query;
            this.cursor = cursor;
            this.append = append;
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
