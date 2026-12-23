package com.nexachat.feature.inbox;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.ComposerDraftRepository;
import com.nexachat.data.ConversationRepository;
import com.nexachat.data.ConversationSummary;
import com.nexachat.data.SettingsRepository;
import com.nexachat.data.TimeAndJwt;
import com.nexachat.feature.shortcut.ConversationShortcuts;
import com.squareup.moshi.Moshi;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import javax.inject.Inject;

/**
 * Backs InboxScreen. Room remains the render source; repository refreshes run
 * off the UI thread and update the inbox stream.
 */
@HiltViewModel
public final class InboxViewModel extends ViewModel {

    private static final String KEY_SELECTED_FILTER = "inbox_selected_filter";
    /** Minimum spacing for resume/foreground refreshes; rapid tab switches coalesce. */
    public static final long RESUME_REFRESH_MIN_INTERVAL_MS = 15_000L;
    /** Cadence of the lightweight periodic refresh while the inbox is resumed. */
    public static final long PERIODIC_REFRESH_INTERVAL_MS = 30_000L;

    private final SavedStateHandle savedStateHandle;
    private final ConversationRepository conversationRepository;
    @Nullable private final ComposerDraftRepository composerDraftRepository;
    /** Null under the package-private test constructors. */
    @Nullable private final ConversationShortcuts conversationShortcuts;
    /** Null under the package-private test constructors; hides local-inbox rows off render. */
    @Nullable private SettingsRepository settingsRepository;
    /** Unfiltered Room rows; local-inbox hiding is applied before they reach render(). */
    private List<ConversationSummary> rawConversations = List.of();
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<InboxUiState> mutableUiState =
            new MutableLiveData<>(new InboxUiState());
    private final MutableLiveData<Map<String, String>> composerDrafts =
            new MutableLiveData<>(Map.of());
    private final MutableLiveData<ApiError> pinError = new MutableLiveData<>(null);
    private final InboxSingleLiveEvent<InboxEvent> events = new InboxSingleLiveEvent<>();
    private final com.nexachat.core.common.RefreshThrottle refreshThrottle;
    private InboxUiState currentState = mutableUiState.getValue();
    private boolean refreshInFlight;
    @Nullable private Boolean pendingVariantRefresh;
    private boolean nextPageInFlight;
    private long pageOperationGeneration;
    private boolean hasAttachedView;

    @Inject
    public InboxViewModel(
            SavedStateHandle savedStateHandle,
            ConversationRepository conversationRepository,
            @Nullable TokenStore tokenStore,
            @Nullable Moshi moshi,
            ComposerDraftRepository composerDraftRepository,
            ConversationShortcuts conversationShortcuts,
            SettingsRepository settingsRepository) {
        this(savedStateHandle, conversationRepository, composerDraftRepository,
                conversationShortcuts);
        this.settingsRepository = settingsRepository;
        this.startTokenStore = tokenStore;
        this.startMoshi = moshi;
        start(tokenStore, moshi);
    }

    /** Test constructor without local-inbox preference filtering. */
    public InboxViewModel(
            SavedStateHandle savedStateHandle,
            ConversationRepository conversationRepository,
            @Nullable TokenStore tokenStore,
            @Nullable Moshi moshi,
            ComposerDraftRepository composerDraftRepository,
            ConversationShortcuts conversationShortcuts) {
        this(savedStateHandle, conversationRepository, tokenStore, moshi,
                composerDraftRepository, conversationShortcuts, null);
    }

    /** Test constructor — no token/JWT resolution. */
    public InboxViewModel(
            ConversationRepository conversationRepository,
            SavedStateHandle savedStateHandle) {
        this(savedStateHandle, conversationRepository);
        start(null, null);
    }

    /** Test constructor — no token/JWT resolution or saved filter state. */
    @androidx.annotation.VisibleForTesting
    public InboxViewModel(ConversationRepository conversationRepository) {
        this(conversationRepository, new SavedStateHandle());
    }

    /** Test constructor with an injectable clock for resume-refresh throttling. */
    @androidx.annotation.VisibleForTesting
    public InboxViewModel(
            ConversationRepository conversationRepository,
            SavedStateHandle savedStateHandle,
            java.util.function.LongSupplier clock) {
        this(savedStateHandle, conversationRepository, null, null, clock);
        start(null, null);
    }

    private InboxViewModel(
            SavedStateHandle savedStateHandle,
            ConversationRepository conversationRepository) {
        this(savedStateHandle, conversationRepository, null, null);
    }

    private InboxViewModel(
            SavedStateHandle savedStateHandle,
            ConversationRepository conversationRepository,
            @Nullable ComposerDraftRepository composerDraftRepository,
            @Nullable ConversationShortcuts conversationShortcuts) {
        this(savedStateHandle, conversationRepository, composerDraftRepository,
                conversationShortcuts, System::currentTimeMillis);
    }

    private InboxViewModel(
            SavedStateHandle savedStateHandle,
            ConversationRepository conversationRepository,
            @Nullable ComposerDraftRepository composerDraftRepository,
            @Nullable ConversationShortcuts conversationShortcuts,
            @NonNull java.util.function.LongSupplier clock) {
        this.savedStateHandle =
                Objects.requireNonNull(savedStateHandle, "savedStateHandle");
        this.conversationRepository =
                Objects.requireNonNull(conversationRepository, "conversationRepository");
        this.composerDraftRepository = composerDraftRepository;
        this.conversationShortcuts = conversationShortcuts;
        this.refreshThrottle = new com.nexachat.core.common.RefreshThrottle(clock);
        InboxFilter restoredFilter = InboxFilter.fromSavedValue(
                savedStateHandle.get(KEY_SELECTED_FILTER));
        currentState = new InboxUiState().withSelectedFilter(restoredFilter);
        mutableUiState.setValue(currentState);
    }

    public LiveData<InboxUiState> getUiState() {
        return mutableUiState;
    }

    /** Unsent composer bodies for inbox {@code Draft:} previews. */
    public LiveData<Map<String, String>> getComposerDrafts() {
        return composerDrafts;
    }

    /** One-shot preference failures for the inbox surface. */
    public LiveData<InboxSingleLiveEvent.Event<InboxEvent>> getEvents() {
        return events;
    }

    public void selectFilter(@NonNull InboxFilter filter) {
        Objects.requireNonNull(filter, "filter");
        InboxFilter previous = currentState.getSelectedFilter();
        savedStateHandle.set(KEY_SELECTED_FILTER, filter.name());
        updateState(state -> state.withSelectedFilter(filter));
        if (filter == previous) {
            return;
        }
        if (filter == InboxFilter.ARCHIVED) {
            refreshVariant(true);
        } else if (previous == InboxFilter.ARCHIVED) {
            refreshVariant(false);
        }
    }

    /** Pulls the authoritative inbox from REST (launch + user refresh). */
    public synchronized void refresh() {
        refreshVariant(currentState.getSelectedFilter() == InboxFilter.ARCHIVED);
    }

    /** The first view uses the startup refresh. A recreated view can refresh again. */
    public synchronized void refreshOnViewAttachment() {
        if (hasAttachedView) {
            refresh();
        }
        hasAttachedView = true;
    }

    /**
     * Resume/foreground entry point: refreshes the authoritative inbox only when
     * the throttle interval elapsed since the last refresh attempt, so returning
     * to the screen re-syncs peer avatars and previews without a request per tab
     * switch.
     */
    public synchronized void refreshIfStale(long minIntervalMs) {
        if (!refreshThrottle.shouldRefresh(minIntervalMs)) {
            return;
        }
        refresh();
    }

    private synchronized void refreshVariant(boolean archived) {
        refreshThrottle.markRefreshed();
        if (refreshInFlight) {
            pendingVariantRefresh = archived;
            return;
        }
        refreshInFlight = true;
        pendingVariantRefresh = null;
        long generation = ++pageOperationGeneration;
        updateState(InboxUiState::withRefreshStarted);
        disposables.add(conversationRepository.refreshInboxPage(archived)
                .subscribeOn(Schedulers.io())
                .doFinally(() -> {
                    Boolean pending;
                    synchronized (InboxViewModel.this) {
                        refreshInFlight = false;
                        pending = pendingVariantRefresh;
                        pendingVariantRefresh = null;
                    }
                    if (pending != null) {
                        refreshVariant(pending);
                    }
                })
                .subscribe(
                        result -> {
                            if (!isPageOperationCurrent(generation)) return;
                            if (result instanceof Result.Success<?> success) {
                                updateState(state -> state.withRefreshResult(
                                        Boolean.TRUE.equals(success.getValue())));
                            } else {
                                ApiError error = ((Result.Failure<?>) result).getError();
                                if (isStaleInboxPage(error)) {
                                    updateState(InboxUiState::withRefreshIdle);
                                } else {
                                    updateState(state -> state.withRefreshFailure(error));
                                }
                            }
                        },
                        error -> {
                            if (isPageOperationCurrent(generation)) {
                                updateState(state -> state.withRefreshFailure(
                                        new ApiError.Network(error.getMessage())));
                            }
                        }));
    }

    /** Loads the next inbox page once the visible list approaches its end. */
    public synchronized void loadNextPage() {
        if (refreshInFlight || nextPageInFlight || !currentState.hasMore()
                || currentState.isLoadingMore()) {
            return;
        }
        nextPageInFlight = true;
        long generation = pageOperationGeneration;
        updateState(InboxUiState::withNextPageStarted);
        disposables.add(conversationRepository.loadNextInboxPage()
                .subscribeOn(Schedulers.io())
                .doFinally(() -> {
                    boolean stale;
                    synchronized (InboxViewModel.this) {
                        nextPageInFlight = false;
                        stale = generation != pageOperationGeneration;
                    }
                    if (stale) {
                        updateState(InboxUiState::withNextPageIdle);
                    }
                })
                .subscribe(
                        result -> {
                            if (!isPageOperationCurrent(generation)) return;
                            if (result instanceof Result.Success<?> success) {
                                updateState(state -> state.withNextPageResult(
                                        Boolean.TRUE.equals(success.getValue())));
                            } else {
                                ApiError error = ((Result.Failure<?>) result).getError();
                                if (isStaleInboxPage(error)) {
                                    updateState(InboxUiState::withNextPageIdle);
                                } else {
                                    updateState(state -> state.withNextPageFailure(error));
                                }
                            }
                        },
                        error -> {
                            if (isPageOperationCurrent(generation)) {
                                updateState(state -> state.withNextPageFailure(
                                        new ApiError.Network(error.getMessage())));
                            }
                        }));
    }

    /** Mutes one conversation for the given preset instant. */
    public void muteConversation(@NonNull String conversationId, @NonNull java.time.Instant until) {
        runPreference(
                conversationRepository.muteConversation(conversationId, until),
                R.string.conversation_muted,
                () -> unmuteConversation(conversationId));
    }

    /** Mutes one conversation until the caller turns notifications back on. */
    public void muteConversationForever(@NonNull String conversationId) {
        runPreference(
                conversationRepository.muteConversationForever(conversationId),
                R.string.conversation_muted_forever,
                () -> unmuteConversation(conversationId));
    }

    /** Clears the mute in one tap. */
    public void unmuteConversation(@NonNull String conversationId) {
        runPreference(
                conversationRepository.unmuteConversation(conversationId),
                R.string.conversation_unmuted,
                null);
    }

    /** Marks a fully-read conversation unread for this caller. */
    public void markConversationUnread(@NonNull String conversationId) {
        runPreference(
                conversationRepository.markUnread(conversationId),
                R.string.conversation_marked_unread,
                () -> markConversationRead(conversationId));
    }

    /** Clears the unread badge without opening the chat. */
    public void markConversationRead(@NonNull String conversationId) {
        runPreference(
                conversationRepository.markReadUpToLatest(conversationId),
                R.string.conversation_marked_read,
                () -> markConversationUnread(conversationId));
    }

    /** Archives or restores one conversation for the caller. */
    public void setConversationArchived(@NonNull String conversationId, boolean archived) {
        runPreference(
                conversationRepository.setConversationArchived(conversationId, archived),
                archived
                        ? R.string.conversation_archived
                        : R.string.conversation_unarchived,
                () -> setConversationArchived(conversationId, !archived));
    }

    /** Sets the caller's AI opt-out for one conversation. */
    public void setConversationAiOptOut(@NonNull String conversationId, boolean optOut) {
        disposables.add(conversationRepository.setAiOptOut(conversationId, optOut)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?> failure) {
                                events.postEvent(new InboxErrorEvent(failure.getError()));
                            }
                        },
                        error -> events.postEvent(
                                new InboxErrorEvent(new ApiError.Network(error.getMessage())))));
    }

    private void runPreference(
            Single<Result<Void>> request,
            int successMessageId,
            @Nullable Runnable undo) {
        disposables.add(Objects.requireNonNull(request, "request")
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?> failure) {
                                events.postEvent(new InboxErrorEvent(failure.getError()));
                            } else if (undo != null) {
                                events.postEvent(new InboxPreferenceSuccess(successMessageId, undo));
                            } else {
                                events.postEvent(new InboxPreferenceSuccess(successMessageId, null));
                            }
                        },
                        error -> events.postEvent(
                                new InboxErrorEvent(new ApiError.Network(error.getMessage())))));
    }

    private synchronized boolean isPageOperationCurrent(long generation) {
        return generation == pageOperationGeneration;
    }

    /**
     * The repository reports {@link ConversationRepository#ERROR_INBOX_PAGE_STALE}
     * when a page's walk was superseded by a newer refresh or its cursor state
     * is still mid-reset. That is a busy signal, not exhaustion: the result is
     * dropped so a push-triggered refresh racing a ViewModel request cannot
     * latch {@code hasMore} off permanently.
     */
    private static boolean isStaleInboxPage(@Nullable ApiError error) {
        return error instanceof ApiError.Unknown unknown
                && ConversationRepository.ERROR_INBOX_PAGE_STALE.equals(unknown.getCode());
    }

    /**
     * Rows may only be dropped for a genuine account change with both ids
     * known, or - on a cold start where the previous id is unknown - when the
     * persisted inbox-owner claim says the on-disk rows belong to someone
     * else. A same-user cold restart must keep whatever the Room cache
     * already emitted (#337): the token read can resolve after that cached
     * emission, and wiping there erased the inbox until the next successful
     * REST refresh, which never comes while offline.
     */
    @VisibleForTesting
    static boolean mustDropRowsForIdentity(@Nullable String previousUserId,
                                            @Nullable String nextUserId,
                                            @Nullable String persistedInboxOwnerId) {
        if (nextUserId == null) {
            return false;
        }
        if (previousUserId != null) {
            return !previousUserId.equals(nextUserId);
        }
        // Cold start (previous id unknown): only a persisted claim for a
        // different user proves the cached rows are stale; a matching claim
        // (or a never-claimed empty cache) keeps them.
        return persistedInboxOwnerId != null
                && !persistedInboxOwnerId.equals(nextUserId);
    }

    /** Session sources from the last start(); kept only for the test seam. */
    @Nullable private TokenStore startTokenStore;
    @Nullable private Moshi startMoshi;

    /**
     * Re-runs the session-resolution subscription for the account-switch test
     * path: disposables are cleared first so no previous subscription leaks,
     * and the same token-store/moshi pair the constructor seeded is reused -
     * the test retargets the mocked readTokens() before calling this.
     */
    @VisibleForTesting
    void startUnderTest() {
        disposables.clear();
        start(startTokenStore, startMoshi);
    }

    private void start(@Nullable TokenStore tokenStore, @Nullable Moshi moshi) {
        if (tokenStore != null && moshi != null) {
            disposables.add(tokenStore.readTokens()
                    .map(tokens -> Optional.ofNullable(
                            TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi)))
                    .defaultIfEmpty(Optional.empty())
                    .flatMap(userId -> {
                        if (userId.isEmpty()) {
                            return Single.just(
                                    new IdentityResolution(null, null));
                        }
                        String next = userId.get();
                        return tokenStore.readInboxOwnerUserId()
                                .map(owner -> new IdentityResolution(next, owner))
                                .onErrorComplete()
                                .switchIfEmpty(Single.just(
                                        new IdentityResolution(next, null)));
                    })
                    .subscribeOn(Schedulers.io())
                    .subscribe(
                            identity -> {
                                updateState(state -> {
                                    String next = identity.resolvedUserId;
                                    // Account switch: drop the previous user's rows in
                                    // the same update, so publishShortcuts can never
                                    // pair them with the new id (#337 keeps the cached
                                    // rows when the persisted owner claim matches).
                                    if (mustDropRowsForIdentity(state.getCurrentUserId(),
                                            next, identity.persistedInboxOwnerId)) {
                                        rawConversations = List.of();
                                        state = state.withConversations(
                                                List.of(), true);
                                    }
                                    state = state.withCurrentUserId(next);
                                    return state.withConversations(
                                            filterHiddenForAccount(rawConversations, next),
                                            state.isLoading());
                                });
                                if (identity.resolvedUserId != null) {
                                    disposables.add(tokenStore
                                            .writeInboxOwnerUserId(identity.resolvedUserId)
                                            .subscribeOn(Schedulers.io())
                                            .onErrorComplete()
                                            .subscribe());
                                }
                                publishShortcuts();
                            },
                            error -> updateState(state -> state.withCurrentUserId(null))));
        }

        disposables.add(conversationRepository.inboxFlow()
                .subscribeOn(Schedulers.io())
                .subscribe(
                        conversations -> {
                            updateState(state -> {
                                rawConversations = List.copyOf(conversations);
                                return state.withConversations(
                                        filterHiddenForAccount(rawConversations,
                                                state.getCurrentUserId()),
                                        state.isLoading() && refreshInFlight);
                            });
                            publishShortcuts();
                        },
                        error -> updateState(state -> state.withError(
                                new ApiError.Network(error.getMessage())))));
        disposables.add(conversationRepository.selfRemovals()
                .subscribe(
                        notice -> events.postEvent(new InboxGroupRemovalEvent(notice.title())),
                        RxJavaPlugins::onError));
        if (composerDraftRepository != null) {
            disposables.add(composerDraftRepository.observePreviewBodies()
                    .subscribeOn(Schedulers.io())
                    .subscribe(
                            composerDrafts::postValue,
                            ignored -> composerDrafts.postValue(Map.of())));
        }
        refresh();
    }

    private synchronized void updateState(UnaryOperator<InboxUiState> reducer) {
        currentState = Objects.requireNonNull(reducer.apply(currentState), "state");
        mutableUiState.postValue(currentState);
    }

    /**
     * Applies local-inbox hiding once per inbox snapshot (and identity change)
     * so render() never reads SharedPreferences per row. Keeps the unfiltered
     * rows so a chat restored by newer activity can reappear on the next emit.
     */
    private List<ConversationSummary> filterHiddenForAccount(
            @NonNull List<ConversationSummary> conversations, @Nullable String accountId) {
        SettingsRepository settings = settingsRepository;
        if (settings == null || accountId == null || accountId.isBlank()
                || conversations.isEmpty()) {
            return conversations;
        }
        List<ConversationSummary> visible = new ArrayList<>(conversations.size());
        for (ConversationSummary row : conversations) {
            if (!settings.hiddenFromLocalInbox(accountId, row.getId(), row.getLastMessageSeq())) {
                visible.add(row);
            }
        }
        return visible;
    }

    /** Hides the conversation's observed history from the local inbox in rendered state. */
    public void hideConversationFromLocalInbox(
            @NonNull String conversationId, long lastMessageSeq) {
        synchronized (this) {
            SettingsRepository settings = settingsRepository;
            String accountId = currentState.getCurrentUserId();
            if (settings == null || accountId == null || accountId.isBlank()) {
                return;
            }
            settings.removeFromLocalInbox(accountId, conversationId, lastMessageSeq);
            updateState(state -> state.withConversations(
                    filterHiddenForAccount(rawConversations, state.getCurrentUserId()),
                    state.isLoading()));
        }
    }

    /**
     * inboxFlow() emits every conversation regardless of the selected filter
     * (Archived is applied client-side), so publishing here cannot wipe the
     * shortcuts when the user opens the Archived filter.
     */
    private void publishShortcuts() {
        ConversationShortcuts shortcuts = conversationShortcuts;
        String userId = currentState.getCurrentUserId();
        // Session-end clearing belongs to AuthRepository; an unresolved user id
        // at cold start must not wipe and republish the launcher set.
        if (shortcuts == null || userId == null) {
            return;
        }
        shortcuts.publish(userId, currentState.getConversations());
    }

    public LiveData<ApiError> getPinError() {
        return pinError;
    }

    public void clearPinError() {
        pinError.postValue(null);
    }

    public void togglePin(@NonNull ConversationSummary conversation) {
        setConversationPinned(conversation.getId(), !conversation.isPinned());
    }

    public void pinConversation(@NonNull String conversationId) {
        setConversationPinned(conversationId, true);
    }

    public void unpinConversation(@NonNull String conversationId) {
        setConversationPinned(conversationId, false);
    }

    private void setConversationPinned(@NonNull String conversationId, boolean pin) {
        disposables.add(conversationRepository.setConversationPinned(conversationId, pin)
                .subscribeOn(Schedulers.io())
                .subscribe(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        pinError.postValue(failure.getError());
                        events.postEvent(new InboxErrorEvent(failure.getError()));
                    } else {
                        int messageId = pin
                                ? R.string.conversation_pinned
                                : R.string.conversation_unpinned;
                        events.postEvent(new InboxPreferenceSuccess(
                                messageId, () -> setConversationPinned(conversationId, !pin)));
                    }
                }, error -> {
                    ApiError net = new ApiError.Network(error.getMessage());
                    pinError.postValue(net);
                    events.postEvent(new InboxErrorEvent(net));
                }));
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }
}

/** One-shot inbox surface events; consumed once so rotation does not replay them. */
sealed interface InboxEvent permits InboxErrorEvent, InboxPreferenceSuccess, InboxGroupRemovalEvent {
}

/** Preference failure surfaced as a snackbar. */
final class InboxErrorEvent implements InboxEvent {
    private final ApiError error;

    InboxErrorEvent(ApiError error) {
        this.error = Objects.requireNonNull(error, "error");
    }

    ApiError getError() {
        return error;
    }
}

/** Successful preference write with an optional Undo action. */
final class InboxPreferenceSuccess implements InboxEvent {
    private final int messageId;
    @Nullable private final Runnable undo;

    InboxPreferenceSuccess(int messageId, @Nullable Runnable undo) {
        this.messageId = messageId;
        this.undo = undo;
    }

    int getMessageId() {
        return messageId;
    }

    @Nullable Runnable getUndo() {
        return undo;
    }
}

/** The server evicted this user from a group; rendered as a named snackbar. */
final class InboxGroupRemovalEvent implements InboxEvent {
    @Nullable private final String groupTitle;

    InboxGroupRemovalEvent(@Nullable String groupTitle) {
        this.groupTitle = groupTitle;
    }

    @Nullable String getGroupTitle() {
        return groupTitle;
    }
}

/**
 * Read-side identity data for one token-resolution pass: the id decoded from
 * the access token plus the persisted inbox-owner claim it must be compared
 * against when the previous in-process id is unknown (cold start).
 */
final class IdentityResolution {
    @Nullable final String resolvedUserId;
    @Nullable final String persistedInboxOwnerId;

    IdentityResolution(@Nullable String resolvedUserId,
                       @Nullable String persistedInboxOwnerId) {
        this.resolvedUserId = resolvedUserId;
        this.persistedInboxOwnerId = persistedInboxOwnerId;
    }
}

/** LiveData event wrapper: an event is consumed once. */
final class InboxSingleLiveEvent<T> extends MutableLiveData<InboxSingleLiveEvent.Event<T>> {
    private long sequence;

    void postEvent(T value) {
        postValue(new Event<>(++sequence, value));
    }

    static final class Event<T> {
        private final long sequence;
        private final T value;
        private boolean consumed;

        Event(long sequence, T value) {
            this.sequence = sequence;
            this.value = value;
        }

        long getSequence() {
            return sequence;
        }

        @Nullable
        synchronized T consume() {
            if (consumed) {
                return null;
            }
            consumed = true;
            return value;
        }
    }
}
