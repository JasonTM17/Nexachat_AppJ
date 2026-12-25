package com.nexachat.data.sync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.crypto.E2eeMessageMapping;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.support.ConversationWatermark;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.nexachat.core.network.dto.ReactionUpdateDto;
import com.nexachat.core.network.dto.SyncRequest;
import com.nexachat.core.network.dto.SyncResponse;
import com.nexachat.core.storage.TokenStore;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.support.MessageStateApplier;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.data.support.TimeAndJwt;
/**
 * Client Delta Sync Engine: aggregates all conversation watermarks,
 * requests POST /api/v1/sync, and applies the delta bundle in a single Room transaction.
 */
@Singleton
public final class SyncEngine {
    // Matches Render production cap (nexachat.sync.max-watermarks = 50).
    private static final int MAX_WATERMARKS_PER_REQUEST = 50;
    private static final int DELTA_LIMIT_PER_CONVERSATION = 50;
    /** Upper bound on continuation requests per watermark batch; prevents a stuck server page. */
    public static final int MAX_DRAIN_PAGES = 20;
    /** Maximum consecutive bounded retries when deltas continue past the page bound. */
    public static final int MAX_BOUNDED_RETRIES = 2;

    private final AppDatabase appDatabase;
    private final MessageApi messageApi;
    private final MessageDao messageDao;
    private final ConversationDao conversationDao;
    private final ReactionDao reactionDao;
    private final TokenStore tokenStore;
    private final Moshi moshi;
    private final TokenRefresher tokenRefresher;
    private final SessionOperationTracker operationTracker;
    @Nullable private final E2eeSession e2eeSession;
    private final JsonAdapter<List<AttachmentDto>> attachmentsAdapter;
    private final AtomicBoolean hasPendingContinuation = new AtomicBoolean();
    private final CompositeDisposable postPersistSyncs = new CompositeDisposable();
    /**
     * Session epoch that already consumed the once-per-session post-persist
     * re-trigger (issue #270); {@link Long#MIN_VALUE} before the first arm.
     */
    private final AtomicLong postPersistRetriggerEpoch = new AtomicLong(Long.MIN_VALUE);
    /** Post-persist re-triggers that passed the epoch guard and fired a sync flight. */
    @VisibleForTesting public final AtomicInteger postPersistSyncsFired = new AtomicInteger();
    /**
     * Test seam in the {@code onFlightJoined} style: runs inside the armed
     * post-persist flight before the epoch guard, the window where a session
     * boundary can land between the persist signal and the trigger.
     */
    @VisibleForTesting public volatile Runnable retriggerTestHookBeforeGuard = () -> {};
    /** Server time of the last successful sync, echoed back as {@code since} so edits/deletes/reactions delta-sync. */
    @Nullable
    private volatile String lastServerTime;
    private final Object flightLock = new Object();
    @Nullable private Completable inFlight;
    private long flightEpoch = Long.MIN_VALUE;
    private final SyncPageStore pageStore;
    @VisibleForTesting public Runnable onFlightJoined = () -> {};
    /** Shared with the repositories for deferred prunes, even when timing logs are disabled. */
    public final SyncDrainProbe drainProbe = new SyncDrainProbe();

    /** Test seam without E2EE; production wiring uses the injected constructor. */
    public SyncEngine(
            AppDatabase appDatabase,
            MessageApi messageApi,
            MessageDao messageDao,
            ConversationDao conversationDao,
            ReactionDao reactionDao,
            TokenStore tokenStore,
            Moshi moshi,
            TokenRefresher tokenRefresher,
            SessionOperationTracker operationTracker) {
        this(appDatabase, messageApi, messageDao, conversationDao, reactionDao, tokenStore,
                moshi, tokenRefresher, operationTracker, null);
    }

    @Inject
    public SyncEngine(
            AppDatabase appDatabase,
            MessageApi messageApi,
            MessageDao messageDao,
            ConversationDao conversationDao,
            ReactionDao reactionDao,
            TokenStore tokenStore,
            Moshi moshi,
            TokenRefresher tokenRefresher,
            SessionOperationTracker operationTracker,
            @Nullable E2eeSession e2eeSession) {
        this.e2eeSession = e2eeSession;
        this.appDatabase = appDatabase;
        this.messageApi = messageApi;
        this.messageDao = messageDao;
        this.conversationDao = conversationDao;
        this.reactionDao = reactionDao;
        this.tokenStore = tokenStore;
        this.moshi = moshi;
        this.tokenRefresher = tokenRefresher;
        this.operationTracker = operationTracker;
        this.attachmentsAdapter = moshi.adapter(Types.newParameterizedType(List.class, AttachmentDto.class));
        this.pageStore = new SyncPageStore(appDatabase, tokenRefresher, tokenStore, moshi,
                e2eeSession);
        this.pageStore.drainProbe = this.drainProbe;
    }

    /** Compatibility constructor for existing package-local sync tests. */
    @VisibleForTesting
    public SyncEngine(
            AppDatabase appDatabase,
            MessageApi messageApi,
            MessageDao messageDao,
            ConversationDao conversationDao,
            ReactionDao reactionDao,
            TokenStore tokenStore,
            Moshi moshi) {
        this(appDatabase, messageApi, messageDao, conversationDao, reactionDao, tokenStore, moshi,
                testTokenRefresher(tokenStore), new SessionOperationTracker(), null);
    }

    private static TokenRefresher testTokenRefresher(TokenStore tokenStore) {
        TokenRefresher refresher = new TokenRefresher(
                tokenStore, new SessionEvents(), () -> null);
        refresher.onSessionEstablished(1L);
        return refresher;
    }

    /** Whether the sync stopped at the hard page bound with deltas still pending on the server. */
    public boolean hasPendingContinuation() {
        return hasPendingContinuation.get();
    }

    /**
     * Gathers all conversation watermarks from Room, requests delta bundle from server,
     * and atomically ingests new, edited, deleted messages and reaction updates in a Room transaction.
     * Continues past the hard 20-page bound via bounded retries without stalling cursors or looping indefinitely.
     */
    public Completable sync() {
        return Completable.defer(() -> {
            long expectedEpoch = tokenRefresher.sessionEpoch();
            if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
                return Completable.complete();
            }
            synchronized (flightLock) {
                if (inFlight != null && flightEpoch == expectedEpoch) {
                    onFlightJoined.run();
                    return inFlight;
                }
                flightEpoch = expectedEpoch;
                AtomicReference<Completable> identity = new AtomicReference<>();
                Completable shared = operationTracker.track(Completable.defer(() -> syncAttempt(expectedEpoch))
                    .subscribeOn(Schedulers.io()))
                    .onErrorResumeNext(error -> error instanceof CancellationException
                            ? Completable.complete()
                            : Completable.error(error))
                    .doOnTerminate(() -> {
                        synchronized (flightLock) {
                            if (inFlight == identity.get()) inFlight = null;
                        }
                    }).cache();
                identity.set(shared);
                inFlight = shared;
                return shared;
            }
        });
    }

    /**
     * Once-per-session-epoch re-trigger of {@link #sync()} (issue #270): the
     * startup reconnect drain can read an empty {@code conversations}
     * watermark table before the first inbox page persist writes its rows,
     * closing at zero pages so an offline burst is never fetched, and no
     * other path re-triggers it. The first persist completion of a session
     * arms exactly one normal drain; every later page persist in the same
     * epoch is coalesced away, and a session that changed between the
     * persist signal and the armed flight suppresses the call.
     *
     * <p>The armed flight hops to the io scheduler — never inside a Room
     * transaction or on Room's executor, whose thread only pays one volatile
     * epoch read and one CAS here (issue #264) — and re-checks the session
     * in the {@code isSessionCurrent} style of every other trigger before
     * subscribing, so a stale session cannot fire it. A re-triggered drain
     * is a normal drain: the probe window opens with it and the reconcile's
     * prune deferral (issue #266) applies unchanged.
     */
    public void onInboxPagePersistCompleted() {
        long expectedEpoch = tokenRefresher.sessionEpoch();
        if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
            // A fenced-out or closing session neither fires nor consumes the
            // next session's one allowance.
            return;
        }
        while (true) {
            long consumed = postPersistRetriggerEpoch.get();
            if (consumed == expectedEpoch) {
                return; // this session epoch already armed its one re-trigger
            }
            if (postPersistRetriggerEpoch.compareAndSet(consumed, expectedEpoch)) {
                break;
            }
        }
        Schedulers.io().scheduleDirect(() -> {
            retriggerTestHookBeforeGuard.run();
            if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
                return; // the session changed between the persist and this trigger
            }
            postPersistSyncsFired.incrementAndGet();
            sync().onErrorComplete().subscribe(() -> { }, RxJavaPlugins::onError, postPersistSyncs);
        });
    }

    private Completable syncAttempt(long expectedEpoch) {
        if (appDatabase.syncCursorDao() == null) return legacySyncAttempt(0, expectedEpoch);
        return loadCursorState(expectedEpoch).flatMapCompletable(cursor -> {
            // A real Room14 database always supplies this DAO. Old package-local fixtures
            // without it continue to exercise the unchanged legacy lane.
            if (cursor.userId == null) return Completable.complete();
            return conversationDao.getAllWatermarks().flatMapCompletable(watermarks ->
                    Completable.create(emitter -> {
                        // Drain totals (issue #266 phase 0): wall clock of the whole
                        // consumer drain plus the engine's pending-continuation state.
                        // The flag stays open across the drain so the observer
                        // counters in the repositories can attribute emissions.
                        drainProbe.beginDrain();
                        long drainStart = drainProbe.recording() ? System.nanoTime() : 0L;
                        try {
                            boolean pending = new SyncV2Consumer(pageStore, tokenRefresher,
                                    this::fetchDeltaResponse, drainProbe)
                                    .sync(cursor.userId, expectedEpoch, watermarks);
                            if (!emitter.isDisposed()) {
                                tokenRefresher.runIfSessionCurrent(expectedEpoch,
                                        () -> hasPendingContinuation.set(pending));
                                emitter.onComplete();
                            }
                        } catch (Throwable failure) {
                            io.reactivex.rxjava3.exceptions.Exceptions.throwIfFatal(failure);
                            drainProbe.drainError(failure);
                            emitter.tryOnError(failure);
                        } finally {
                            drainProbe.endDrain(hasPendingContinuation.get(),
                                    drainStart == 0L ? 0L : System.nanoTime() - drainStart);
                        }
                    })
                    .onErrorResumeNext(error -> error instanceof SyncPageStore.LegacyRequired
                            ? Completable.fromAction(() -> pageStore.legacyFallback(
                                    cursor.userId, expectedEpoch, watermarks))
                                    .andThen(legacySyncAttempt(0, expectedEpoch))
                            : Completable.error(error)));
        });
    }

    @VisibleForTesting public void setSyncFaultPoints(Runnable beforeCommit, Runnable afterCommit) {
        pageStore.beforeCommit = beforeCommit;
        pageStore.afterCommit = afterCommit;
    }

    /**
     * Fetches the message behind a push pointer when the local delta drain could not
     * produce it, for example a brand-new conversation hydrated from the inbox whose
     * watermark already points at the new sequence. Applies the returned page through
     * the same lifecycle fence; retryable transport/server failures propagate so the
     * durable notification worker retries instead of dropping the alert.
     */
    public Single<Boolean> hydrateMessageForNotification(
            @NonNull String conversationId, long sequence) {
        if (conversationId == null || conversationId.isBlank() || sequence <= 0L) {
            return Single.just(false);
        }
        long expectedEpoch = tokenRefresher.sessionEpoch();
        return ApiResult.safeApiCall(messageApi.getMessages(
                        conversationId, null, Math.max(0L, sequence - 1L), 5))
                .flatMap(result -> {
                    if (result instanceof ApiResult.Success<?> success) {
                        MessagePageDto page = (MessagePageDto) success.getBody();
                        List<MessageDto> items = page == null ? List.of() : page.getItems();
                        if (items == null || items.isEmpty()) return Single.just(false);
                        // Inbox hydration already carries the server's unread count and
                        // lastMessageSeq. Only messages newer than the cached watermark
                        // are unread locally; otherwise applying history would double-count
                        // or resurrect an already-read conversation.
                        long cachedLastSeq = cachedLastSeq(conversationId);
                        Completable apply = Completable.complete();
                        for (MessageDto dto : items) {
                            if (dto == null) continue;
                            long dtoSeq = dto.getSeq() == null ? 0L : dto.getSeq();
                            boolean countUnread = dtoSeq > cachedLastSeq;
                            apply = apply.andThen(applyServerHistoryOrEvent(
                                    dto, conversationId, countUnread, false, expectedEpoch));
                        }
                        return apply.andThen(Single.just(true));
                    }
                    if (result instanceof ApiResult.HttpError<?> http) {
                        int status = http.getStatus();
                        if (status == 401 || status == 408 || status == 425
                                || status == 429 || status >= 500) {
                            return Single.error(new IOException("message hydration failed"));
                        }
                        return Single.just(false);
                    }
                    return Single.error(new IOException("message hydration network failure"));
                });
    }

    private long cachedLastSeq(@NonNull String conversationId) {
        try {
            ConversationEntity row = conversationDao.byIdSync(conversationId);
            return row == null ? 0L : row.getLastMessageSeq();
        } catch (RuntimeException unavailable) {
            return 0L;
        }
    }

    /** Lifecycle events share the same revision comparison, Room transaction and P01 write fence. */
    public Completable applyServerMessage(MessageDto dto, String conversation) {
        return applyServerMessage(dto, conversation, false);
    }

    public Completable applyServerMessage(MessageDto dto, String conversation, boolean countUnread) {
        return applyServerHistoryOrEvent(dto, conversation, countUnread, false);
    }

    public Completable applyServerMessage(MessageDto dto, String conversation, long expectedEpoch) {
        return applyServerHistoryOrEvent(dto, conversation, false, false, expectedEpoch);
    }

    public Completable applyServerHistoryOrEvent(MessageDto dto, String conversation, boolean countUnread,
            boolean historyReactions) {
        return applyServerHistoryOrEvent(dto, conversation, countUnread, historyReactions,
                tokenRefresher.sessionEpoch());
    }

    private Completable applyServerHistoryOrEvent(MessageDto dto, String conversation,
            boolean countUnread, boolean historyReactions, long epoch) {
        return loadCursorState(epoch).flatMapCompletable(cursor -> Completable.fromAction(() -> {
            if (cursor.userId != null && appDatabase.syncCursorDao() != null) {
                pageStore.lifecycle(cursor.userId, epoch, dto, conversation, countUnread, historyReactions);
            }
        }));
    }

    public Completable applyServerDelete(String id, String conversation, long version, long generation, Long at) {
        long epoch = tokenRefresher.sessionEpoch();
        return loadCursorState(epoch).flatMapCompletable(cursor -> Completable.fromAction(() -> {
            if (cursor.userId != null && appDatabase.syncCursorDao() != null) {
                pageStore.deleteLifecycle(cursor.userId, epoch, id, conversation, version, generation, at);
            }
        }));
    }

    private Completable legacySyncAttempt(int retryCount, long expectedEpoch) {
        if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
            return Completable.error(new CancellationException("Sync session changed"));
        }
        return loadCursorState(expectedEpoch).flatMapCompletable(cursor ->
                Single.zip(
                                messageDao.getAllMaxSeqs(),
                                conversationDao.getAllWatermarks(),
                                this::mergeWatermarks)
                        .flatMapCompletable(watermarks -> {
                            if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
                                return Completable.error(
                                        new CancellationException("Sync session changed"));
                            }
                            lastServerTime = cursor.serverTime;
                            if (watermarks.isEmpty()) {
                                hasPendingContinuation.set(false);
                                return Completable.complete();
                            }
                            List<SyncRequest.Watermark> reqWatermarks =
                                    new ArrayList<>(watermarks.size());
                            for (ConversationWatermark wm : watermarks) {
                                reqWatermarks.add(new SyncRequest.Watermark(
                                        wm.getConversationId(), wm.getMaxSeq()));
                            }
                            List<SyncRequest> requests = splitWatermarks(
                                    reqWatermarks, DELTA_LIMIT_PER_CONVERSATION, cursor.serverTime);
                            AtomicReference<String> earliestServerTime = new AtomicReference<>();
                            AtomicBoolean missingServerTime = new AtomicBoolean();
                            AtomicBoolean batchHasMore = new AtomicBoolean();
                            return Flowable.fromIterable(requests)
                                    .concatMapCompletable(request -> drainDeltaRequest(
                                            request, earliestServerTime, missingServerTime,
                                            batchHasMore, cursor.userId, expectedEpoch))
                                    .andThen(Completable.defer(() -> {
                                        String serverTime = earliestServerTime.get();
                                        Completable persist = (missingServerTime.get() || serverTime == null)
                                                ? Completable.complete()
                                                : persistServerTime(
                                                        cursor, serverTime, expectedEpoch);
                                        return persist.andThen(Completable.defer(() -> {
                                            if (batchHasMore.get()) {
                                                hasPendingContinuation.set(true);
                                                if (retryCount < MAX_BOUNDED_RETRIES) {
                                                    return legacySyncAttempt(retryCount + 1, expectedEpoch);
                                                }
                                            } else {
                                                hasPendingContinuation.set(false);
                                            }
                                            return Completable.complete();
                                        }));
                                    }));
                        }));
    }

    /**
     * Applies one watermark batch and follows every {@code hasMore} page up to
     * {@link #MAX_DRAIN_PAGES}. The caller persists what was drained per watermark
     * and advances the server-time cursor so work is never stalled.
     */
    private Completable drainDeltaRequest(
            SyncRequest request,
            AtomicReference<String> earliestServerTime,
            AtomicBoolean missingServerTime,
            AtomicBoolean batchHasMore,
            @Nullable String ownerUserId,
            long expectedEpoch) {
        return drainDeltaPage(
                request.getSince(),
                new ArrayList<>(request.getWatermarks()),
                0,
                earliestServerTime,
                missingServerTime,
                batchHasMore,
                ownerUserId,
                expectedEpoch);
    }

    private Completable drainDeltaPage(
            @Nullable String since,
            List<SyncRequest.Watermark> watermarks,
            int page,
            AtomicReference<String> earliestServerTime,
            AtomicBoolean missingServerTime,
            AtomicBoolean batchHasMore,
            @Nullable String ownerUserId,
            long expectedEpoch) {
        if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
            return Completable.error(new CancellationException("Sync session changed"));
        }
        if (watermarks.isEmpty()) {
            return Completable.complete();
        }
        if (page >= MAX_DRAIN_PAGES) {
            batchHasMore.set(true);
            return Completable.complete();
        }
        SyncRequest request = new SyncRequest(
                watermarks, DELTA_LIMIT_PER_CONVERSATION, since);
        return fetchDeltaResponse(request).flatMapCompletable(response -> {
            applyDeltaBundle(response, ownerUserId, expectedEpoch);
            if (response.getServerTime() == null) {
                missingServerTime.set(true);
            } else {
                keepEarliestServerTime(earliestServerTime, response.getServerTime());
            }
            DeltaContinuation continuation = nextDeltaWatermarks(watermarks, response);
            if (continuation.stalled()) {
                if (!canContinueByTimestamp(since, watermarks, response, continuation)) {
                    return Completable.error(new IOException("delta sync page made no progress"));
                }
                // Legacy edit and recall pages have no sequence or reaction
                // continuation key. Save their capped serverTime, then retry
                // the batch from that timestamp after other cursors drain.
                batchHasMore.set(true);
            }
            if (continuation.watermarks().isEmpty()) {
                return Completable.complete();
            }
            if (page + 1 >= MAX_DRAIN_PAGES) {
                batchHasMore.set(true);
                return Completable.complete();
            }
            return drainDeltaPage(since, continuation.watermarks(), page + 1,
                    earliestServerTime, missingServerTime, batchHasMore, ownerUserId, expectedEpoch);
        });
    }

    /** Continuation keys that advanced, plus whether another delta made no progress. */
    private record DeltaContinuation(List<SyncRequest.Watermark> watermarks, boolean stalled) {
    }

    private static DeltaContinuation nextDeltaWatermarks(
            List<SyncRequest.Watermark> requested, SyncResponse response) {
        Map<String, SyncRequest.Watermark> byId = new HashMap<>();
        for (SyncRequest.Watermark watermark : requested) {
            byId.put(watermark.getConversationId(), watermark);
        }
        List<SyncRequest.Watermark> next = new ArrayList<>();
        boolean stuck = false;
        for (SyncResponse.ConversationDeltaDto delta : response.getDeltas()) {
            String conversationId = delta.getConversationId();
            if (conversationId == null) continue;
            SyncRequest.Watermark current = byId.get(conversationId);
            if (current == null || !delta.isHasMore()) continue;

            long nextLastSeq = current.getLastSeq();
            for (MessageDto message : delta.getNewMessages()) {
                if (message.getSeq() != null) {
                    nextLastSeq = Math.max(nextLastSeq, message.getSeq());
                }
            }
            if (delta.getNewMessages().isEmpty()) {
                // No unread rows to advance past; the absolute maximum only
                // moves the watermark forward so a stuck server page is detected.
                nextLastSeq = Math.max(nextLastSeq, delta.getMaxSeq());
            }
            Long nextCursor = delta.getReactionCursor() != null
                    ? delta.getReactionCursor()
                    : current.getReactionCursor();
            if (nextLastSeq == current.getLastSeq()
                    && Objects.equals(nextCursor, current.getReactionCursor())) {
                stuck = true;
                continue;
            }
            next.add(new SyncRequest.Watermark(conversationId, nextLastSeq, nextCursor));
        }
        return new DeltaContinuation(next, stuck);
    }

    private static boolean canContinueByTimestamp(
            @Nullable String since,
            List<SyncRequest.Watermark> requested,
            SyncResponse response,
            DeltaContinuation continuation) {
        if (!continuation.stalled() || since == null || response.getServerTime() == null) {
            return false;
        }
        Instant sinceInstant = parseServerTime(since);
        Instant responseTime = parseServerTime(response.getServerTime());
        if (sinceInstant == null || responseTime == null || !responseTime.isAfter(sinceInstant)) {
            return false;
        }

        Map<String, SyncRequest.Watermark> byId = new HashMap<>();
        for (SyncRequest.Watermark watermark : requested) {
            byId.put(watermark.getConversationId(), watermark);
        }
        boolean hasTimestampOnlyStall = false;
        for (SyncResponse.ConversationDeltaDto delta : response.getDeltas()) {
            if (!delta.isHasMore() || delta.getConversationId() == null) continue;
            SyncRequest.Watermark current = byId.get(delta.getConversationId());
            if (current == null) continue;

            long nextLastSeq = current.getLastSeq();
            for (MessageDto message : delta.getNewMessages()) {
                if (message.getSeq() != null) {
                    nextLastSeq = Math.max(nextLastSeq, message.getSeq());
                }
            }
            if (delta.getNewMessages().isEmpty()) {
                nextLastSeq = Math.max(nextLastSeq, delta.getMaxSeq());
            }
            Long nextCursor = delta.getReactionCursor() != null
                    ? delta.getReactionCursor()
                    : current.getReactionCursor();
            boolean cursorAdvanced = nextLastSeq != current.getLastSeq()
                    || !Objects.equals(nextCursor, current.getReactionCursor());
            if (cursorAdvanced) continue;
            if (!delta.getNewMessages().isEmpty() || !delta.getReactionUpdates().isEmpty()
                    || (delta.getEditedMessages().isEmpty() && delta.getDeletedMessageIds().isEmpty())) {
                return false;
            }
            hasTimestampOnlyStall = true;
        }
        return hasTimestampOnlyStall;
    }

    private static void keepEarliestServerTime(AtomicReference<String> earliest, String candidate) {
        earliest.updateAndGet(current -> {
            if (current == null) return candidate;
            Instant currentInstant = parseServerTime(current);
            Instant candidateInstant = parseServerTime(candidate);
            if (currentInstant == null || candidateInstant == null) {
                // Opaque sync cursors advance on the last successful batch;
                // legacy edit/recall pages use ISO-8601 timestamps and keep the earliest.
                if (currentInstant == null && candidateInstant == null) {
                    return candidate;
                }
                if (currentInstant == null) return candidate;
                return current;
            }
            return candidateInstant.isBefore(currentInstant) ? candidate : current;
        });
    }

    @Nullable
    private static Instant parseServerTime(@Nullable String value) {
        if (value == null) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /**
     * Splits watermarks into requests the server evaluates whole: it reads at
     * most {@link #MAX_WATERMARKS_PER_REQUEST} watermarks per call and ignores
     * the rest, so larger sets must be asked in chunks.
     */
    public static List<SyncRequest> splitWatermarks(
            List<SyncRequest.Watermark> watermarks,
            int perConversationLimit,
            @Nullable String since) {
        List<SyncRequest> requests = new ArrayList<>(
                (watermarks.size() + MAX_WATERMARKS_PER_REQUEST - 1)
                        / MAX_WATERMARKS_PER_REQUEST);
        for (int start = 0; start < watermarks.size(); start += MAX_WATERMARKS_PER_REQUEST) {
            int end = Math.min(start + MAX_WATERMARKS_PER_REQUEST, watermarks.size());
            requests.add(new SyncRequest(
                    new ArrayList<>(watermarks.subList(start, end)),
                    perConversationLimit,
                    since));
        }
        return requests;
    }

    private Single<SyncResponse> fetchDeltaResponse(SyncRequest request) {
        return ApiResult.safeApiCall(messageApi.syncDeltas(request))
                .flatMap(apiResult -> {
                    if (apiResult instanceof ApiResult.Success<?> success) {
                        SyncResponse response = (SyncResponse) success.getBody();
                        if (response != null) {
                            return Single.just(response);
                        }
                    }
                    return Single.error(new IOException("sync delta batch failed"));
                });
    }

    private Single<SyncCursor> loadCursorState(long expectedEpoch) {
        if (!tokenRefresher.isSessionCurrent(expectedEpoch)) {
            return Single.error(new CancellationException("Sync session changed"));
        }
        return tokenStore.readTokens()
                .map(tokens -> Optional.ofNullable(
                        TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi)))
                .defaultIfEmpty(Optional.empty())
                .flatMap(userId -> {
                    if (userId.isEmpty()) {
                        return Single.just(new SyncCursor(null, null));
                    }
                    String value = userId.get();
                    return tokenStore.readSyncServerTime(value)
                            .map(serverTime -> new SyncCursor(value, serverTime))
                            .defaultIfEmpty(new SyncCursor(value, null));
                })
                .flatMap(cursor -> tokenRefresher.isSessionCurrent(expectedEpoch)
                        ? Single.just(cursor)
                        : Single.error(new CancellationException("Sync session changed")));
    }

    private Completable persistServerTime(
            SyncCursor cursor, @Nullable String serverTime, long expectedEpoch) {
        if (cursor.userId == null || serverTime == null) {
            return Completable.complete();
        }
        return Completable.fromAction(() -> {
            boolean persisted = tokenRefresher.runIfSessionCurrent(expectedEpoch, () ->
                    tokenStore.saveSyncServerTime(cursor.userId, serverTime)
                            .blockingAwait());
            if (!persisted) {
                throw new CancellationException("Sync session changed before cursor write");
            }
            lastServerTime = serverTime;
        });
    }

    private static final class SyncCursor {
        @Nullable private final String userId;
        @Nullable private final String serverTime;

        private SyncCursor(@Nullable String userId, @Nullable String serverTime) {
            this.userId = userId;
            this.serverTime = serverTime;
        }
    }

    private List<ConversationWatermark> mergeWatermarks(
            List<ConversationWatermark> msgWatermarks,
            List<ConversationWatermark> convWatermarks) {
        Map<String, Long> map = new HashMap<>();
        for (ConversationWatermark wm : msgWatermarks) {
            map.put(wm.getConversationId(), Math.max(map.getOrDefault(wm.getConversationId(), 0L), wm.getMaxSeq()));
        }
        for (ConversationWatermark wm : convWatermarks) {
            map.put(wm.getConversationId(), Math.max(map.getOrDefault(wm.getConversationId(), 0L), wm.getMaxSeq()));
        }
        List<ConversationWatermark> merged = new ArrayList<>(map.size());
        for (Map.Entry<String, Long> entry : map.entrySet()) {
            merged.add(new ConversationWatermark(entry.getKey(), entry.getValue()));
        }
        return merged;
    }

    private void applyDeltaBundle(
            SyncResponse response,
            @Nullable String ownerUserId,
            long expectedEpoch) {
        if (response == null || response.getDeltas().isEmpty()) {
            if (!tokenRefresher.runIfSessionCurrent(expectedEpoch, () -> { })) {
                throw new CancellationException("Sync session changed before Room transaction");
            }
            return;
        }

        final String myUserId = ownerUserId == null ? "" : ownerUserId;

        boolean applied = tokenRefresher.runIfSessionCurrent(expectedEpoch, () ->
                appDatabase.runInTransaction(() -> {
                    // Only synchronous *InTransaction statements inside the held
                    // writer transaction (issue #184): a queued Rx write parks this
                    // thread behind the executor it saturates during the fresh-install
                    // full drain, wedging every concurrent live write and render.
                    for (SyncResponse.ConversationDeltaDto delta : response.getDeltas()) {
                        String conversationId = delta.getConversationId();
                        if (conversationId == null) continue;

                        // 0. Apply the caller's own per-member preferences. The server
                        //    carries them on every delta so a change made on another
                        //    device reaches Room without a separate inbox fetch.
                        if (delta.getMuted() != null) {
                            boolean muted = Boolean.TRUE.equals(delta.getMuted());
                            Long mutedUntil = muted
                                    ? TimeAndJwt.isoToEpochMsOrNull(delta.getMutedUntil())
                                    : null;
                            conversationDao.updateMuteInTransaction(conversationId, muted, mutedUntil);
                        }
                        if (delta.getArchived() != null) {
                            conversationDao.updateArchivedInTransaction(
                                    conversationId, Boolean.TRUE.equals(delta.getArchived()));
                        }

                        // 1. Ingest new messages
                        if (!delta.getNewMessages().isEmpty()) {
                            List<MessageEntity> newEntities = new ArrayList<>();
                            List<String> reactionMsgIds = new ArrayList<>();
                            List<MessageReactionEntity> reactionEntities = new ArrayList<>();
                            int incoming = 0;

                            for (MessageDto dto : delta.getNewMessages()) {
                                MessageEntity entity = toEntity(dto, conversationId);
                                if (entity != null) {
                                    boolean isNew = messageDao.byIdInTransaction(entity.getId()) == null;
                                    newEntities.add(entity);
                                    if (isNew && entity.getDeletedAtEpochMs() == null
                                            && !myUserId.equals(entity.getSenderId())) {
                                        incoming++;
                                    }
                                    if (dto.getReactions() != null && !dto.getReactions().isEmpty()) {
                                        reactionMsgIds.add(entity.getId());
                                        for (ReactionSummaryDto summary : dto.getReactions()) {
                                            MessageReactionEntity rEntity = toReactionEntity(
                                                    summary, entity.getId(), conversationId, myUserId);
                                            if (rEntity != null) reactionEntities.add(rEntity);
                                        }
                                    }
                                }
                            }

                            if (!newEntities.isEmpty()) {
                                messageDao.upsertAllInTransaction(newEntities);
                                MessageEntity last = newEntities.get(newEntities.size() - 1);
                                conversationDao.updateLastMessageInTransaction(
                                        conversationId, last.getSeq(),
                                        last.getContent() != null ? last.getContent() : last.getType(),
                                        last.getSenderDisplayName() != null ? last.getSenderDisplayName() : "",
                                        last.getCreatedAt(), last.isEncrypted(), last.getType());
                            }
                            if (incoming > 0) {
                                conversationDao.incrementUnreadInTransaction(conversationId, incoming);
                            }
                            for (MessageEntity entity : newEntities) {
                                if (entity.getClientMessageId() == null
                                        || !myUserId.equals(entity.getSenderId())) {
                                    continue;
                                }
                                MessageEntity committed = messageDao.byIdInTransaction(entity.getId());
                                if (committed != null && myUserId.equals(committed.getSenderId())
                                        && conversationId.equals(committed.getConversationId())
                                        && (committed.getClientMessageId() == null
                                        || entity.getClientMessageId().equals(committed.getClientMessageId()))) {
                                    appDatabase.outboxDao().deleteInTransaction(
                                            entity.getClientMessageId(), myUserId);
                                }
                            }
                            if (!reactionMsgIds.isEmpty()) {
                                reactionDao.replaceForMessagesInTransaction(reactionMsgIds, reactionEntities);
                            }
                        }

                        // 2. Ingest edited messages. An edit cannot resurrect a
                        // tombstone and must respect the same row-replacement
                        // rules as the live STOMP path (MessageStateApplier).
                        if (!delta.getEditedMessages().isEmpty()) {
                            for (MessageDto dto : delta.getEditedMessages()) {
                                MessageEntity entity = toEntity(dto, conversationId);
                                if (entity != null) {
                                    MessageEntity existing = messageDao.byIdInTransaction(entity.getId());
                                    if (!MessageStateApplier.accepts(existing, entity)) continue;
                                    messageDao.updateInTransaction(entity);
                                    conversationDao.updateLastMessageContentInTransaction(
                                            conversationId, entity.getSeq(),
                                            entity.getContent() != null ? entity.getContent() : entity.getType());
                                }
                            }
                        }

                        // 3. Ingest deleted message IDs
                        if (!delta.getDeletedMessageIds().isEmpty()) {
                            for (String deletedId : delta.getDeletedMessageIds()) {
                                MessageEntity existing = messageDao.byIdInTransaction(deletedId);
                                if (existing != null && existing.getDeletedAtEpochMs() == null) {
                                    // asDeleted + withSyncVersion (the MessageStateApplier.delete
                                    // pattern) keeps the stored changeVersion/generation; the
                                    // constructor form zeroed them, letting any later versioned
                                    // apply replace the tombstone.
                                    MessageEntity tombstone = existing.asDeleted(System.currentTimeMillis())
                                            .withSyncVersion(existing.getChangeVersion(),
                                                    existing.getGeneration());
                                    messageDao.updateInTransaction(tombstone);
                                    reactionDao.deleteForMessageInTransaction(deletedId);
                                    messageDao.clearReplySnippetsInTransaction(deletedId);
                                    // Keep the inbox preview neutral when the deleted message was the
                                    // conversation's last one, as the live delete path already does.
                                    ConversationEntity row = conversationDao.byIdSync(existing.getConversationId());
                                    if (row != null && row.getLastMessageSeq() == existing.getSeq()) {
                                        conversationDao.markLastMessageDeletedInTransaction(existing.getConversationId());
                                    }
                                }
                            }
                        }

                        // 4. Ingest reaction updates. A full-refresh delta carries an
                        // empty partial page because the event log was purged; applying
                        // it would erase nothing but cannot repair local state either,
                        // so history reload remains the authoritative path.
                        if (!delta.isReactionsFullRefresh() && !delta.getReactionUpdates().isEmpty()) {
                            for (ReactionUpdateDto update : delta.getReactionUpdates()) {
                                String msgId = update.getMessageId();
                                if (msgId != null) {
                                    List<MessageReactionEntity> rEntities = new ArrayList<>();
                                    for (ReactionSummaryDto summary : update.getReactions()) {
                                        MessageReactionEntity rEntity = toReactionEntity(
                                                summary, msgId, conversationId, myUserId);
                                        if (rEntity != null) rEntities.add(rEntity);
                                    }
                                    reactionDao.replaceForMessageInTransaction(msgId, rEntities);
                                }
                            }
                        }

                        // 5. Apply caller-only member flags (pinned, pinnedAt) and the
                        //    conversation-scoped disappearing timer.
                        if (delta.getDisappearingSeconds() != null) {
                            conversationDao.updateDisappearingSecondsInTransaction(
                                    conversationId, delta.getDisappearingSeconds());
                        }
                        if (delta.getPinned() != null) {
                            boolean pinned = Boolean.TRUE.equals(delta.getPinned());
                            Long pinnedAt = delta.getPinnedAt() != null
                                    ? TimeAndJwt.isoToEpochMsOrNull(delta.getPinnedAt())
                                    : null;
                            conversationDao.updatePinInTransaction(conversationId, pinned, pinnedAt);
                        }

                        // 6. Peer receipt watermarks advance ONLY from the peer's own read/delivered
                        //    frames; a delta bundle says nothing about what the peer has read.
                    }
                    // A conversation omitted from this bundle is NOT authoritatively
                    // removed: the omission contract is unwritable from a single
                    // response (issue #288), and wiping on it destroyed live
                    // conversations (verify-285-final). Authoritative removal keeps
                    // its dedicated paths: self-leave, STOMP self-removal frames,
                    // and the inbox reconcile prune.
                }));
        if (!applied) {
            throw new CancellationException("Sync session changed before Room transaction");
        }
    }

    @Nullable
    private MessageEntity toEntity(MessageDto dto, @Nullable String fallbackConversationId) {
        String conversationId = dto.getConversationId() != null ? dto.getConversationId() : fallbackConversationId;
        if (conversationId == null) return null;
        boolean deleted = dto.getDeletedAt() != null && !dto.getDeletedAt().isBlank();
        String attachmentsJson = null;
        if (!deleted && dto.getAttachments() != null && !dto.getAttachments().isEmpty()) {
            try {
                attachmentsJson = attachmentsAdapter.toJson(dto.getAttachments());
            } catch (RuntimeException ignored) {
                attachmentsJson = null;
            }
        }
        E2eeMessageMapping.Resolved resolved = deleted
                ? new E2eeMessageMapping.Resolved("", false, false)
                : E2eeMessageMapping.resolve(dto, conversationId, null, e2eeSession);
        boolean replyToEncrypted = E2eeMessageMapping.replyTargetEncrypted(dto.getReplyTo());
        return new MessageEntity(
                dto.getId(),
                conversationId,
                dto.getSeq() == null ? 0L : dto.getSeq(),
                Optional.ofNullable(dto.getResolvedSenderId()).orElse(""),
                dto.getResolvedSenderName(),
                dto.getResolvedType(),
                deleted ? "" : resolved.content(),
                dto.getClientMessageId(),
                dto.getResolvedReplyToId(),
                dto.getReplyTo() == null ? null : dto.getReplyTo().getResolvedSenderName(),
                dto.getReplyTo() == null || replyToEncrypted ? null : dto.getReplyTo().getResolvedSnippet(),
                TimeAndJwt.isoToEpochMs(dto.getCreatedAt()),
                attachmentsJson,
                TimeAndJwt.isoToEpochMsOrNull(dto.getEditedAt()),
                  TimeAndJwt.isoToEpochMsOrNull(dto.getDeletedAt()),
                  deleted ? "[]" : MessageMentionCodec.encode(dto.getMentions()),
                  !deleted && dto.isMentionAll(),
                  dto.getChangeVersion() == null ? 0L : dto.getChangeVersion(),
                  dto.getGeneration() == null ? 0L : dto.getGeneration(),
                  resolved.encrypted(), resolved.decryptFailed(), replyToEncrypted,
                  TimeAndJwt.isoToEpochMsOrNull(dto.getExpiresAt())
        );
    }

    @Nullable
    private MessageReactionEntity toReactionEntity(
            ReactionSummaryDto summary, String messageId, String conversationId, @Nullable String myId) {
        String emoji = summary.getEmoji();
        if (emoji == null || emoji.isBlank()) return null;
        Integer count = summary.getCount();
        Boolean reactedByMe = summary.getReactedByMe();
        if (reactedByMe == null) reactedByMe = summary.getByMe();
        if (reactedByMe == null) reactedByMe = myId != null && summary.getUserIds().contains(myId);
        return new MessageReactionEntity(
                messageId,
                conversationId,
                emoji,
                Math.max(0, count == null ? summary.getUserIds().size() : count),
                Boolean.TRUE.equals(reactedByMe)
        );
    }
}
