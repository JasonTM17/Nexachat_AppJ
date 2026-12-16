package com.nexachat.data;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.ConversationDao;
import com.nexachat.core.database.ConversationEntity;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.ConversationSettingsApi;
import com.nexachat.core.network.GroupApi;
import com.nexachat.core.network.MessageApi;
import com.nexachat.core.network.dto.AddGroupMembersRequest;
import com.nexachat.core.network.dto.AvatarResponse;
import com.nexachat.core.network.dto.ConversationAiOptOutDto;
import com.nexachat.core.network.dto.ConversationDto;
import com.nexachat.core.network.dto.ConversationInboxDto;
import com.nexachat.core.network.dto.ConversationMemberDto;
import com.nexachat.core.network.dto.ConversationUpdateDto;
import com.nexachat.core.network.dto.ConversationsPageDto;
import com.nexachat.core.network.dto.CreateGroupRequest;
import com.nexachat.core.network.dto.DisappearingRequest;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MuteRequest;
import com.nexachat.core.network.dto.PeerPresenceDto;
import com.nexachat.core.network.dto.ReadRequest;
import com.nexachat.core.network.dto.SyncRequest;
import com.nexachat.core.network.dto.SyncResponse;
import com.nexachat.core.network.dto.UpdateConversationRequest;
import com.nexachat.core.network.dto.WallpaperRequest;
import com.nexachat.core.network.dto.WallpaperResponse;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.BackpressureOverflowStrategy;
import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import okio.Timeout;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Conversation/inbox boundary for {@code GET /conversations} and group
 * management (plan §10.2 and §12.2). Room is the render source; inbox reads
 * remain local, while REST refreshes write through. Realtime pushes only
 * trigger refreshes: a debounce folds {@code CONVERSATION_UPDATED} and
 * {@code MESSAGE_CREATED} bursts into one page-one REST request. Inbox pages
 * contain 30 rows and merge by conversation id. Pruning is allowed only after
 * a walk started at page one reaches a response without a next cursor; a
 * single-page response is authoritative, while a paged walk only deletes rows
 * that are provably older than the walk or that the delta endpoint confirms
 * are no longer accessible. Equal/newer activity, rows without a sequence, and
 * locally-created conversations are retained because Room does not store the
 * server cursor's creation-time tie-breaker. Reconnect resync requests fan
 * into the same debounced trigger, and a trigger that lands while a pull is
 * running supersedes it: the superseded pull is disposed rather than queued,
 * so a burst never leaves a backlog of serialized redundant pulls.
 *
 * <p>While a v2 sync drain is committing pages, the reconcile defers its
 * prune work (issue #266): a prune deletes {@code conversations} rows
 * mid-drain and the database triggers wipe that conversation's
 * {@code sync_cursors} row, so the next page's pre-commit guard mismatches
 * and the whole walk restarts from cursor zero. The deferral is recorded on
 * the drain probe and re-run by one debounced refresh at drain end, so no
 * convergence work is lost. Live STOMP writes, user-initiated leaves, and
 * the drain's own sweep are never deferred.
 *
 * <p>Mute, archive and AI opt-out are caller-scoped server preferences. Writes
 * go through the REST endpoints first and are written through to Room only on
 * success; inbox payloads and delta bundles carry the authoritative mute,
 * archive and AI opt-out flags. The archived inbox is a separate keyset walk
 * ({@code archived=true}); pruning is scoped to the walk's variant so one
 * filter can never delete the other variant's rows.
 *
 * <p>Retrofit calls and avatar reads run on {@link Schedulers#io()}. Room
 * operations use Room's RxJava executor and are chained without blocking.
 */
@Singleton
public final class ConversationRepository implements AutoCloseable {

    private static final String TYPE_DIRECT = "DIRECT";
    private static final String TYPE_GROUP = "GROUP";
    private static final long PUSH_REFRESH_DEBOUNCE_MS = 400L;
    private static final String NEXT_CURSOR_HEADER = "X-Next-Cursor";
    private static final int INBOX_PAGE_SIZE = 30;
    private static final int MEMBERS_PAGE_LIMIT = 100;
    private static final int MAX_AVATAR_BYTES = 25 * 1024 * 1024;
    private static final String ERROR_UNEXPECTED_EMPTY_BODY = "UNEXPECTED_EMPTY_BODY";
    /**
     * Local paging signal: the page's walk was superseded by a newer refresh,
     * or a next page was requested while the fresh walk's first page is still
     * in flight. Callers must treat it as "not decided yet" — never as inbox
     * exhaustion — so a racing refresh cannot latch {@code hasMore} off.
     */
    public static final String ERROR_INBOX_PAGE_STALE = "INBOX_PAGE_STALE";
    private static final Logger LOGGER = Logger.getLogger("ConversationRepository");

    private final MessageApi messageApi;
    private final GroupApi groupApi;
    private final ConversationSettingsApi settingsApi;
    private final ConversationDao conversationDao;
    private final AppDatabase appDatabase;
    private final SessionOperationTracker operationTracker;
    private final InboxReadWatermarkCache inboxReadWatermarkCache;
    /** Sender identity of each row's newest message, outside Room's frozen schema. */
    private final InboxLastSenderStore lastSenderStore;
    @Nullable private final MessageRepository messageRepository;
    @Nullable private final E2eeSession e2eeSession;
    private final PresenceRepository presenceRepository;
    private final RealtimeSession session;
    private final TokenStore tokenStore;
    private final Moshi moshi;
    private final Context context;
    @Nullable private final com.nexachat.core.media.ImageCompressor imageCompressor;
    private final JsonAdapter<ConversationsPageDto> pageAdapter;
    private final JsonAdapter<List<ConversationInboxDto>> listAdapter;
    /** Small fan-in that coalesces push events and resync requests into one inbox pull. */
    private final FlowableProcessor<Boolean> refreshRequests = PublishProcessor.<Boolean>create().toSerialized();
    /** Group ids updated by the server, consumed only by currently-open detail screens. */
    private final FlowableProcessor<String> groupUpdateIds = PublishProcessor.<String>create().toSerialized();
    /** Announces that the server removed this user from a group; carries the group title for the notice. */
    private final FlowableProcessor<SelfRemovalNotice> selfRemovals =
            PublishProcessor.<SelfRemovalNotice>create().toSerialized();
    /**
     * Guards {@link #pendingSelfRemoval} against the emit path so a notice
     * never lands between a subscriber attaching and the pending slot being
     * drained.
     */
    private final Object selfRemovalNoticeLock = new Object();
    /** Latest removal notice no subscriber was attached for; cleared on drain. */
    @Nullable private SelfRemovalNotice pendingSelfRemoval;
    /** Conversations already announced once, so a late push cannot repeat a REST-confirmed notice. */
    private final Set<String> announcedRemovalIds = ConcurrentHashMap.newKeySet();
    /**
     * Conversations this device deliberately left. A reconcile that later
     * prunes one must not read the accepted leave back as a removal.
     */
    private final Set<String> voluntaryExitIds = ConcurrentHashMap.newKeySet();
    /**
     * Groups just created by this device whose row may not yet be present in
     * a GET response already in flight. Entries are removed once a fetch lists
     * them, preventing refresh pruning from deleting a freshly-created row.
     */
    private final Set<String> locallyCreatedIds = ConcurrentHashMap.newKeySet();
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final Object inboxPagingLock = new Object();
    /** Current walk's visible, privacy-authorized direct peers for Firebase presence. */
    private final Map<String, String> inboxPresenceObservers = new LinkedHashMap<>();
    private long inboxPageGeneration;
    @Nullable private String nextInboxCursor;
    private boolean hasMoreInboxPages;
    private boolean inboxWalkStartedAtFirstPage;
    /** Which inbox variant the current cursor walk belongs to. */
    private boolean inboxArchivedMode;
    private long oldestInboxSequence = Long.MAX_VALUE;
    private final Set<String> seenInboxCursors = new HashSet<>();
    private final Set<String> inboxWalkIds = new LinkedHashSet<>();
    @Nullable private Single<Result<Boolean>> inFlightNextInboxPage;
    private final ConversationPreferenceLanes preferenceLanes = new ConversationPreferenceLanes();
    private final ConversationPreferenceNetworkQueue preferenceNetwork;

    /** Test seam without E2EE; production wiring uses the injected constructor. */
    public ConversationRepository(
            @NonNull MessageApi messageApi,
            @NonNull GroupApi groupApi,
            @NonNull ConversationSettingsApi settingsApi,
            @NonNull ConversationDao conversationDao,
            @NonNull PresenceRepository presenceRepository,
            @NonNull RealtimeSession session,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @ApplicationContext @NonNull Context context,
            @NonNull AppDatabase appDatabase,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull InboxReadWatermarkCache inboxReadWatermarkCache,
            @NonNull MessageRepository messageRepository) {
        this(messageApi, groupApi, settingsApi, conversationDao, presenceRepository, session,
                tokenStore, moshi, context, appDatabase, operationTracker,
                inboxReadWatermarkCache, messageRepository, null);
    }

    public ConversationRepository(
            @NonNull MessageApi messageApi,
            @NonNull GroupApi groupApi,
            @NonNull ConversationSettingsApi settingsApi,
            @NonNull ConversationDao conversationDao,
            @NonNull PresenceRepository presenceRepository,
            @NonNull RealtimeSession session,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @ApplicationContext @NonNull Context context,
            @NonNull AppDatabase appDatabase,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull InboxReadWatermarkCache inboxReadWatermarkCache,
            @NonNull MessageRepository messageRepository,
            @Nullable E2eeSession e2eeSession) {
        this(messageApi, groupApi, settingsApi, conversationDao, presenceRepository, session,
                tokenStore, moshi, context, appDatabase, operationTracker,
                inboxReadWatermarkCache, messageRepository, e2eeSession, null);
    }

    @Inject
    public ConversationRepository(
            @NonNull MessageApi messageApi,
            @NonNull GroupApi groupApi,
            @NonNull ConversationSettingsApi settingsApi,
            @NonNull ConversationDao conversationDao,
            @NonNull PresenceRepository presenceRepository,
            @NonNull RealtimeSession session,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @ApplicationContext @NonNull Context context,
            @NonNull AppDatabase appDatabase,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull InboxReadWatermarkCache inboxReadWatermarkCache,
            @NonNull MessageRepository messageRepository,
            @Nullable E2eeSession e2eeSession,
            @Nullable com.nexachat.core.media.ImageCompressor imageCompressor) {
        this.e2eeSession = e2eeSession;
        this.imageCompressor = imageCompressor;
        this.messageApi = messageApi;
        this.groupApi = groupApi;
        this.settingsApi = settingsApi;
        this.conversationDao = conversationDao;
        this.appDatabase = appDatabase;
        this.operationTracker = operationTracker;
        this.inboxReadWatermarkCache = inboxReadWatermarkCache;
        this.lastSenderStore = new InboxLastSenderStore(context);
        this.messageRepository = messageRepository;
        this.presenceRepository = presenceRepository;
        this.session = session;
        this.tokenStore = tokenStore;
        this.moshi = moshi;
        this.context = context;
        this.pageAdapter = moshi.adapter(ConversationsPageDto.class);
        this.listAdapter = moshi.adapter(Types.newParameterizedType(
                List.class, ConversationInboxDto.class));
        this.preferenceNetwork = new ConversationPreferenceNetworkQueue(
                this::callVoid,
                new ConversationPreferenceNetworkQueue.OutcomeHandler() {
                    // The queue drains caller intents; this handler resolves
                    // each completed flight against lane ordering and Room.
                    @Override
                    @NonNull
                    public Single<Result<Void>> onArchiveNetworkComplete(
                            @NonNull String conversationId,
                            long version,
                            boolean attemptedArchived,
                            @NonNull Result<Void> result) {
                        return resolveArchiveNetwork(conversationId, version, result);
                    }

                    @Override
                    @NonNull
                    public Single<Result<Void>> onMuteNetworkComplete(
                            @NonNull String conversationId,
                            long version,
                            @NonNull ConversationPreferenceNetworkQueue.MuteState attempted,
                            @NonNull Result<Void> result) {
                        return resolveMuteNetwork(conversationId, version, result);
                    }

                    @Override
                    @NonNull
                    public Single<Result<Void>> onPinNetworkComplete(
                            @NonNull String conversationId,
                            long version,
                            @NonNull ConversationPreferenceNetworkQueue.PinState attempted,
                            @NonNull Result<Void> result) {
                        return resolvePinNetwork(conversationId, version, result);
                    }
                },
                preferenceLanes);
        wireDrainEndRetrigger();
        watchPushTriggers();
    }

    /** Retained for local repository tests without a shared account operation tracker. */
    public ConversationRepository(
            @NonNull MessageApi messageApi,
            @NonNull GroupApi groupApi,
            @NonNull ConversationSettingsApi settingsApi,
            @NonNull ConversationDao conversationDao,
            @NonNull PresenceRepository presenceRepository,
            @NonNull RealtimeSession session,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @ApplicationContext @NonNull Context context,
            @NonNull AppDatabase appDatabase) {
        this(messageApi, groupApi, settingsApi, conversationDao, presenceRepository,
                session, tokenStore, moshi, context, appDatabase, new SessionOperationTracker(),
                new InboxReadWatermarkCache(), null, null);
    }

    /**
     * Room inbox rows joined with the latest peer presence snapshot. This is
     * a pure local stream; REST only writes new snapshots into Room.
     */
    @NonNull
    public Flowable<List<ConversationSummary>> inboxFlow() {
        return Flowable.combineLatest(
                        conversationDao.inboxFlow(),
                        presenceRepository.getPresences(),
                        (rows, presence) -> {
                            List<ConversationSummary> summaries = new ArrayList<>(rows.size());
                            for (ConversationEntity row : rows) summaries.add(toSummary(row, presence));
                            return Collections.unmodifiableList(summaries);
                        })
                // Drain observer counter (issue #266 phase 0): counting only,
                // emission semantics untouched; no-op unless the SyncDrain
                // logcat gate is enabled.
                .doOnNext(summaries -> {
                    SyncDrainProbe probe = drainProbe();
                    if (probe != null) probe.onInboxEmission();
                })
                .subscribeOn(Schedulers.io());
    }

    /**
     * Single conversation for the chat title bar. An empty {@link Optional}
     * means the row is absent; RxJava streams cannot emit {@code null} values.
     */
    @NonNull
    public Flowable<Optional<ConversationSummary>> conversationFlow(@NonNull String conversationId) {
        return Flowable.combineLatest(
                        conversationDao.observeById(conversationId),
                        presenceRepository.getPresences(),
                        (rows, presence) -> rows.isEmpty()
                                ? Optional.<ConversationSummary>empty()
                                : Optional.of(toSummary(rows.get(0), presence)))
                .distinctUntilChanged()
                .subscribeOn(Schedulers.io());
    }

    /** Emits {@code true} for each update to the requested group. */
    @NonNull
    public Flowable<Boolean> groupUpdates(@NonNull String conversationId) {
        return groupUpdateIds
                .onBackpressureBuffer(8, () -> { }, BackpressureOverflowStrategy.DROP_OLDEST)
                .filter(conversationId::equals)
                .map(ignored -> Boolean.TRUE);
    }

    /**
     * Emits once per group the server removes this user from, after the local
     * row and its cache were deleted. UI surfaces it as a "removed" notice.
     * A notice that arrives while nobody is subscribed is held in a single
     * pending slot — the latest one wins — and is delivered when a subscriber
     * next attaches, so a removal that lands while the inbox view model is
     * cleared is not dropped.
     */
    @NonNull
    public Flowable<SelfRemovalNotice> selfRemovals() {
        return Flowable.create(emitter -> {
            Disposable live;
            SelfRemovalNotice pending;
            synchronized (selfRemovalNoticeLock) {
                live = selfRemovals.subscribe(
                        emitter::onNext, emitter::onError, emitter::onComplete);
                pending = pendingSelfRemoval;
                pendingSelfRemoval = null;
                if (pending != null) {
                    emitter.onNext(pending);
                }
            }
            emitter.setDisposable(live);
        }, BackpressureStrategy.BUFFER);
    }

    /**
     * Delivers a removal notice live or parks it in the pending slot when no
     * subscriber is attached. Each conversation is announced at most once —
     * a REST reconcile and a late {@code MEMBER_REMOVED} push cannot repeat
     * the same eviction.
     */
    private void announceSelfRemoval(@NonNull String conversationId, @Nullable String title) {
        synchronized (selfRemovalNoticeLock) {
            SelfRemovalNotice held = pendingSelfRemoval;
            if (held != null && held.conversationId().equals(conversationId)) {
                if (held.title() == null && title != null) {
                    pendingSelfRemoval = new SelfRemovalNotice(conversationId, title);
                }
                return;
            }
            if (!announcedRemovalIds.add(conversationId)) {
                return;
            }
            SelfRemovalNotice notice = new SelfRemovalNotice(conversationId, title);
            if (selfRemovals.hasSubscribers()) {
                selfRemovals.onNext(notice);
            } else {
                pendingSelfRemoval = notice;
            }
        }
    }

    /**
     * Pulls the first inbox page of the current filter mode, merges it into
     * Room, and resets the paging cursor. Realtime and reconnect refreshes use
     * the same bounded request.
     */
    @NonNull
    public Single<Result<Void>> refreshInbox() {
        final boolean archived;
        synchronized (inboxPagingLock) {
            archived = inboxArchivedMode;
        }
        return refreshInboxPage(archived).map(result -> result instanceof Result.Failure<?>
                ? Result.<Void>cast(result)
                : successVoid());
    }

    /** Refreshes the default (non-archived) inbox page one. */
    @NonNull
    public Single<Result<Boolean>> refreshInboxPage() {
        return refreshInboxPage(false);
    }

    /**
     * Refreshes page one of one inbox variant and returns whether more rows can
     * be loaded. The server hides archived conversations unless asked.
     */
    @NonNull
    public Single<Result<Boolean>> refreshInboxPage(boolean archived) {
        final long generation;
        synchronized (inboxPagingLock) {
            generation = ++inboxPageGeneration;
            inboxArchivedMode = archived;
            nextInboxCursor = null;
            hasMoreInboxPages = false;
            inboxWalkStartedAtFirstPage = true;
            oldestInboxSequence = Long.MAX_VALUE;
            seenInboxCursors.clear();
            inboxWalkIds.clear();
            inFlightNextInboxPage = null;
        }
        return operationTracker.track(currentUserIdOptional()
                .flatMap(myId -> fetchAndPersistInboxPage(
                        generation, INBOX_PAGE_SIZE, null, myId.orElse(null), true, archived))
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Fetches the server-filtered label set without pruning unrelated cached
     * conversations, then writes the returned rows through to Room.
     */
    @NonNull
    public Single<Result<Set<String>>> refreshInboxByLabel(@NonNull String labelId) {
        return operationTracker.track(currentUserIdOptional()
                .flatMap(myId -> fetchInboxItems(null, null, false, labelId).flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Set<String>>>just(Result.cast(result));
                    }
                    InboxFetch fetch = successValue(result);
                    List<ConversationEntity> rows = mapInboxRows(fetch.items, myId.orElse(null));
                    Set<String> ids = new LinkedHashSet<>();
                    for (ConversationEntity row : rows) ids.add(row.getId());
                    return upsertPreservingClientColumns(rows)
                            .andThen(Single.fromCallable(() ->
                                    new Result.Success<Set<String>>(Set.copyOf(ids))));
                }))
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Loads the next keyset page of the current filter mode. Concurrent callers
     * share one network request; a failed page leaves its cursor intact so a
     * later call retries it.
     */
    @NonNull
    public Single<Result<Boolean>> loadNextInboxPage() {
        synchronized (inboxPagingLock) {
            if (inFlightNextInboxPage != null) return inFlightNextInboxPage;
            if (!hasMoreInboxPages || nextInboxCursor == null) {
                // A cleared cursor is ambiguous: it marks true exhaustion only
                // after a complete page persisted and cleared the walk flag.
                // During a refresh's reset window (or after a failed first
                // page) the flag is still set, so report busy — not exhausted —
                // and let the caller retry once page one lands.
                if (inboxWalkStartedAtFirstPage) {
                    return Single.just(staleInboxPageResult());
                }
                return Single.just(new Result.Success<>(Boolean.FALSE));
            }
            final long generation = inboxPageGeneration;
            final String cursor = nextInboxCursor;
            final boolean archived = inboxArchivedMode;
            AtomicReference<Single<Result<Boolean>>> sharedRef = new AtomicReference<>();
            Single<Result<Boolean>> shared = operationTracker.track(currentUserIdOptional()
                    .flatMap(myId -> fetchAndPersistInboxPage(
                            generation, INBOX_PAGE_SIZE, cursor, myId.orElse(null), false, archived))
                    // Clear before the terminal event reaches waiters so a failed page can retry
                    // without receiving the cached in-flight Single.
                    .doOnSuccess(ignored -> clearInFlightNextInboxPageIfCurrent(sharedRef.get()))
                    .doOnError(ignored -> clearInFlightNextInboxPageIfCurrent(sharedRef.get()))
                    .doFinally(() -> clearInFlightNextInboxPageIfCurrent(sharedRef.get()))
                    .cache());
            sharedRef.set(shared);
            inFlightNextInboxPage = shared;
            return shared;
        }
    }

    private void clearInFlightNextInboxPageIfCurrent(@Nullable Single<Result<Boolean>> shared) {
        synchronized (inboxPagingLock) {
            if (inFlightNextInboxPage == shared) inFlightNextInboxPage = null;
        }
    }

    /** Our own JWT subject, used to resolve the caller's member row. */
    @NonNull
    public Maybe<String> myUserId() {
        return currentUserId();
    }

    /**
     * Mutes the conversation for the caller until {@code until}. Only the
     * caller's member row changes; the other members are never notified.
     */
    @NonNull
    public Single<Result<Void>> muteConversation(
            @NonNull String conversationId, @NonNull java.time.Instant until) {
        return operationTracker.track(orderedMute(
                conversationId,
                true,
                until.toEpochMilli(),
                state -> muteCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    /** Mutes the conversation until the caller turns notifications back on. */
    @NonNull
    public Single<Result<Void>> muteConversationForever(@NonNull String conversationId) {
        return operationTracker.track(orderedMute(
                conversationId,
                true,
                null,
                state -> muteCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    /** Clears the caller's mute; idempotent when already unmuted. */
    @NonNull
    public Single<Result<Void>> unmuteConversation(@NonNull String conversationId) {
        return operationTracker.track(orderedMute(
                conversationId,
                false,
                null,
                state -> muteCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Marks a fully-read conversation unread for this caller. The local badge
     * bumps immediately; a failed PUT rolls the bump back. Peers are not
     * notified — the server rewinds only this member's {@code lastReadSeq}.
     */
    @NonNull
    public Single<Result<Void>> markUnread(@NonNull String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId");
        return operationTracker.track(conversationDao.byId(conversationId)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(optional -> {
                    ConversationEntity row = optional.orElse(null);
                    boolean bump = row != null && row.getUnreadCount() == 0
                            && row.getLastMessageSeq() > 0L;
                    Completable local = bump
                            ? conversationDao.incrementUnread(conversationId, 1)
                            : Completable.complete();
                    return local.andThen(callVoid(settingsApi.markUnread(conversationId)))
                            .flatMap(result -> {
                                if (result instanceof Result.Failure<?> && bump) {
                                    return conversationDao.decrementUnread(conversationId)
                                            .andThen(Single.just(result));
                                }
                                if (result instanceof Result.Success<?> && bump) {
                                    inboxReadWatermarkCache.rewind(
                                            conversationId,
                                            Math.max(0L, row.getLastMessageSeq() - 1L));
                                }
                                return Single.just(result);
                            });
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Clears the inbox badge without opening the chat, using
     * {@code POST /conversations/{id}/read} up to the latest cached seq.
     */
    @NonNull
    public Single<Result<Void>> markReadUpToLatest(@NonNull String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId");
        return operationTracker.track(conversationDao.byId(conversationId)
                .flatMap(row -> {
                    long seq = row.getLastMessageSeq();
                    int previousUnread = row.getUnreadCount();
                    if (seq <= 0L) {
                        return Single.just(successVoid()).toMaybe();
                    }
                    return conversationDao.clearUnread(conversationId)
                            .andThen(callVoid(messageApi.markRead(
                                    conversationId, new ReadRequest(seq))))
                            .flatMap(result -> {
                                if (result instanceof Result.Failure<?> && previousUnread > 0) {
                                    return conversationDao.restoreUnreadAtLeast(
                                                    conversationId, previousUnread)
                                            .andThen(Single.just(result));
                                }
                                if (result instanceof Result.Success<?>) {
                                    inboxReadWatermarkCache.adopt(conversationId, seq);
                                }
                                return Single.just(result);
                            })
                            .toMaybe();
                })
                .switchIfEmpty(Single.just(successVoid()))
                .subscribeOn(Schedulers.io()));
    }

    /** Hides or restores the conversation in the caller's default inbox. */
    @NonNull
    public Single<Result<Void>> setConversationArchived(
            @NonNull String conversationId, boolean archived) {
        return operationTracker.track(orderedArchive(
                conversationId,
                archived,
                isArchived -> isArchived
                        ? settingsApi.archive(conversationId)
                        : settingsApi.unarchive(conversationId))
                .subscribeOn(Schedulers.io()));
    }

    /** Reads the caller's own AI opt-out state for one conversation. */
    @NonNull
    public Single<Result<Boolean>> getAiOptOut(@NonNull String conversationId) {
        return operationTracker.track(call(settingsApi.getAiOptOut(conversationId))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Boolean>>just(Result.cast(result));
                    }
                    Boolean optOut = successValue(result).getAiOptOut();
                    boolean value = Boolean.TRUE.equals(optOut);
                    return conversationDao.updateAiOptOut(conversationId, value)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(value)));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Sets the caller's own AI opt-out. The server is the source of truth; the
     * returned state is written through to Room on success.
     */
    @NonNull
    public Single<Result<Boolean>> setAiOptOut(
            @NonNull String conversationId, boolean optOut) {
        Call<ConversationAiOptOutDto> call = optOut
                ? settingsApi.optOutOfAi(conversationId)
                : settingsApi.clearAiOptOut(conversationId);
        return operationTracker.track(call(call)
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Boolean>>just(Result.cast(result));
                    }
                    Boolean resolved = successValue(result).getAiOptOut();
                    boolean value = resolved == null ? optOut : resolved;
                    return conversationDao.updateAiOptOut(conversationId, value)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(value)));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Sets or resets the shared conversation wallpaper preset, active photo dim,
     * &amp; scrim strength (V66). Null or blank key resets to the default theme.
     */
    @NonNull
    public Single<Result<Unit>> setWallpaper(
            @NonNull String conversationId,
            @Nullable String wallpaperKey,
            int wallpaperDim) {
        String normalizedKey = wallpaperKey == null || wallpaperKey.isBlank()
                ? null
                : wallpaperKey.trim();
        if (normalizedKey == null) {
            return clearWallpaper(conversationId);
        }
        int clampedDim = Math.max(0, Math.min(100, wallpaperDim));
        return operationTracker.track(callVoid(settingsApi.setWallpaper(
                        conversationId, new WallpaperRequest(normalizedKey, clampedDim)))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Unit>>just(Result.cast(result));
                    }
                    return conversationDao.updateWallpaper(conversationId, normalizedKey, clampedDim)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(Unit.INSTANCE)));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Uploads a shared custom still image wallpaper for all conversation members (V66)
     * and writes through the returned {@code photo:<token>} key to Room.
     */
    @NonNull
    public Single<Result<WallpaperResponse>> uploadWallpaperPhoto(
            @NonNull String conversationId,
            @NonNull Uri uri,
            @Nullable Integer dim) {
        return operationTracker.track(Maybe.fromCallable(() ->
                        AvatarUploadSanitizer.prepare(
                                context, imageCompressor, uri, "wallpaper", MAX_AVATAR_BYTES))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .subscribeOn(Schedulers.io())
                .flatMap(payloadOpt -> {
                    if (payloadOpt.isEmpty()) {
                        return Single.just(Result.failure(
                                new ApiError.Network("wallpaper read failed")));
                    }
                    AvatarUploadSanitizer.Payload payload = payloadOpt.get();
                    MultipartBody.Part part = MultipartBody.Part.createFormData(
                            "file", payload.fileName,
                            RequestBody.create(MediaType.parse(payload.mimeType), payload.bytes));
                    Integer clampedDim = dim == null ? null : Math.max(0, Math.min(100, dim));
                    return call(settingsApi.uploadWallpaperPhoto(conversationId, part, clampedDim))
                            .flatMap(result -> {
                                if (result instanceof Result.Failure<?>) {
                                    return Single.<Result<WallpaperResponse>>just(
                                            Result.cast(result));
                                }
                                WallpaperResponse response = successValue(result);
                                return conversationDao.updateWallpaper(
                                                conversationId,
                                                response.getWallpaperKey(),
                                                response.getWallpaperDim())
                                        .andThen(Single.fromCallable(
                                                () -> new Result.Success<>(response)));
                            });
                }));
    }

    /** Resets the shared conversation wallpaper to the default theme. */
    @NonNull
    public Single<Result<Unit>> clearWallpaper(@NonNull String conversationId) {
        return operationTracker.track(callVoid(settingsApi.clearWallpaper(conversationId))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Unit>>just(Result.cast(result));
                    }
                    return conversationDao.updateWallpaper(conversationId, null, 0)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(Unit.INSTANCE)));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Sets or clears the conversation's disappearing-message timer. The server
     * is the source of truth; the resolved seconds are written through to Room.
     */
    @NonNull
    public Single<Result<Integer>> setDisappearing(
            @NonNull String conversationId, int seconds) {
        return operationTracker.track(call(settingsApi.setDisappearing(
                        conversationId, new DisappearingRequest(seconds)))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Integer>>just(Result.cast(result));
                    }
                    ConversationUpdateDto updated = successValue(result);
                    Integer resolved = updated == null ? null : updated.getDisappearingSeconds();
                    int value = resolved == null ? Math.max(0, seconds) : Math.max(0, resolved);
                    return conversationDao.updateDisappearingSeconds(conversationId, value)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(value)));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Creates a GROUP and writes through the row so the new chat screen has a
     * title before the server broadcast lands. The create response omits the
     * title, so the requested value is kept as a fallback.
     */
    @NonNull
    public Single<Result<String>> createGroup(@NonNull String title, @NonNull List<String> memberIds) {
        String trimmed = title.trim();
        return operationTracker.track(call(groupApi.createGroup(new CreateGroupRequest(trimmed, memberIds)))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<String>>just(Result.cast(result));
                    }
                    ConversationDto created = successValue(result);
                    locallyCreatedIds.add(created.getId());
                    ConversationEntity row = toEntity(created, trimmed);
                    return upsertPreservingClientColumns(Collections.singletonList(row))
                            .andThen(Single.fromCallable(() -> new Result.Success<>(created.getId())));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Member list and title for the group detail screen. No individual detail
     * endpoint is assumed, so this walks the inbox's opaque cursor pages until
     * it finds the row and writes it through to Room. The Room row's archive
     * flag picks the matching inbox variant first; when that flag is stale or
     * the row is absent the other variant is walked once before the lookup is
     * declared missing. A walk that completes with zero items and no cursor is
     * a single empty page — the variant answered in one request, so a genuine
     * miss costs one request per empty variant rather than a second page walk.
     */
    @NonNull
    public Single<Result<GroupDetail>> groupDetail(@NonNull String conversationId) {
        return operationTracker.track(currentUserIdOptional()
                .flatMap(myId -> conversationDao.byId(conversationId)
                        .map(ConversationEntity::isArchived)
                        .defaultIfEmpty(false)
                        .flatMap(archived -> groupDetailPage(
                                        conversationId, myId.orElse(null), null,
                                        new HashSet<>(), archived)
                                .flatMap(result -> isConversationNotFound(result)
                                        ? groupDetailPage(conversationId, myId.orElse(null),
                                                null, new HashSet<>(), !archived)
                                        : Single.just(result))))
                .subscribeOn(Schedulers.io()));
    }

    /** True only for the walk-exhausted lookup miss; real failures must not retry. */
    private static boolean isConversationNotFound(@NonNull Result<GroupDetail> result) {
        return result instanceof Result.Failure<?> failure
                && failure.getError() instanceof ApiError.Unknown unknown
                && MessageRepository.ERROR_CONVERSATION_NOT_FOUND.equals(unknown.getCode());
    }

    @NonNull
    public Single<Result<Void>> addGroupMembers(
            @NonNull String conversationId,
            @NonNull List<String> userIds) {
        return operationTracker.track(callVoid(groupApi.addMembers(
                conversationId, new AddGroupMembersRequest(userIds)))
                .subscribeOn(Schedulers.io()));
    }

    @NonNull
    public Single<Result<Void>> removeGroupMember(
            @NonNull String conversationId,
            @NonNull String userId) {
        return operationTracker.track(callVoid(groupApi.removeMember(conversationId, userId))
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Renames the group (ADMIN-only server-side). On success the local row is
     * patched so {@link #conversationFlow(String)} re-emits without waiting
     * for {@code CONVERSATION_UPDATED}.
     */
    @NonNull
    public Single<Result<Void>> renameGroup(@NonNull String conversationId, @NonNull String title) {
        String trimmed = title.trim();
        return operationTracker.track(callVoid(groupApi.updateConversation(
                        conversationId, new UpdateConversationRequest(trimmed)))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Void>>just(Result.cast(result));
                    }
                    return conversationDao.byId(conversationId)
                            .flatMapCompletable(row -> conversationDao.upsert(withTitle(row, trimmed)))
                            .andThen(Single.fromCallable(ConversationRepository::successVoid));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Group avatar upload (ADMIN-only server-side). On success the local row
     * is patched for an immediate inbox update; other members get the change
     * through {@code CONVERSATION_UPDATED} and their next inbox refresh.
     */
    @NonNull
    public Single<Result<Void>> setGroupAvatar(@NonNull String conversationId, @NonNull Uri uri) {
        return operationTracker.track(Maybe.fromCallable(() ->
                        AvatarUploadSanitizer.prepare(
                                context, imageCompressor, uri, "group-avatar", MAX_AVATAR_BYTES))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .subscribeOn(Schedulers.io())
                .flatMap(payloadOpt -> {
                    if (payloadOpt.isEmpty()) {
                        return Single.just(Result.<Void>failure(
                                new ApiError.Network("avatar read failed")));
                    }
                    AvatarUploadSanitizer.Payload payload = payloadOpt.get();
                    MultipartBody.Part part = MultipartBody.Part.createFormData(
                            "file", payload.fileName,
                            RequestBody.create(MediaType.parse(payload.mimeType), payload.bytes));
                    return call(groupApi.uploadAvatar(conversationId, part))
                            .flatMap(result -> {
                                if (result instanceof Result.Failure<?>) {
                                    return Single.<Result<Void>>just(Result.cast(result));
                                }
                                AvatarResponse avatar = successValue(result);
                                return conversationDao.byId(conversationId)
                                        .flatMapCompletable(row -> conversationDao.upsert(
                                                withAvatarUrl(row, avatar.getAvatarUrl())))
                                        .andThen(Single.fromCallable(
                                                ConversationRepository::successVoid));
                            });
                }));
    }

    /**
     * Self-leave. After the server accepts it, drop only this conversation's
     * cached row, history, and sync cursor. The rest of the inbox stays put.
     */
    @NonNull
    public Single<Result<Void>> leaveGroup(@NonNull String conversationId) {
        // Marked before the call so a reconcile racing the accepted leave
        // cannot read it back as a removal; rolled back when the server
        // rejects so a later real removal still announces.
        voluntaryExitIds.add(conversationId);
        return operationTracker.track(callVoid(groupApi.leaveGroup(conversationId))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        voluntaryExitIds.remove(conversationId);
                        return Single.<Result<Void>>just(Result.cast(result));
                    }
                    return currentUserIdOptional().flatMap(myId -> Completable.fromAction(() -> {
                        synchronized (inboxPagingLock) {
                            locallyCreatedIds.remove(conversationId);
                            inboxWalkIds.remove(conversationId);
                        }
                        String ownerUserId = myId.orElse("");
                        appDatabase.runInTransaction(() ->
                                LocalConversationCleaner.deleteInTransaction(
                                        appDatabase, conversationId, ownerUserId));
                    }).subscribeOn(Schedulers.io()).andThen(Single.fromCallable(
                            ConversationRepository::successVoid)));
                })
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Pins the conversation for the caller with optimistic Room update and rollback on failure.
     */
    @NonNull
    public Single<Result<Void>> pinConversation(@NonNull String conversationId) {
        return operationTracker.track(orderedPin(
                conversationId,
                true,
                state -> pinCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Unpins the conversation for the caller with optimistic Room update and rollback on failure.
     */
    @NonNull
    public Single<Result<Void>> unpinConversation(@NonNull String conversationId) {
        return operationTracker.track(orderedPin(
                conversationId,
                false,
                state -> pinCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    /**
     * Toggles the pin state for the specified conversation.
     */
    @NonNull
    public Single<Result<Void>> setConversationPinned(@NonNull String conversationId, boolean pin) {
        return pin ? pinConversation(conversationId) : unpinConversation(conversationId);
    }

    @Override
    public void close() {
        subscriptions.dispose();
    }

    /**
     * Wipes every in-memory, per-account structure so a session boundary
     * (logout or account switch) can never leak the previous account's state —
     * removal notices, inbox paging cursors, presence observers, the persisted
     * last-sender sidecar and the preference lanes/network queue — into the new
     * account's RAM.
     */
    public void clearForSessionBoundary() {
        synchronized (selfRemovalNoticeLock) {
            pendingSelfRemoval = null;
        }
        announcedRemovalIds.clear();
        voluntaryExitIds.clear();
        locallyCreatedIds.clear();
        synchronized (inboxPagingLock) {
            inboxPresenceObservers.clear();
            seenInboxCursors.clear();
            inboxWalkIds.clear();
            nextInboxCursor = null;
            hasMoreInboxPages = false;
            inboxWalkStartedAtFirstPage = false;
            inboxArchivedMode = false;
            oldestInboxSequence = Long.MAX_VALUE;
            inFlightNextInboxPage = null;
            // Invalidate any paging write that is still in flight for the old account.
            inboxPageGeneration++;
        }
        preferenceLanes.resetForTests();
        preferenceNetwork.resetForSessionBoundary();
        lastSenderStore.clear();
    }

    /** Immediately drops queued preference mutations at session transition start. */
    public void resetPreferenceQueuesForSessionBoundary() {
        preferenceNetwork.resetForSessionBoundary();
        preferenceLanes.resetForTests();
    }

    @VisibleForTesting
    int subscriptionCount() {
        return subscriptions.size();
    }

    /**
     * Realtime events are refresh triggers only; they are never rendered
     * directly. Reconnect requests also pull REST because it is the source
     * of truth after a disconnected interval, and they fan into the same
     * debounced stream so a reconnect burst cannot enqueue uncoalesced pulls.
     *
     * <p>A trigger that lands while a pull is running supersedes it: page one
     * always carries the newest server state, so the in-flight pull is
     * disposed mid-flight rather than queued. switchMapSingle keeps at most
     * one pull in flight and folds a burst into the newest pull; concatMap
     * would serialize one stale redundant pull per trigger, and dropping
     * triggers instead would lose the burst's last message until the next
     * push. Cancellation is safe because the Retrofit call is cancelled, the
     * operation tracker drops the disposed pull, and every paging-state write
     * is generation-guarded.
     *
     * <p>An unexpected error inside a refresh (Room/SQLite race, mapping bug)
     * must not kill this long-lived pump: the inner Single converts it to a
     * logged {@link Result.Failure} so the subscription survives and the next
     * trigger still refreshes. Converting inside the inner also keeps a
     * superseded pull's late error from becoming an undeliverable error routed
     * to {@code RxJavaPlugins.onError}, which would crash the process.
     */
    private void watchPushTriggers() {
        subscriptions.add(session.getEvents()
                .subscribe(this::handlePushEvent, RxJavaPlugins::onError));
        subscriptions.add(session.getResyncRequests()
                .subscribe(ignored -> refreshRequests.onNext(Boolean.TRUE),
                        RxJavaPlugins::onError));
        subscriptions.add(refreshRequests
                .onBackpressureBuffer(4, () -> { }, BackpressureOverflowStrategy.DROP_OLDEST)
                .debounce(PUSH_REFRESH_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
                .switchMapSingle(ignored -> refreshInbox()
                        .onErrorReturn(error -> {
                            LOGGER.log(Level.SEVERE,
                                    "Unexpected inbox refresh failure;"
                                            + " refresh pump stays alive", error);
                            return Result.failure(
                                    new ApiError.Unknown("UNEXPECTED_REFRESH_ERROR"));
                        }))
                .subscribe(ignored -> { }, RxJavaPlugins::onError));
    }

    private void handlePushEvent(ChatEvent event) {
        if (event instanceof ChatEvent.ConversationUpdated updated) {
            if (updated.getConversationId() != null) {
                groupUpdateIds.onNext(updated.getConversationId());
                if ("WALLPAPER_UPDATED".equals(updated.getChange())) {
                    int dim = updated.getWallpaperDim() == null
                            ? 0
                            : Math.max(0, Math.min(100, updated.getWallpaperDim()));
                    // One-shot: patch Room immediately so an open chat updates before refreshInbox().
                    Disposable ignored = conversationDao
                            .updateWallpaper(
                                    updated.getConversationId(),
                                    updated.getWallpaperKey(),
                                    dim)
                            .subscribeOn(Schedulers.io())
                            .subscribe(() -> { }, RxJavaPlugins::onError);
                }
                if (!updated.isRemovalEvent()) {
                    applyRealtimeConversationMetadata(updated);
                }
            }
            if (updated.isRemovalEvent()) {
                // One-shot: a completed Disposable must not accumulate in subscriptions.
                Disposable disposable = handleConversationUpdate(updated).subscribe(
                        removed -> {
                            if (!removed) refreshRequests.onNext(Boolean.TRUE);
                        }, RxJavaPlugins::onError);
                return;
            }
            refreshRequests.onNext(Boolean.TRUE);
        } else if (event instanceof ChatEvent.MessageCreated created) {
            recordLiveLastSender(created.getMessage(), created.getConversationId());
            refreshRequests.onNext(Boolean.TRUE);
        } else if (event instanceof ChatEvent.MessageUpdated updated) {
            recordLiveLastSender(updated.getMessage(), updated.getConversationId());
            refreshRequests.onNext(Boolean.TRUE);
        } else if (event instanceof ChatEvent.MessageDeleted
                || event instanceof ChatEvent.MessageRead) {
            refreshRequests.onNext(Boolean.TRUE);
        }
    }

    /**
     * Keeps the sidecar identity in step with live messages so the inbox row
     * shows {@code You:} immediately instead of waiting for the debounced pull.
     */
    private void recordLiveLastSender(
            @Nullable MessageDto message, @Nullable String eventConversationId) {
        if (message == null) {
            return;
        }
        String conversationId = message.getConversationId() != null
                ? message.getConversationId() : eventConversationId;
        Long seq = message.getSeq();
        if (seq == null) {
            return;
        }
        lastSenderStore.recordLive(conversationId, seq, message.getResolvedSenderId());
    }

    private void applyRealtimeConversationMetadata(@NonNull ChatEvent.ConversationUpdated update) {
        String conversationId = update.getConversationId();
        if (conversationId == null) return;
        String change = update.getChange();
        if (e2eeSession != null
                && (update.isRemovalEvent()
                        || "MEMBERS_ADDED".equals(change)
                        || "E2EE_CHANGED".equals(change)
                        || update.getE2eeEnabled() != null)) {
            e2eeSession.invalidateDevices(conversationId);
        }
        Boolean e2ee = update.getE2eeEnabled();
        if (e2ee != null) {
            Disposable ignored = conversationDao.updateE2eeEnabled(conversationId, e2ee)
                    .subscribeOn(Schedulers.io())
                    .subscribe(() -> { }, RxJavaPlugins::onError);
        }
        Integer disappearing = update.getDisappearingSeconds();
        if (disappearing != null) {
            Disposable ignored = conversationDao
                    .updateDisappearingSeconds(conversationId, disappearing)
                    .subscribeOn(Schedulers.io())
                    .subscribe(() -> { }, RxJavaPlugins::onError);
        }
    }

    /**
     * Applies a membership snapshot. A removal frame is authoritative for the
     * caller: when the snapshot no longer contains this user, the inbox row and
     * its cached history are deleted instead of triggering a refresh that the
     * conservative prune could keep. Removal of another member only refreshes.
     */
    Single<Boolean> handleConversationUpdate(ChatEvent.ConversationUpdated update) {
        String conversationId = update.getConversationId();
        if (conversationId == null) return Single.just(Boolean.FALSE);
        applyRealtimeConversationMetadata(update);
        return operationTracker.track(currentUserIdOptional().flatMap(myId -> {
            String ownerUserId = myId.orElse(null);
            if (ownerUserId == null || !update.isSelfRemoval(ownerUserId)) {
                return Single.just(Boolean.FALSE);
            }
            return Completable.fromAction(() -> {
                synchronized (inboxPagingLock) {
                    locallyCreatedIds.remove(conversationId);
                    inboxWalkIds.remove(conversationId);
                    voluntaryExitIds.remove(conversationId);
                }
                appDatabase.runInTransaction(() ->
                        LocalConversationCleaner.deleteInTransaction(
                                appDatabase, conversationId, ownerUserId));
                if ("MEMBER_REMOVED".equals(update.getChange())) {
                    // The row vanishes locally; without this notice the
                    // removal is silent for the evicted member.
                    announceSelfRemoval(conversationId, update.getTitle());
                }
            }).subscribeOn(Schedulers.io()).andThen(Single.just(Boolean.TRUE));
        }));
    }

    /** Decodes the JWT subject without copying token material into logs or fields. */
    private Maybe<String> currentUserId() {
        return tokenStore.readTokens()
                .flatMap(tokens -> Maybe.fromCallable(
                        () -> TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi)));
    }

    private Single<Optional<String>> currentUserIdOptional() {
        return currentUserId()
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty());
    }

    private Single<Result<GroupDetail>> groupDetailPage(
            String conversationId,
            @Nullable String myId,
            @Nullable String cursor,
            Set<String> seenCursors,
            boolean archived) {
        return fetchInboxItems(MEMBERS_PAGE_LIMIT, cursor, archived).flatMap(result -> {
            if (result instanceof Result.Failure<?>) {
                return Single.<Result<GroupDetail>>just(Result.cast(result));
            }
            InboxFetch fetch = successValue(result);
            ConversationInboxDto inbox = null;
            for (ConversationInboxDto item : fetch.items) {
                if (conversationId.equals(item.getId())) {
                    inbox = item;
                    break;
                }
            }
            if (inbox != null) {
                ConversationEntity row = toEntity(inbox, myId);
                GroupDetail detail = new GroupDetail(inbox.getTitle(), mapMembers(inbox.getMembers()));
                return upsertPreservingClientColumns(Collections.singletonList(row))
                        .andThen(Single.fromCallable(() -> new Result.Success<>(detail)));
            }
            if (fetch.nextCursor == null) {
                // A page with no successor ends this variant's walk; one that
                // completed with zero items and no cursor means the variant
                // is empty, so no second page is ever fetched.
                return Single.just(Result.<GroupDetail>failure(
                        new ApiError.Unknown("CONVERSATION_NOT_FOUND")));
            }
            if (!seenCursors.add(fetch.nextCursor)) {
                return Single.just(Result.<GroupDetail>failure(
                        new ApiError.Unknown("INVALID_INBOX_CURSOR")));
            }
            return groupDetailPage(conversationId, myId, fetch.nextCursor, seenCursors, archived);
        });
    }

    private Single<Result<InboxFetch>> fetchInboxItems(
            @Nullable Integer limit,
            @Nullable String cursor,
            boolean archived) {
        return fetchInboxItems(limit, cursor, archived, null);
    }

    private Single<Result<InboxFetch>> fetchInboxItems(
            @Nullable Integer limit,
            @Nullable String cursor,
            boolean archived,
            @Nullable String labelId) {
        AtomicReference<ResponseBody> responseBody = new AtomicReference<>();
        AtomicReference<String> headerCursor = new AtomicReference<>();
        Call<ResponseBody> request = archived
                ? messageApi.getArchivedConversations(limit, cursor)
                : labelId == null
                        ? messageApi.getConversations(limit, cursor)
                        : messageApi.getConversations(limit, cursor, labelId);
        Call<ResponseBody> capturingCall = new ResponseCapturingCall<>(
                request, response -> {
                    responseBody.set(response.body());
                    headerCursor.set(response.headers().get(NEXT_CURSOR_HEADER));
                });
        return safeApiCall(capturingCall).map(result -> {
            if (result instanceof ApiResult.Success<?>) {
                ResponseBody body = responseBody.get();
                if (body == null) {
                    return Result.<InboxFetch>failure(
                            new ApiError.Unknown(ERROR_UNEXPECTED_EMPTY_BODY));
                }
                final String json;
                try {
                    json = body.string().trim();
                } catch (IOException error) {
                    return Result.<InboxFetch>failure(new ApiError.Network(error.getMessage()));
                }
                InboxFetch parsed = parseInboxBody(json, headerCursor.get());
                if (parsed == null) {
                    return Result.<InboxFetch>failure(new ApiError.Unknown("UNEXPECTED_SHAPE"));
                }
                return new Result.Success<>(parsed);
            }
            if (result instanceof ApiResult.HttpError<?> httpError) {
                return Result.<InboxFetch>failure(
                        ApiError.from(httpError.getStatus(), httpError.getErrorCode()));
            }
            ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
            return Result.<InboxFetch>failure(
                    new ApiError.Network(networkError.getCause().getMessage()));
        });
    }

    private Single<Result<Boolean>> fetchAndPersistInboxPage(
            long generation,
            Integer limit,
            @Nullable String cursor,
            @Nullable String myId,
            boolean firstPage,
            boolean archived) {
        return fetchInboxItems(limit, cursor, archived).flatMap(result -> {
            if (result instanceof Result.Failure<?>) {
                return Single.<Result<Boolean>>just(Result.cast(result));
            }
            InboxFetch fetch = successValue(result);
            synchronized (inboxPagingLock) {
                if (generation != inboxPageGeneration) {
                    return Single.just(staleInboxPageResult());
                }
                if (!firstPage && (!hasMoreInboxPages
                        || !Objects.equals(nextInboxCursor, cursor))) {
                    return Single.just(Result.<Boolean>failure(
                            new ApiError.Unknown("INBOX_CURSOR_CHANGED")));
                }
                if (fetch.nextCursor != null
                        && (fetch.nextCursor.equals(cursor)
                                || seenInboxCursors.contains(fetch.nextCursor))) {
                    return Single.just(Result.<Boolean>failure(
                            new ApiError.Unknown("INVALID_INBOX_CURSOR")));
                }
            }

            List<ConversationEntity> rows = new ArrayList<>(fetch.items.size());
            List<String> pageIds = new ArrayList<>(fetch.items.size());
            Map<String, PeerPresence> presenceSeeds = presenceSeeds(fetch.items, myId);
            AtomicBoolean fullWalkComplete = new AtomicBoolean();
            AtomicBoolean persisted = new AtomicBoolean(fetch.items.isEmpty());
            AtomicBoolean pageAccepted = new AtomicBoolean();
            // Room's asynchronous read and REPLACE can wait independently.
            // Acquire the writer first, then fence generation and merge the
            // current client columns inside the same short transaction.
            Completable persist = fetch.items.isEmpty()
                    ? Completable.complete()
                    : Completable.fromAction(() -> appDatabase.runInTransaction(() -> {
                        synchronized (inboxPagingLock) {
                            if (generation != inboxPageGeneration
                                    || (!firstPage && !Objects.equals(nextInboxCursor, cursor))) {
                                return;
                            }
                            rows.addAll(mapInboxRows(fetch.items, myId));
                            for (ConversationEntity row : rows) pageIds.add(row.getId());
                            conversationDao.upsertAllInTransaction(mergePreservingClientColumns(
                                    rows, conversationDao.byIdsSync(pageIds)));
                            persisted.set(true);
                        }
                    })).subscribeOn(Schedulers.io());
            return persist
                    .andThen(Completable.fromAction(() -> {
                        synchronized (inboxPagingLock) {
                            if (!persisted.get() || generation != inboxPageGeneration
                                    || (!firstPage && !Objects.equals(nextInboxCursor, cursor))) {
                                return;
                            }
                            for (ConversationEntity row : rows) {
                                inboxWalkIds.add(row.getId());
                                oldestInboxSequence = Math.min(
                                        oldestInboxSequence, row.getLastMessageSeq());
                            }
                            locallyCreatedIds.removeAll(pageIds);
                            // The server lists these again, so membership was
                            // restored: earlier leave/removal marks are stale.
                            voluntaryExitIds.removeAll(pageIds);
                            announcedRemovalIds.removeAll(pageIds);
                            if (fetch.nextCursor != null) {
                                seenInboxCursors.add(fetch.nextCursor);
                            }
                            nextInboxCursor = fetch.nextCursor;
                            hasMoreInboxPages = fetch.nextCursor != null;
                            if (fetch.complete && inboxWalkStartedAtFirstPage) {
                                fullWalkComplete.set(true);
                                inboxWalkStartedAtFirstPage = false;
                            }
                            pageAccepted.set(true);
                        }
                    }))
                    // Issue #270: the accepted page just became durable; hand
                    // the epoch-guarded sync re-trigger to the engine before
                    // reconcile's confirm calls delay this chain.
                    .andThen(Completable.fromAction(() -> {
                        if (pageAccepted.get() && isInboxPageGenerationCurrent(generation)) {
                            notifyInboxPagePersistCompleted();
                        }
                    }))
                    .andThen(Completable.fromAction(() -> {
                        if (pageAccepted.get() && isInboxPageGenerationCurrent(generation)) {
                            presenceRepository.seed(presenceSeeds);
                            clearHiddenDirectPeers(fetch.items, presenceSeeds, myId);
                            if (!archived) {
                                updatePresenceObservers(fetch.items, myId, firstPage, generation);
                            }
                        }
                    }))
                    .andThen(Completable.defer(() -> pageAccepted.get()
                            ? reconcileInboxRows(generation, firstPage, fullWalkComplete.get(),
                                    pageIds, oldestInboxSequence, archived, myId)
                            : Completable.complete()))
                    .andThen(Single.fromCallable(() -> {
                        synchronized (inboxPagingLock) {
                            if (!pageAccepted.get() || generation != inboxPageGeneration) {
                                return staleInboxPageResult();
                            }
                            return new Result.Success<Boolean>(hasMoreInboxPages);
                        }
                    }));
        });
    }

    /**
     * Result for a page whose walk was superseded or whose cursor state is
     * still mid-reset. Distinct from {@code Success(false)} so subscribers
     * never read a racing refresh as exhaustion and latch {@code hasMore} off.
     */
    private static Result<Boolean> staleInboxPageResult() {
        return Result.failure(new ApiError.Unknown(ERROR_INBOX_PAGE_STALE));
    }

    private boolean isInboxPageGenerationCurrent(long generation) {
        synchronized (inboxPagingLock) {
            return generation == inboxPageGeneration;
        }
    }

    private InboxFetch parseInboxBody(String body, @Nullable String headerCursor) {
        if (body.isEmpty()) {
            return new InboxFetch(Collections.emptyList(), headerCursor, headerCursor == null);
        }
        try {
            if (body.startsWith("[")) {
                List<ConversationInboxDto> items = listAdapter.fromJson(body);
                return items == null
                        ? null
                        : new InboxFetch(items, headerCursor, headerCursor == null);
            }
            ConversationsPageDto page = pageAdapter.fromJson(body);
            if (page == null) return null;
            String nextCursor = headerCursor != null ? headerCursor : page.getNextCursor();
            boolean hasMore = page.getHasMore() || nextCursor != null;
            if (hasMore && nextCursor == null) return null;
            return new InboxFetch(
                    page.getItems(), nextCursor, !hasMore);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private List<ConversationEntity> mapInboxRows(
            List<ConversationInboxDto> items,
            @Nullable String myId) {
        List<ConversationEntity> rows = new ArrayList<>(items.size());
        for (ConversationInboxDto item : items) rows.add(toEntity(item, myId));
        return rows;
    }

    private Map<String, PeerPresence> presenceSeeds(
            List<ConversationInboxDto> items,
            @Nullable String myId) {
        Map<String, PeerPresence> seeds = new LinkedHashMap<>();
        for (ConversationInboxDto dto : items) {
            PeerPresenceDto presence = dto.getPeerPresence();
            String peerId = dto.resolvedOtherId(myId);
            if (presence == null || peerId == null) continue;
            seeds.put(peerId, new PeerPresence(
                    Boolean.TRUE.equals(presence.getOnline()),
                    TimeAndJwt.isoToEpochMsOrNull(presence.getLastSeenAt())));
        }
        return seeds;
    }

    private void updatePresenceObservers(
            List<ConversationInboxDto> items,
            @Nullable String myId,
            boolean firstPage,
            long generation) {
        Map<String, String> pageObservers = new LinkedHashMap<>();
        for (ConversationInboxDto dto : items) {
            if (!TYPE_DIRECT.equals(dto.getType()) || dto.getPeerPresence() == null) continue;
            String peerId = dto.resolvedOtherId(myId);
            if (peerId != null) pageObservers.put(peerId, dto.getId());
        }
        Map<String, String> currentObservers;
        synchronized (inboxPagingLock) {
            if (generation != inboxPageGeneration) return;
            if (firstPage) inboxPresenceObservers.clear();
            inboxPresenceObservers.putAll(pageObservers);
            currentObservers = new LinkedHashMap<>(inboxPresenceObservers);
        }
        presenceRepository.setPresenceObservers(currentObservers);
    }

    private void clearHiddenDirectPeers(
            List<ConversationInboxDto> items,
            Map<String, PeerPresence> seeds,
            @Nullable String myId) {
        for (ConversationInboxDto dto : items) {
            if (TYPE_DIRECT.equals(dto.getType() != null ? dto.getType() : TYPE_DIRECT)) {
                String peerId = dto.resolvedOtherId(myId);
                if (peerId != null && !seeds.containsKey(peerId)) presenceRepository.clear(peerId);
            }
        }
    }

    /**
     * Safe inbox convergence and reconciliation rule, scoped to one inbox
     * variant (default or archived):
     * 1. A page alone is not a deletion oracle, because active conversations can move
     *    between pages during a paged walk when new messages arrive.
     * 2. However, a first-page refresh must converge so removed/inaccessible conversations
     *    do not stay as stale rows in Room until the next delta sync or realtime push.
     * 3. In a completed walk (single-page or paged), every omitted row of
     *    this variant that was not created locally is a suspect. Even a row
     *    whose cached sequence is below the oldest fetched sequence can move
     *    above the next cursor after page one, so exhaustion is not proof of
     *    access loss.
     * 4. On a partial first page, only omitted rows expected to rank on that
     *    page by their cached sequence are suspects. Intermediate pages do
     *    not reconcile.
     * 5. Before deleting any suspect, confirm its absence against the delta
     *    endpoint (POST /api/v1/sync). An omitted watermark confirms access
     *    loss; a returned watermark or a failed confirmation keeps the row.
     *
     * <p>Rows of the other variant are never candidates in any case: an archived
     * row cannot be pruned by a default-inbox walk and vice versa.
     *
     * <p>A prune announces a removal only for confirmed group losses —
     * an archived conversation keeps its membership and a locally-initiated
     * leave is in {@link #voluntaryExitIds}, so neither produces a notice.
     *
     * <p>While a v2 sync drain holds the cache window, the whole reconcile
     * defers (issue #266): pruning then would wipe a draining conversation's
     * {@code sync_cursors} row via the database triggers and force the next
     * page's pre-commit guard to restart the walk from cursor zero. The
     * deferral is recorded on the drain probe, and the drain's end fires one
     * debounced refresh ({@link #retriggerReconcileAfterDrain()}) that re-runs
     * this reconcile with fresh server state, so convergence is postponed,
     * never lost. The prune transaction is additionally re-checked right
     * before it runs, so a drain that opens while the delta confirm was
     * already on the wire also defers.
     */
    private Completable reconcileInboxRows(
            long generation,
            boolean firstPage,
            boolean isComplete,
            List<String> pageIds,
            long oldestSequenceInPage,
            boolean archived,
            @Nullable String ownerUserId) {
        if (!isInboxPageGenerationCurrent(generation)) {
            return Completable.complete();
        }
        if (pruneSuppressedForActiveDrain()) {
            return Completable.complete();
        }
        if (!firstPage && !isComplete) {
            return Completable.complete();
        }
        // inboxFlow() emits on Room's shared query executor; without observeOn
        // the confirm fetch and the prune runInTransaction would occupy that
        // two-thread pool while holding the writer connection (issue #184).
        return conversationDao.inboxFlow().firstOrError().observeOn(Schedulers.io())
                .flatMapCompletable(localRows -> {
            Set<String> seenIds;
            synchronized (inboxPagingLock) {
                if (generation != inboxPageGeneration) return Completable.complete();
                seenIds = new HashSet<>(isComplete && !firstPage ? inboxWalkIds : pageIds);
            }

            List<ConversationEntity> suspects = new ArrayList<>();
            for (ConversationEntity row : localRows) {
                if (row.isArchived() != archived
                        || seenIds.contains(row.getId())
                        || locallyCreatedIds.contains(row.getId())) {
                    continue;
                }
                if (isComplete || row.getLastMessageSeq() >= oldestSequenceInPage) {
                    suspects.add(row);
                }
            }
            Completable confirmation = confirmAbsenceAndPrune(generation, suspects, ownerUserId);
            if (!isComplete) return confirmation;
            return confirmation.andThen(Completable.fromAction(() -> {
                synchronized (inboxPagingLock) {
                    if (generation == inboxPageGeneration) locallyCreatedIds.removeAll(seenIds);
                }
            }));
        });
    }

    /**
     * Confirms suspects against the authoritative delta endpoint. The server
     * lists every conversation the caller can still access; an omitted
     * watermark therefore proves the conversation is gone, so its local cache
     * is pruned atomically with its dependent local rows. A prune the server
     * confirmed also announces the removal when it was one.
     *
     * <p>Both the confirm call and the prune transaction defer while a sync
     * drain holds the cache window (issue #266): the confirm is skipped to
     * keep the drain's own HTTP and writer free of competing work, and the
     * transaction is re-checked after the confirm returns so a drain that
     * opened mid-flight still defers the delete. A superseded inbox walk
     * must likewise not delete based on a stale confirmation.
     */
    private Completable confirmAbsenceAndPrune(
            long generation, List<ConversationEntity> suspects, @Nullable String ownerUserId) {
        if (suspects.isEmpty() || !isInboxPageGenerationCurrent(generation)
                || pruneSuppressedForActiveDrain()) {
            return Completable.complete();
        }
        return confirmedInaccessibleIds(suspects).flatMapCompletable(lostIds -> {
            List<ConversationEntity> toPrune = new ArrayList<>();
            for (ConversationEntity suspect : suspects) {
                if (lostIds.contains(suspect.getId())) {
                    toPrune.add(suspect);
                }
            }
            if (toPrune.isEmpty()) {
                return Completable.complete();
            }
            return Completable.defer(() -> {
                if (!isInboxPageGenerationCurrent(generation)
                        || pruneSuppressedForActiveDrain()) {
                    return Completable.complete();
                }
                List<ConversationEntity> pruned = new ArrayList<>();
                return Completable.fromAction(() -> appDatabase.runInTransaction(() -> {
                    if (pruneSuppressedForActiveDrain()) return;
                    for (ConversationEntity row : toPrune) {
                        // Acquire the writer before checking the generation. A
                        // newer refresh can supersede this walk while Room is
                        // waiting for the writer. Serialize each short delete
                        // with a refresh reset, not the entire candidate batch.
                        synchronized (inboxPagingLock) {
                            if (generation != inboxPageGeneration) return;
                            LocalConversationCleaner.deleteInTransaction(
                                    appDatabase, row.getId(), ownerUserId);
                            pruned.add(row);
                        }
                    }
                })).andThen(emitRemovalNotices(pruned));
            });
        });
    }

    /** Shared drain probe of the attached sync engine; null when no engine is wired. */
    @Nullable
    private SyncDrainProbe drainProbe() {
        MessageRepository messages = this.messageRepository;
        return messages == null ? null : messages.drainProbe();
    }

    /**
     * Whether a v2 sync drain is currently committing pages, in which case the
     * reconcile must not prune rows: a prune deletes {@code conversations}
     * rows mid-drain and the database triggers wipe that conversation's
     * {@code sync_cursors} row, so the next page's pre-commit guard mismatches
     * and the whole walk restarts from cursor zero (issue #266). The skipped
     * work is recorded on the drain probe — a plain counter — and re-run by
     * the once-on-drain-end refresh, so nothing is lost. This check itself is
     * a volatile read plus, on the suppressed path, a counter increment: no
     * logging, no Rx chain, and no Room statement (#264).
     */
    private boolean pruneSuppressedForActiveDrain() {
        SyncDrainProbe probe = drainProbe();
        if (probe == null || !probe.isDrainActive()) return false;
        probe.onPruneSuppressed();
        return true;
    }

    /**
     * Registers the drain-end deferral hook on the shared probe, in the
     * {@code onFlightJoined} seam style: a field write, no constructor or Hilt
     * changes. Repositories without an attached sync engine keep the probe's
     * no-op default and prune exactly as before.
     */
    private void wireDrainEndRetrigger() {
        SyncDrainProbe probe = drainProbe();
        if (probe != null) probe.onPrunesDeferredDrainEnd = this::retriggerReconcileAfterDrain;
    }

    /**
     * Once-per-drain re-trigger (issue #266): a reconcile that deferred prune
     * work while a drain held the cache window must still converge, and an
     * idle app has no guaranteed push to do it. The drain thread fires this
     * after the window closed; it feeds the existing debounced refresh pump,
     * so it coalesces with any push-triggered refresh into a single pull, and
     * a refresh that lands inside the next drain simply defers again.
     */
    private void retriggerReconcileAfterDrain() {
        refreshRequests.onNext(Boolean.TRUE);
    }

    /**
     * Hands the completed inbox-page persist to the sync engine (issue #270):
     * the startup reconnect sync may have drained zero pages because this
     * persist had not landed yet, and no other path re-triggers it. The
     * engine coalesces to one epoch-guarded drain per session epoch; this
     * call is plain memory only, so it stays safe on the Room executor
     * thread that completed the persist (issue #264).
     */
    private void notifyInboxPagePersistCompleted() {
        MessageRepository messages = this.messageRepository;
        if (messages != null) messages.onInboxPagePersistCompleted();
    }

    /**
     * Asks the authoritative delta endpoint which of the candidates the caller
     * can still reach and returns the ids it cannot. The server omits a
     * conversation whose member row is gone, which is the only signal that
     * separates a removal from an archive — an archived conversation stays
     * listed because the caller is still a member. The server evaluates only
     * a bounded number of watermarks per request, so candidates are asked in
     * the same chunks the sync engine uses and the lost sets are unioned.
     * Every failure fails closed: an unverifiable loss is not a confirmed
     * removal, and one failed chunk makes the whole confirmation
     * unverifiable.
     */
    private Single<Set<String>> confirmedInaccessibleIds(List<ConversationEntity> candidates) {
        if (candidates.isEmpty()) {
            return Single.just(Collections.emptySet());
        }
        List<SyncRequest.Watermark> watermarks = new ArrayList<>(candidates.size());
        for (ConversationEntity candidate : candidates) {
            watermarks.add(new SyncRequest.Watermark(
                    candidate.getId(), candidate.getLastMessageSeq()));
        }
        List<SyncRequest> requests = SyncEngine.splitWatermarks(watermarks, 1, null);
        return Flowable.fromIterable(requests)
                .concatMapSingle(this::accessibleConversationIds)
                .collect(HashSet<String>::new, Set::addAll)
                .map(accessible -> {
                    Set<String> lost = new HashSet<>();
                    for (ConversationEntity candidate : candidates) {
                        if (!accessible.contains(candidate.getId())) {
                            lost.add(candidate.getId());
                        }
                    }
                    return lost;
                })
                .onErrorResumeNext(unverifiable -> Single.just(Collections.emptySet()));
    }

    /**
     * Ids the caller can still reach within one bounded sync request. Any
     * call or response failure surfaces as an error so the confirmation can
     * fail closed as a whole instead of reading a partial answer as a loss.
     */
    private Single<Set<String>> accessibleConversationIds(SyncRequest request) {
        Call<SyncResponse> call;
        try {
            call = messageApi.syncDeltas(request);
        } catch (RuntimeException e) {
            return Single.error(e);
        }
        if (call == null) {
            return Single.error(new IOException("sync delta request failed"));
        }
        return safeApiCall(call).map(result -> {
            if (!(result instanceof ApiResult.Success<?> success)) {
                throw new IOException("sync delta request failed");
            }
            SyncResponse response = (SyncResponse) success.getBody();
            if (response == null) {
                throw new IOException("sync delta request failed");
            }
            Set<String> accessible = new HashSet<>();
            for (SyncResponse.ConversationDeltaDto delta : response.getDeltas()) {
                if (delta.getConversationId() != null) {
                    accessible.add(delta.getConversationId());
                }
            }
            return accessible;
        });
    }

    /**
     * Delivers the removal notice for every pruned group row the caller did
     * not leave voluntarily. The caller must already have confirmed the
     * access loss; this only performs the group/voluntary gating and emits.
     */
    private Completable emitRemovalNotices(List<ConversationEntity> confirmedLost) {
        return Completable.fromAction(() -> {
            for (ConversationEntity row : confirmedLost) {
                if (!TYPE_GROUP.equals(row.getType())
                        || voluntaryExitIds.contains(row.getId())) {
                    continue;
                }
                announceSelfRemoval(row.getId(), row.getTitle());
            }
        });
    }

    @NonNull
    private Single<Result<Void>> orderedArchive(
            @NonNull String conversationId,
            boolean archived,
            @NonNull Function<Boolean, Call<Void>> callForArchived) {
        return Single.defer(() -> {
            ConversationPreferenceLanes.Ticket ticket =
                    preferenceLanes.begin(conversationId, ConversationPreferenceLanes.Kind.ARCHIVE);
            AtomicBoolean handedToQueue = new AtomicBoolean(false);
            return conversationDao.byId(conversationId)
                    .flatMapSingle(existing -> {
                        preferenceNetwork.seedArchiveIfUnknown(conversationId, existing.isArchived());
                        return conversationDao.updateArchived(conversationId, archived)
                                .andThen(Single.defer(() -> {
                                    handedToQueue.set(true);
                                    return preferenceNetwork.submitArchive(
                                            conversationId, ticket, archived, callForArchived);
                                }));
                    })
                    .switchIfEmpty(Single.just(Result.failure(
                            new ApiError.Unknown("CONVERSATION_NOT_FOUND"))))
                    .doFinally(() -> {
                        if (!handedToQueue.get()) {
                            preferenceLanes.finish(
                                    conversationId,
                                    ConversationPreferenceLanes.Kind.ARCHIVE,
                                    ticket.version);
                        }
                    });
        });
    }

    @NonNull
    private Single<Result<Void>> orderedMute(
            @NonNull String conversationId,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            @NonNull Function<ConversationPreferenceNetworkQueue.MuteState, Call<Void>> callForState) {
        return Single.defer(() -> {
            ConversationPreferenceLanes.Ticket ticket =
                    preferenceLanes.begin(conversationId, ConversationPreferenceLanes.Kind.MUTE);
            AtomicBoolean handedToQueue = new AtomicBoolean(false);
            ConversationPreferenceNetworkQueue.MuteState desired =
                    new ConversationPreferenceNetworkQueue.MuteState(muted, mutedUntilEpochMs);
            return conversationDao.byId(conversationId)
                    .flatMapSingle(existing -> {
                        preferenceNetwork.seedMuteIfUnknown(
                                conversationId, existing.isMuted(), existing.getMutedUntilEpochMs());
                        return conversationDao.updateMute(conversationId, muted, mutedUntilEpochMs)
                                .andThen(Single.defer(() -> {
                                    handedToQueue.set(true);
                                    return preferenceNetwork.submitMute(
                                            conversationId, ticket, desired, callForState);
                                }));
                    })
                    .switchIfEmpty(Single.just(Result.failure(
                            new ApiError.Unknown("CONVERSATION_NOT_FOUND"))))
                    .doFinally(() -> {
                        if (!handedToQueue.get()) {
                            preferenceLanes.finish(
                                    conversationId,
                                    ConversationPreferenceLanes.Kind.MUTE,
                                    ticket.version);
                        }
                    });
        });
    }

    @NonNull
    private Single<Result<Void>> orderedPin(
            @NonNull String conversationId,
            boolean pinned,
            @NonNull Function<ConversationPreferenceNetworkQueue.PinState, Call<Void>> callForState) {
        return Single.defer(() -> {
            ConversationPreferenceLanes.Ticket ticket =
                    preferenceLanes.begin(conversationId, ConversationPreferenceLanes.Kind.PIN);
            AtomicBoolean handedToQueue = new AtomicBoolean(false);
            long pinnedAt = pinned ? System.currentTimeMillis() : 0L;
            Long appliedPinnedAt = pinned ? pinnedAt : null;
            ConversationPreferenceNetworkQueue.PinState desired =
                    new ConversationPreferenceNetworkQueue.PinState(pinned, appliedPinnedAt);
            return conversationDao.byId(conversationId)
                    .flatMapSingle(existing -> {
                        preferenceNetwork.seedPinIfUnknown(
                                conversationId, existing.isPinned(), existing.getPinnedAt());
                        return conversationDao.updatePin(conversationId, pinned, appliedPinnedAt)
                                .andThen(Single.defer(() -> {
                                    handedToQueue.set(true);
                                    return preferenceNetwork.submitPin(
                                            conversationId, ticket, desired, callForState);
                                }));
                    })
                    .switchIfEmpty(Single.just(Result.failure(
                            new ApiError.Unknown("CONVERSATION_NOT_FOUND"))))
                    .doFinally(() -> {
                        if (!handedToQueue.get()) {
                            preferenceLanes.finish(
                                    conversationId,
                                    ConversationPreferenceLanes.Kind.PIN,
                                    ticket.version);
                        }
                    });
        });
    }

    @NonNull
    private Single<Result<Void>> resolveArchiveNetwork(
            @NonNull String conversationId,
            long version,
            @NonNull Result<Void> result) {
        return resolveOrderedPreferenceResult(
                conversationId,
                ConversationPreferenceLanes.Kind.ARCHIVE,
                version,
                result,
                rollbackArchive(conversationId).andThen(Single.just(result)));
    }

    @NonNull
    private Single<Result<Void>> resolveMuteNetwork(
            @NonNull String conversationId,
            long version,
            @NonNull Result<Void> result) {
        return resolveOrderedPreferenceResult(
                conversationId,
                ConversationPreferenceLanes.Kind.MUTE,
                version,
                result,
                rollbackMute(conversationId).andThen(Single.just(result)));
    }

    @NonNull
    private Single<Result<Void>> resolvePinNetwork(
            @NonNull String conversationId,
            long version,
            @NonNull Result<Void> result) {
        return resolveOrderedPreferenceResult(
                conversationId,
                ConversationPreferenceLanes.Kind.PIN,
                version,
                result,
                rollbackPin(conversationId).andThen(Single.just(result)));
    }

    @NonNull
    private Completable rollbackArchive(@NonNull String conversationId) {
        return conversationDao.updateArchived(
                conversationId, preferenceNetwork.confirmedArchived(conversationId));
    }

    @NonNull
    private Completable rollbackMute(@NonNull String conversationId) {
        ConversationPreferenceNetworkQueue.MuteState confirmed =
                preferenceNetwork.confirmedMute(conversationId);
        return conversationDao.updateMute(
                conversationId, confirmed.muted, confirmed.mutedUntilEpochMs);
    }

    @NonNull
    private Completable rollbackPin(@NonNull String conversationId) {
        ConversationPreferenceNetworkQueue.PinState confirmed =
                preferenceNetwork.confirmedPin(conversationId);
        return conversationDao.updatePin(
                conversationId, confirmed.pinned, confirmed.pinnedAtEpochMs);
    }

    @NonNull
    private Call<Void> muteCallFor(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceNetworkQueue.MuteState state) {
        if (!state.muted) {
            return settingsApi.unmute(conversationId);
        }
        if (state.mutedUntilEpochMs == null) {
            return settingsApi.mute(conversationId, MuteRequest.forever());
        }
        return settingsApi.mute(
                conversationId,
                MuteRequest.until(java.time.Instant.ofEpochMilli(state.mutedUntilEpochMs)));
    }

    @NonNull
    private Call<Void> pinCallFor(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceNetworkQueue.PinState state) {
        return state.pinned
                ? messageApi.pinConversation(conversationId)
                : messageApi.unpinConversation(conversationId);
    }

    @NonNull
    private Single<Result<Void>> resolveOrderedPreferenceResult(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceLanes.Kind kind,
            long version,
            @NonNull Result<Void> result,
            @NonNull Single<Result<Void>> rollback) {
        if (preferenceLanes.isStale(conversationId, kind, version)) {
            preferenceLanes.finish(conversationId, kind, version);
            return Single.just(successVoid());
        }
        if (result instanceof Result.Failure<?>) {
            return rollback.doOnSuccess(ignored ->
                    preferenceLanes.finish(conversationId, kind, version));
        }
        preferenceLanes.finish(conversationId, kind, version);
        return Single.just(successVoid());
    }

    private boolean preservePreferenceMuted(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.MUTE)) {
            return old.isMuted();
        }
        return row.isMuted();
    }

    @Nullable
    private Long preservePreferenceMutedUntil(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.MUTE)) {
            return old.getMutedUntilEpochMs();
        }
        return row.getMutedUntilEpochMs();
    }

    private boolean preservePreferenceArchived(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.ARCHIVE)) {
            return old.isArchived();
        }
        return row.isArchived();
    }

    private boolean preservePreferencePinned(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.PIN)) {
            return old.isPinned();
        }
        return row.isPinned();
    }

    @Nullable
    private Long preservePreferencePinnedAt(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.PIN)) {
            return old.getPinnedAt();
        }
        return row.getPinnedAt();
    }

    /**
     * Room uses REPLACE, so preserve client-only fields that REST does not
     * carry: {@code peerReadSeq}, an already-known role, and the peer id.
     */
    private Completable upsertPreservingClientColumns(List<ConversationEntity> rows) {
        if (rows.isEmpty()) return Completable.complete();
        List<String> ids = new ArrayList<>(rows.size());
        for (ConversationEntity row : rows) ids.add(row.getId());
        return conversationDao.byIds(ids).flatMapCompletable(priorRows ->
                conversationDao.upsertAll(mergePreservingClientColumns(rows, priorRows)))
                .subscribeOn(Schedulers.io());
    }

    private List<ConversationEntity> mergePreservingClientColumns(
            List<ConversationEntity> rows, List<ConversationEntity> priorRows) {
        Map<String, ConversationEntity> prior = new HashMap<>();
        for (ConversationEntity row : priorRows) prior.put(row.getId(), row);
        List<ConversationEntity> merged = new ArrayList<>(rows.size());
        for (ConversationEntity row : rows) {
            ConversationEntity old = prior.get(row.getId());
            String conversationId = row.getId();
            if (!preferenceLanes.preserveLocalOverServer(
                    conversationId, ConversationPreferenceLanes.Kind.MUTE)) {
                preferenceNetwork.noteServerMute(
                        conversationId, row.isMuted(), row.getMutedUntilEpochMs());
            }
            if (!preferenceLanes.preserveLocalOverServer(
                    conversationId, ConversationPreferenceLanes.Kind.ARCHIVE)) {
                preferenceNetwork.noteServerArchive(conversationId, row.isArchived());
            }
            if (!preferenceLanes.preserveLocalOverServer(
                    conversationId, ConversationPreferenceLanes.Kind.PIN)) {
                preferenceNetwork.noteServerPin(
                        conversationId, row.isPinned(), row.getPinnedAt());
            }
            boolean keepNewerLocalActivity = old != null
                    && old.getLastMessageSeq() > row.getLastMessageSeq();
            merged.add(new ConversationEntity(
                    row.getId(),
                    row.getType(),
                    row.getTitle(),
                    keepNewerLocalActivity ? old.getLastMessageSeq() : row.getLastMessageSeq(),
                    keepNewerLocalActivity ? old.getLastMessageContent() : row.getLastMessageContent(),
                    keepNewerLocalActivity ? old.getLastMessageSenderName() : row.getLastMessageSenderName(),
                    keepNewerLocalActivity ? old.getLastMessageAt() : row.getLastMessageAt(),
                    keepNewerLocalActivity ? old.getUnreadCount() : row.getUnreadCount(),
                    row.getOtherUserName(),
                    row.getOtherUserAvatar(),
                    row.getAvatarUrl(),
                    Math.max(old != null ? old.getPeerReadSeq() : 0L, row.getPeerReadSeq()),
                    row.getMyRole() != null ? row.getMyRole() : old != null ? old.getMyRole() : null,
                    row.getOtherUserId() != null
                            ? row.getOtherUserId()
                            : old != null ? old.getOtherUserId() : null,
                    keepNewerLocalActivity
                            ? old.getLastMessageDeleted()
                            : row.getLastMessageDeleted(),
                    Math.max(old != null ? old.getPeerDeliveredSeq() : 0L,
                            row.getPeerDeliveredSeq()),
                    preservePreferenceMuted(old, row, row.getId()),
                    preservePreferenceMutedUntil(old, row, row.getId()),
                    preservePreferenceArchived(old, row, row.getId()),
                    row.isAiOptOut(),
                    preservePreferencePinned(old, row, row.getId()),
                    preservePreferencePinnedAt(old, row, row.getId()),
                    row.getLabelIdsCsv(),
                    row.isE2eeEnabled(),
                    keepNewerLocalActivity
                            ? old.isLastMessageEncrypted()
                            : row.isLastMessageEncrypted(),
                    keepNewerLocalActivity
                            ? old.getLastMessageType()
                            : row.getLastMessageType(),
                    row.getDisappearingSeconds(),
                    row.getStreakCount(),
                    row.isStreakAtRisk(),
                    row.getWallpaperKey(),
                    row.getWallpaperDim()));
        }
        return merged;
    }

    /** Caller read watermark remembered for inbox rendering and unread divider anchoring. */
    public long peekMyLastReadSeq(@NonNull String conversationId) {
        return inboxReadWatermarkCache.peek(conversationId);
    }

    private void rememberInboxLastReadSeq(@NonNull String conversationId, @Nullable Long lastReadSeq) {
        if (lastReadSeq == null || lastReadSeq <= 0L) {
            return;
        }
        inboxReadWatermarkCache.adopt(conversationId, lastReadSeq);
        if (messageRepository != null) {
            messageRepository.adoptInboxReadSeqFromCache(conversationId, lastReadSeq);
        }
    }

    /** Maps the flexible inbox wire shape into the stable Room row. */
    private ConversationEntity toEntity(ConversationInboxDto dto, @Nullable String myId) {
        if (dto.getId() != null) {
            rememberInboxLastReadSeq(dto.getId(), dto.getLastReadSeq());
        }
        Long lastSeq = dto.resolvedLastSeq();
        String lastAt = dto.resolvedLastAt();
        // Inbox pulls are authoritative and may rewind after a delete/expiry.
        lastSenderStore.recordSnapshot(dto.getId(), lastSeq == null ? 0L : lastSeq,
                dto.resolvedLastSenderId());
        List<ConversationMemberDto> members = dto.getMembers();
        String myRole = null;
        for (ConversationMemberDto member : members) {
            if (myId != null && myId.equals(member.getUserId())) {
                myRole = member.getRole();
                break;
            }
        }
        boolean pinned = dto.isPinned();
        Long pinnedAtMs = dto.getPinnedAt() != null ? TimeAndJwt.isoToEpochMsOrNull(dto.getPinnedAt()) : null;
        return new ConversationEntity(
                dto.getId(),
                dto.getType() != null ? dto.getType() : TYPE_DIRECT,
                dto.getTitle(),
                lastSeq != null ? lastSeq : 0L,
                dto.resolvedLastContent(),
                dto.resolvedLastSender(),
                lastAt != null ? TimeAndJwt.isoToEpochMs(lastAt) : null,
                dto.getUnreadCount() != null ? dto.getUnreadCount() : 0,
                dto.resolvedOtherName(myId),
                dto.resolvedOtherAvatar(myId),
                dto.getAvatarUrl(),
                dto.resolvedPeerReadSeq(),
                myRole,
                dto.resolvedOtherId(myId),
                dto.getLastMessage() != null && dto.getLastMessage().getDeletedAt() != null,
                dto.resolvedPeerDeliveredSeq(),
                Boolean.TRUE.equals(dto.getMuted()),
                dto.getMutedUntil() == null
                        ? null
                        : TimeAndJwt.isoToEpochMsOrNull(dto.getMutedUntil()),
                Boolean.TRUE.equals(dto.getArchived()),
                Boolean.TRUE.equals(dto.getAiOptOut()),
                pinned,
                pinnedAtMs,
                String.join(",", dto.getLabels()),
                Boolean.TRUE.equals(dto.getE2eeEnabled()),
                Boolean.TRUE.equals(dto.getLastMessageEncrypted()),
                dto.resolvedLastType(),
                dto.getDisappearingSeconds() == null ? 0
                        : Math.max(0, dto.getDisappearingSeconds()),
                dto.resolvedStreakCount(),
                dto.resolvedStreakAtRisk(),
                dto.getWallpaperKey(),
                dto.resolvedWallpaperDim());
    }

    private ConversationEntity toEntity(ConversationDto dto, String fallbackTitle) {
        return new ConversationEntity(
                dto.getId(),
                dto.getType() != null ? dto.getType() : TYPE_GROUP,
                dto.getTitle() != null ? dto.getTitle() : fallbackTitle,
                0L,
                null,
                null,
                null,
                0,
                null,
                null,
                dto.getAvatarUrl(),
                0L,
                GroupMember.ROLE_ADMIN,
                null,
                false,
                0L,
                false,
                null,
                false,
                Boolean.TRUE.equals(dto.getAiOptOut()),
                false,
                null);
    }

    private List<GroupMember> mapMembers(List<ConversationMemberDto> members) {
        List<GroupMember> mapped = new ArrayList<>();
        for (ConversationMemberDto member : members) {
            String userId = member.getUserId();
            if (userId == null) continue;
            String displayName = member.getDisplayName() != null
                    ? member.getDisplayName()
                    : member.getPhone() != null ? member.getPhone() : "";
            mapped.add(new GroupMember(
                    userId, displayName, member.getPhone(), member.getAvatarUrl(), member.getRole()));
        }
        return Collections.unmodifiableList(mapped);
    }

    private ConversationSummary toSummary(
            ConversationEntity row,
            Map<String, PeerPresence> presence) {
        PeerPresence peer = TYPE_DIRECT.equals(row.getType()) && row.getOtherUserId() != null
                ? presence.get(row.getOtherUserId())
                : null;
        long myLastReadSeq = peekMyLastReadSeq(row.getId());
        ConversationSummary summary = new ConversationSummary(
                row.getId(),
                row.getType(),
                row.getTitle(),
                row.getLastMessageContent(),
                row.getLastMessageSenderName(),
                row.getLastMessageAt(),
                row.getLastMessageSeq(),
                row.getUnreadCount(),
                myLastReadSeq,
                row.getOtherUserName(),
                row.getOtherUserAvatar(),
                row.getAvatarUrl(),
                row.getPeerReadSeq(),
                row.getPeerDeliveredSeq(),
                row.getMyRole(),
                row.getOtherUserId(),
                row.getLastMessageDeleted(),
                peer,
                row.isMuted(),
                row.getMutedUntilEpochMs(),
                row.isArchived(),
                row.isAiOptOut(),
                row.isPinned(),
                row.getPinnedAt(),
                row.getLabelIds(),
                row.isE2eeEnabled(),
                row.isLastMessageEncrypted(),
                row.getLastMessageType(),
                row.getDisappearingSeconds(),
                row.getStreakCount(),
                row.isStreakAtRisk(),
                row.getWallpaperKey(),
                row.getWallpaperDim());
        String lastSenderId = lastSenderStore.senderIdFor(
                row.getId(), row.getLastMessageSeq());
        return lastSenderId == null ? summary : summary.withLastMessageSenderId(lastSenderId);
    }

    private ConversationEntity withTitle(ConversationEntity row, String title) {
        return row.withTitle(title);
    }

    private ConversationEntity withAvatarUrl(ConversationEntity row, @Nullable String avatarUrl) {
        return row.withAvatarUrl(avatarUrl);
    }

    /** Maps network-layer outcomes to the domain Result vocabulary. */
    private <T> Single<Result<T>> call(@NonNull Call<T> call) {
        return call(call, ApiError::from);
    }

    private <T> Single<Result<T>> call(
            @NonNull Call<T> call,
            @NonNull BiFunction<Integer, String, ApiError> mapError) {
        return safeApiCall(call).map(result -> toDomainResult(result, mapError));
    }

    private Single<Result<Void>> callVoid(@NonNull Call<?> call) {
        return callVoid(call, ApiError::from);
    }

    private Single<Result<Void>> callVoid(
            @NonNull Call<?> call,
            @NonNull BiFunction<Integer, String, ApiError> mapError) {
        return safeApiCall(call).map(result -> {
            if (result instanceof ApiResult.Success<?>) return successVoid();
            if (result instanceof ApiResult.HttpError<?> httpError) {
                return Result.<Void>failure(mapError.apply(httpError.getStatus(), httpError.getErrorCode()));
            }
            ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
            return Result.<Void>failure(new ApiError.Network(networkError.getCause().getMessage()));
        });
    }

    /**
     * Shared Retrofit adapter. IO failures stay typed ApiResult values; an
     * erased empty-body cast becomes an unexpected-body error.
     */
    private <T> Single<ApiResult<T>> safeApiCall(@NonNull Call<T> call) {
        return Single.defer(() -> ApiResult.safeApiCall(call))
                .onErrorResumeNext(error -> {
                    if (error instanceof ClassCastException) {
                        return Single.just(new ApiResult.HttpError<T>(
                                200, ERROR_UNEXPECTED_EMPTY_BODY));
                    }
                    return Single.error(error);
                })
                .subscribeOn(Schedulers.io());
    }

    private <T> Result<T> toDomainResult(
            ApiResult<T> result,
            BiFunction<Integer, String, ApiError> mapError) {
        if (result instanceof ApiResult.Success<?> success) {
            Object body = success.getBody();
            if (body == null || body instanceof com.nexachat.core.common.Unit) {
                return Result.<T>failure(new ApiError.Unknown(ERROR_UNEXPECTED_EMPTY_BODY));
            }
            @SuppressWarnings("unchecked")
            T value = (T) body;
            return new Result.Success<>(value);
        }
        if (result instanceof ApiResult.HttpError<?> httpError) {
            return Result.<T>failure(mapError.apply(httpError.getStatus(), httpError.getErrorCode()));
        }
        ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
        return Result.<T>failure(new ApiError.Network(networkError.getCause().getMessage()));
    }

    @SuppressWarnings("unchecked")
    private static <T> T successValue(Result<T> result) {
        return (T) ((Result.Success<?>) result).getValue();
    }

    private static Result<Void> successVoid() {
        return new Result.Success<>(null);
    }

    /** Payload for {@link #selfRemovals()}: the evicted group, titled when the frame carried it. */
    public record SelfRemovalNotice(@NonNull String conversationId, @Nullable String title) {
    }

    private static final class InboxFetch {
        private final List<ConversationInboxDto> items;
        @Nullable private final String nextCursor;
        private final boolean complete;

        private InboxFetch(List<ConversationInboxDto> items, @Nullable String nextCursor, boolean complete) {
            this.items = items;
            this.nextCursor = nextCursor;
            this.complete = complete;
        }
    }

    /** Keeps response headers available while {@code safeApiCall} executes the Retrofit call. */
    private static final class ResponseCapturingCall<T> implements Call<T> {
        private final Call<T> delegate;
        private final java.util.function.Consumer<Response<T>> capture;

        private ResponseCapturingCall(Call<T> delegate, java.util.function.Consumer<Response<T>> capture) {
            this.delegate = delegate;
            this.capture = capture;
        }

        @Override
        public Response<T> execute() throws IOException {
            Response<T> response = delegate.execute();
            capture.accept(response);
            return response;
        }

        @Override
        public void enqueue(Callback<T> callback) {
            delegate.enqueue(new Callback<>() {
                @Override
                public void onResponse(Call<T> call, Response<T> response) {
                    capture.accept(response);
                    callback.onResponse(ResponseCapturingCall.this, response);
                }

                @Override
                public void onFailure(Call<T> call, Throwable error) {
                    callback.onFailure(ResponseCapturingCall.this, error);
                }
            });
        }

        @Override
        public boolean isExecuted() { return delegate.isExecuted(); }
        @Override
        public void cancel() { delegate.cancel(); }
        @Override
        public boolean isCanceled() { return delegate.isCanceled(); }
        @Override
        public Call<T> clone() { return new ResponseCapturingCall<>(delegate.clone(), capture); }
        @Override
        public okhttp3.Request request() { return delegate.request(); }
        @Override
        public Timeout timeout() { return delegate.timeout(); }
    }
}
