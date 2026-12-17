package com.nexachat.data;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.crypto.E2eeCrypto;
import com.nexachat.core.crypto.E2eeMessageMapping;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.crypto.KeysetTrustStore;
import com.nexachat.core.database.ConversationDao;
import com.nexachat.core.database.ConversationEntity;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.MessageDao;
import com.nexachat.core.database.MessageEntity;
import com.nexachat.core.database.MessageReactionEntity;
import com.nexachat.core.database.OutboxDao;
import com.nexachat.core.database.OutboxEntity;
import com.nexachat.core.database.OutboxState;
import com.nexachat.core.database.OfflineOutboxDao;
import com.nexachat.core.database.OfflineOutboxEntity;
import com.nexachat.core.database.PinDao;
import com.nexachat.core.database.PinnedMessageEntity;
import com.nexachat.core.database.ReactionDao;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.E2eeApi;
import com.nexachat.core.network.MessageApi;
import com.nexachat.core.network.NetworkMonitor;
import com.nexachat.core.network.SessionEvents;
import com.nexachat.core.network.SessionBoundRequest;
import com.nexachat.core.network.TokenRefresher;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.ConversationE2eeDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto;
import com.nexachat.core.network.dto.EditMessageRequest;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.network.dto.PinRequest;
import com.nexachat.core.network.dto.ReactionRequest;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.nexachat.core.network.dto.ReadRequest;
import com.nexachat.core.network.dto.SendMessageRequest;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.exceptions.Exceptions;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.core.common.Unit;
import okhttp3.ResponseBody;
import retrofit2.Call;

/**
 * The message pipeline: {@code send()} writes an outbox row as SENDING, sends
 * over STOMP, and acknowledges by {@code clientMessageId}; the REST fallback
 * follows the same acknowledgement path. Rejections become FAILED rows, while
 * rate limits and transport failures retain SENDING for a later retry.
 *
 * <p>Room is the only render source. Realtime events are written through and
 * deduplicated by message id and {@code clientMessageId}, so an event is never
 * rendered independently of Room. This ordering is required for reconnect
 * resync and for deduplicating REST and realtime acknowledgements.
 *
 * <p>Database and network work runs on {@link Schedulers#io()}. Public
 * operations return cold Rx types so callers own and can cancel each request.
 * The repository owns its long-lived event collectors and releases them from
 * {@link #dispose()}.
 */
@Singleton
public final class MessageRepository {
    /** Maximum buffered typing, read-receipt, and interaction events per subscriber. */
    public static final int EVENT_BUFFER = 32;
    /** Backward history page budget; approximately 600 messages at the default page size. */
    public static final int MAX_JUMP_PAGES = 20;
    /** Lookahead above a cited sequence so anchored jumps land with surrounding context. */
    static final long JUMP_ANCHOR_LOOKAHEAD = MessageApi.DEFAULT_PAGE_SIZE / 2L;
    /** Minimum query length accepted by the server search endpoint. */
    public static final int MIN_SEARCH_CHARS = 2;
    /** Maximum result count accepted by the server search endpoint. */
    public static final int MAX_SEARCH_LIMIT = 50;
    public static final String ERROR_MESSAGE_NOT_FOUND = "MESSAGE_NOT_FOUND";
    public static final String ERROR_MESSAGE_DELETED = "MESSAGE_DELETED";
    public static final String ERROR_NOT_MESSAGE_AUTHOR = "NOT_MESSAGE_AUTHOR";
    public static final String ERROR_VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String ERROR_NOT_ADMIN = "NOT_ADMIN";
    public static final String ERROR_RATE_LIMITED = "RATE_LIMITED";
    public static final String ERROR_NOT_MEMBER = "NOT_MEMBER";
    public static final String ERROR_CONVERSATION_NOT_FOUND = "CONVERSATION_NOT_FOUND";
    /** Server send-validation codes for the E2EE flow; see docs/e2ee.md. */
    public static final String ERROR_E2EE_REQUIRED = "E2EE_REQUIRED";
    public static final String ERROR_E2EE_NOT_ENABLED = "E2EE_NOT_ENABLED";
    public static final String ERROR_E2EE_STALE_DEVICES = "E2EE_STALE_DEVICES";
    public static final String ERROR_E2EE_MEDIA_UNSUPPORTED = "E2EE_MEDIA_UNSUPPORTED";
    /** Raised locally when a verified keyset no longer matches; a terminal pause, never retried. */
    public static final String ERROR_E2EE_KEYSET_CHANGED = "E2EE_KEYSET_CHANGED";
    /** Raised locally when a trusted conversation would send plaintext; a terminal pause. */
    public static final String ERROR_E2EE_DOWNGRADE_BLOCKED = "E2EE_DOWNGRADE_BLOCKED";
    /** Raised locally when the roster cannot be parsed into a direct transcript; a terminal pause. */
    public static final String ERROR_E2EE_KEYSET_INVALID = "E2EE_KEYSET_INVALID";
    /** Episode stamp for a terminal refusal that left no trust record to stamp. */
    private static final long NO_RECORD_EPISODE = -1L;
    public static final String ERROR_INTERNAL = "INTERNAL_ERROR";
    public static final long RATE_LIMIT_RETRY_DELAY_MS = 10_000L;
    private static final long REALTIME_SEND_ACK_TIMEOUT_MS = 10_000L;
    private static final String STAGED_ATTACHMENT_REJECTION = "uploadRejection";
    /** Envelope keys that may wrap the id list returned by {@code GET /pins}. */
    private static final List<String> PIN_LIST_KEYS =
            List.of("items", "pins", "messageIds", "pinnedMessageIds");

    private final MessageApi messageApi;
    private final MessageDao messageDao;
    private final ConversationDao conversationDao;
    private final OutboxDao outboxDao;
    private final ReactionDao reactionDao;
    private final PinDao pinDao;
    private final AppDatabase appDatabase;
    private final OfflineOutboxDao offlineOutboxDao;
    private final OfflineActionApi offlineActionApi;
    @Nullable private final OfflineOutboxScheduler offlineOutboxScheduler;
    private final RealtimeSession session;
    private final TokenStore tokenStore;
    private final SessionEvents sessionEvents;
    @Nullable private final EphemeralStateRouter ephemeralRouter;
    @Nullable private final E2eeSession e2eeSession;
    @Nullable private final KeysetTrustStore keysetTrustStore;
    private final SessionOperationTracker operationTracker;
    private final Moshi moshi;
    private final JsonAdapter<List<AttachmentDto>> attachmentsAdapter;
    /** Reads loose JSON as maps, lists, and scalar values for the pin endpoint. */
    private final JsonAdapter<Object> anyAdapter;
    /** Reads embedded {@code message} objects inside GET /pins entries. */
    private final JsonAdapter<MessageDto> messageAdapter;
    private final Scheduler timerScheduler;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    /** Conversation currently visible; its incoming messages must not bump unread count. */
    private final AtomicReference<String> activeConversation = new AtomicReference<>();
    /** Conversations the server proved the caller no longer belongs to. */
    private final java.util.Set<String> removedConversations = ConcurrentHashMap.newKeySet();
    /** Server-confirmed read watermark per conversation, used to deduplicate POST /read. */
    private final ConcurrentHashMap<String, Long> lastMarkedRead = new ConcurrentHashMap<>();
    /** A delete broadcast racing an optimistic DELETE must win over its rollback. */
    private final java.util.Set<String> pendingDeleteIds = ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> confirmedDeleteIds = ConcurrentHashMap.newKeySet();
    /** Coalesces RATE_LIMITED responses into one delayed outbox flush. */
    private final Object rateLimitRetryLock = new Object();
    /**
     * Terminal-pause episodes already surfaced on {@link #interactionEvents},
     * keyed by owner:conversation. The value pairs the refusal code with its
     * episode stamp — the trust record's update stamp, or {@link
     * #NO_RECORD_EPISODE} for a refusal that left no record — so one episode
     * notifies once no matter how many queued rows pause on it. A new stamp
     * (re-verification then a fresh change) or a cleared marker (a successful
     * encrypted send — or a fresh keyset check — proved the roster usable
     * again) notifies anew.
     */
    private final ConcurrentHashMap<String, String> keysetPauseNotified = new ConcurrentHashMap<>();
    private final AtomicLong lastOutboxCreatedAt = new AtomicLong();
    private final OutboxWriteQueue outboxWrites = new OutboxWriteQueue();
    private final ConcurrentHashMap<OutboxDispatchKey, CompletableSubject> outboxDispatches =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<OutboxDispatchKey, RealtimeOutboxSend> realtimeOutboxSends =
            new ConcurrentHashMap<>();

    private record OutboxDispatchKey(String ownerUserId, String clientMessageId) { }
    private record RealtimeOutboxSend(long createdAt, CompletableSubject finished) { }
    private final Map<String, AttachmentSendTicket> attachmentTickets = new ConcurrentHashMap<>();
    private final FlowableProcessor<TypingEvent> typingEvents = PublishProcessor.<TypingEvent>create().toSerialized();
    private final FlowableProcessor<ReadEvent> readEvents = PublishProcessor.<ReadEvent>create().toSerialized();
    /** Emits whether the most recent REST response reached the server. */
    private final FlowableProcessor<Boolean> restReachabilityEvents =
            BehaviorProcessor.<Boolean>create().toSerialized();
    /** Permanent reaction and pin failures surfaced after the queued state rolls back. */
    private final FlowableProcessor<ApiError> interactionEvents = PublishProcessor.<ApiError>create().toSerialized();
    private final FlowableProcessor<SendValidationFailure> sendValidationFailures =
            PublishProcessor.<SendValidationFailure>create().toSerialized();

    public record SendValidationFailure(String conversationId, String clientMessageId) { }
    private final FlowableProcessor<UploadProgress> uploadProgressEvents =
            PublishProcessor.<UploadProgress>create().toSerialized();

    public record UploadProgress(String clientMessageId, float progress) { }
    @Nullable private volatile Disposable rateLimitRetry;
    @Nullable private volatile TokenUser tokenToUser;
    @Nullable private final SyncEngine syncEngine;
    @Nullable private final AttachmentRepository attachmentRepository;
    @Nullable private final E2eeApi mediaEligibilityApi;
    @Nullable private final TokenRefresher tokenRefresher;

    @Inject
    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, SyncEngine syncEngine, Moshi moshi, AppDatabase appDatabase,
            OfflineOutboxDao offlineOutboxDao, OfflineActionApi offlineActionApi,
            OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker, NetworkMonitor networkMonitor,
            EphemeralStateRouter ephemeralRouter, E2eeSession e2eeSession,
            KeysetTrustStore keysetTrustStore, AttachmentRepository attachmentRepository,
            E2eeApi mediaEligibilityApi, TokenRefresher tokenRefresher) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, Schedulers.computation(),
                appDatabase, offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                operationTracker, networkMonitor, ephemeralRouter, syncEngine, e2eeSession,
                keysetTrustStore, attachmentRepository, mediaEligibilityApi, tokenRefresher);
    }

    /** Package constructor lets deterministic Rx tests control the rate-limit clock. */
    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler,
                null, null, null, null, new SessionOperationTracker(), null);
    }

    /** Test constructor for the reconnect pipeline's engine and account-session boundary. */
    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, SyncEngine syncEngine, Moshi moshi,
            Scheduler timerScheduler, SessionOperationTracker operationTracker) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler,
                null, null, null, null, operationTracker, null, null, syncEngine);
    }

    /** Local persistence test constructor with the production timer default. */
    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, AppDatabase appDatabase,
            OfflineOutboxDao offlineOutboxDao, OfflineActionApi offlineActionApi,
            @Nullable OfflineOutboxScheduler offlineOutboxScheduler) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, Schedulers.computation(), appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                new SessionOperationTracker(), null);
    }

    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler, appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                new SessionOperationTracker(), null);
    }

    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler, appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler, operationTracker, null);
    }

    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker, @Nullable NetworkMonitor networkMonitor) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler, appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                operationTracker, networkMonitor, null);
    }

    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker, @Nullable NetworkMonitor networkMonitor,
            @Nullable EphemeralStateRouter ephemeralRouter) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler, appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                operationTracker, networkMonitor, ephemeralRouter, null);
    }

    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker, @Nullable NetworkMonitor networkMonitor,
            @Nullable EphemeralStateRouter ephemeralRouter, @Nullable SyncEngine syncEngine) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler, appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                operationTracker, networkMonitor, ephemeralRouter, syncEngine, null, null);
    }

    MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker, @Nullable NetworkMonitor networkMonitor,
            @Nullable EphemeralStateRouter ephemeralRouter, @Nullable SyncEngine syncEngine,
            @Nullable E2eeSession e2eeSession, @Nullable KeysetTrustStore keysetTrustStore) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler, appDatabase,
                offlineOutboxDao, offlineActionApi, offlineOutboxScheduler,
                operationTracker, networkMonitor, ephemeralRouter, syncEngine, e2eeSession,
                keysetTrustStore, null, null, null);
    }

    private MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler,
            AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi, @Nullable OfflineOutboxScheduler offlineOutboxScheduler,
            SessionOperationTracker operationTracker, @Nullable NetworkMonitor networkMonitor,
            @Nullable EphemeralStateRouter ephemeralRouter, @Nullable SyncEngine syncEngine,
            @Nullable E2eeSession e2eeSession, @Nullable KeysetTrustStore keysetTrustStore,
            @Nullable AttachmentRepository attachmentRepository, @Nullable E2eeApi mediaEligibilityApi,
            @Nullable TokenRefresher tokenRefresher) {
        this.attachmentRepository = attachmentRepository;
        this.mediaEligibilityApi = mediaEligibilityApi;
        this.tokenRefresher = tokenRefresher;
        this.e2eeSession = e2eeSession;
        this.keysetTrustStore = keysetTrustStore;
        this.messageApi = messageApi;
        this.messageDao = messageDao;
        this.conversationDao = conversationDao;
        this.outboxDao = outboxDao;
        this.reactionDao = reactionDao;
        this.pinDao = pinDao;
        this.appDatabase = appDatabase;
        this.offlineOutboxDao = offlineOutboxDao;
        this.offlineActionApi = offlineActionApi;
        this.offlineOutboxScheduler = offlineOutboxScheduler;
        this.session = session;
        this.tokenStore = tokenStore;
        this.sessionEvents = sessionEvents;
        this.ephemeralRouter = ephemeralRouter;
        this.operationTracker = operationTracker;
        this.syncEngine = syncEngine;
        this.moshi = moshi;
        this.timerScheduler = timerScheduler;
        this.attachmentsAdapter = moshi.adapter(Types.newParameterizedType(List.class, AttachmentDto.class));
        this.anyAdapter = moshi.adapter(Object.class);
        this.messageAdapter = moshi.adapter(MessageDto.class);
        if (networkMonitor != null) {
            collectInBackground(networkMonitor.getIsOnline()
                    .filter(online -> !online)
                    .concatMapCompletable(ignored -> Completable.fromAction(
                            () -> restReachabilityEvents.onNext(false))));
        }
        collectInBackground(session.getEvents().concatMapCompletable(event ->
                operationTracker.track(routeSessionEvent(event))
                        .onErrorComplete(this::reportPumpError)));
        if (ephemeralRouter != null) {
            collectInBackground(ephemeralRouter.typingEvents().concatMapCompletable(event ->
                    Completable.fromAction(() -> typingEvents.onNext(event))));
        }
        collectInBackground(session.getResyncRequests().concatMapCompletable(ignored ->
                operationTracker.track(resyncOnReconnect())
                        .onErrorComplete(this::reportPumpError)));
        collectInBackground(sessionEvents.getEvents()
                .filter(event -> event instanceof SessionEvents.Event.LoggedOut
                        || event instanceof SessionEvents.Event.SessionAvailable)
                .concatMapCompletable(event -> Completable.fromAction(() -> {
                    resetSessionState();
                    if (event instanceof SessionEvents.Event.SessionAvailable
                            && offlineOutboxScheduler != null) {
                        offlineOutboxScheduler.schedule();
                    }
                })));
    }

    public Flowable<TypingEvent> getTypingEvents() {
        return typingEvents.onBackpressureBuffer(EVENT_BUFFER, () -> {},
                io.reactivex.rxjava3.core.BackpressureOverflowStrategy.DROP_OLDEST);
    }

    public Flowable<ReadEvent> getReadEvents() {
        return readEvents.onBackpressureBuffer(EVENT_BUFFER, () -> {},
                io.reactivex.rxjava3.core.BackpressureOverflowStrategy.DROP_OLDEST);
    }

    public Flowable<ApiError> getInteractionEvents() {
        return interactionEvents.onBackpressureBuffer(EVENT_BUFFER, () -> {},
                io.reactivex.rxjava3.core.BackpressureOverflowStrategy.DROP_OLDEST);
    }

    public Flowable<SendValidationFailure> getSendValidationFailures() {
        return sendValidationFailures.onBackpressureBuffer(EVENT_BUFFER, () -> {},
                io.reactivex.rxjava3.core.BackpressureOverflowStrategy.DROP_OLDEST);
    }

    public Flowable<UploadProgress> uploadProgressFlow() {
        return uploadProgressEvents.onBackpressureLatest();
    }

    public Flowable<Boolean> getRestReachability() {
        return restReachabilityEvents.onBackpressureLatest();
    }

    /**
     * Room messages plus pending outbox rows. Sent rows sort by sequence and
     * pending rows trail in FIFO order so retries return to the bottom.
     */
    public Flowable<List<ChatMessage>> messagesFlow(String conversationId) {
        return currentUserId().toFlowable().switchIfEmpty(Flowable.empty())
                .switchMap(ownerUserId -> Flowable.combineLatest(
                        Flowable.combineLatest(messageDao.messagesForConversation(conversationId),
                                outboxDao.pendingOrdered(ownerUserId),
                                reactionDao.reactionsForConversation(conversationId),
                                (messages, pending, reactions) -> new MessageSnapshot(
                                        messages, pending, reactions, ownerUserId)),
                tokenStore.observeLocallyHiddenMessageIds(),
                // Re-evaluates message expiry while the conversation is open; the
                // server sweep is the authority, this only retires stale bubbles.
                Flowable.interval(30, java.util.concurrent.TimeUnit.SECONDS,
                        Schedulers.computation()).startWithItem(0L),
                (snapshot, hiddenIds, expiryTick) -> snapshot.withHiddenIds(hiddenIds)))
                .concatMapSingle(snapshot -> Single.fromCallable(() -> {
                    Map<String, List<ReactionChip>> chips = new java.util.HashMap<>();
                    for (MessageReactionEntity reaction : snapshot.reactions) {
                        chips.computeIfAbsent(reaction.getMessageId(), ignored -> new ArrayList<>())
                                .add(toChip(reaction));
                    }
                    List<ChatMessage> result = new ArrayList<>(snapshot.messages.size() + snapshot.pending.size());
                    java.util.Set<String> storedClientIds = new java.util.HashSet<>();
                    for (MessageEntity message : snapshot.messages) {
                        if (message.getClientMessageId() != null) {
                            storedClientIds.add(message.getClientMessageId());
                        }
                        if (snapshot.hiddenIds.contains(message.getId())) continue;
                        result.add(toChatMessage(message, snapshot.ownerUserId,
                                chips.getOrDefault(message.getId(), Collections.emptyList())));
                    }
                    snapshot.pending.stream()
                            .filter(item -> conversationId.equals(item.getConversationId()))
                            .filter(item -> !storedClientIds.contains(item.getClientMessageId()))
                            .map(this::toChatMessage).forEach(result::add);
                    return result;
                }))
                // Drain observer counter (issue #266 phase 0): counting only,
                // emission semantics untouched; no-op unless the SyncDrain
                // logcat gate is enabled.
                .doOnNext(messages -> {
                    if (syncEngine != null) syncEngine.drainProbe.onMessagesEmission();
                })
                .subscribeOn(Schedulers.io());
    }

    /** Shared drain probe of the attached sync engine; null when no engine is wired. */
    @Nullable
    SyncDrainProbe drainProbe() {
        SyncEngine engine = this.syncEngine;
        return engine == null ? null : engine.drainProbe;
    }

    /**
     * Forwards a completed inbox page persist to the sync engine (issue
     * #270): a startup sync may have drained zero pages because that
     * persist had not landed yet, and no other path re-triggers it. The
     * engine coalesces to one epoch-guarded drain per session epoch; no-op
     * when no engine is wired.
     */
    void onInboxPagePersistCompleted() {
        SyncEngine engine = this.syncEngine;
        if (engine != null) engine.onInboxPagePersistCompleted();
    }

    /**
     * Pinned messages for the banner, newest pin first. Messages outside local
     * history still appear as id-only stubs so the banner count matches server state.
     */
    public Flowable<List<ChatMessage>> pinsFlow(String conversationId) {
        return Flowable.combineLatest(
                Flowable.combineLatest(pinDao.pinnedFor(conversationId),
                        messageDao.messagesForConversation(conversationId), PinSnapshot::new),
                tokenStore.observeLocallyHiddenMessageIds(),
                // Re-evaluate pinned expiry while the banner is open. Without this
                // tick an expired pinned preview kept its plaintext until an
                // unrelated pin/history emission arrived.
                pinExpiryTicks(),
                (snapshot, hiddenIds, tick) -> snapshot.withHiddenIds(hiddenIds))
                .concatMapSingle(snapshot -> currentUserId().map(Optional::of)
                        .defaultIfEmpty(Optional.empty()).map(myId -> {
                    Map<String, MessageEntity> byId = new java.util.HashMap<>();
                    for (MessageEntity message : snapshot.messages) byId.put(message.getId(), message);
                    List<ChatMessage> result = new ArrayList<>(snapshot.pins.size());
                    for (PinnedMessageEntity pin : snapshot.pins) {
                        if (snapshot.hiddenIds.contains(pin.getMessageId())) continue;
                        MessageEntity stored = byId.get(pin.getMessageId());
                        result.add(stored == null ? pinStub(pin) : toChatMessage(stored, myId.orElse(null),
                                Collections.emptyList()));
                    }
                    return result;
                })).subscribeOn(Schedulers.io());
    }

    /** Expiry re-evaluation source for the pinned banner; replaced in tests. */
    Flowable<Long> pinExpiryTicks() {
        return Flowable.interval(30, java.util.concurrent.TimeUnit.SECONDS,
                Schedulers.computation()).startWithItem(0L);
    }

    /**
     * Marks the conversation visible, watches its topic, marks stored history
     * read, and starts the outbox. History paging remains separate so callers
     * can observe the returned {@code hasMore} value.
     */
    public Completable openConversation(String conversationId) {
        return operationTracker.track(cleanupJumpIslandFloor(conversationId)
                .andThen(Completable.fromAction(() -> {
                    activeConversation.set(conversationId);
                    session.ensureConnected();
                    session.watchConversation(conversationId);
                }))
                .andThen(resyncForward(conversationId))
                .andThen(messageDao.maxSeq(conversationId).flatMapCompletable(seq -> sendRead(conversationId, seq)))
                .andThen(flushOutbox())
                .andThen(refreshPins(conversationId).ignoreElement())
                .subscribeOn(Schedulers.io()));
    }

    public void closeConversation(String conversationId) {
        if (Objects.equals(activeConversation.get(), conversationId)) activeConversation.set(null);
        session.unwatchConversation(conversationId);
    }

    /** In-memory read watermark used before a chat marks messages read; for UI anchoring only. */
    public long peekLocalReadSeq(@NonNull String conversationId) {
        Long seq = lastMarkedRead.get(conversationId);
        return seq == null ? 0L : seq;
    }

    /**
     * Seeds the local read watermark from inbox or delta payloads without
     * sending a read receipt. Values only move forward.
     */
    public void adoptInboxReadSeq(@NonNull String conversationId, long lastReadSeq) {
        if (lastReadSeq <= 0L) {
            return;
        }
        lastMarkedRead.merge(conversationId, lastReadSeq, Math::max);
    }

    void adoptInboxReadSeqFromCache(@NonNull String conversationId, long lastReadSeq) {
        adoptInboxReadSeq(conversationId, lastReadSeq);
    }

    /** Hides a message on this signed-in device without changing server history. */
    public Completable hideMessageForMe(String messageId) {
        return operationTracker.track(
                tokenStore.hideMessageForMe(messageId).subscribeOn(Schedulers.io()));
    }

    public Single<Result<MessagePageDto>> refreshHistory(String conversationId) {
        return refreshHistory(conversationId, null);
    }

    /** Fetches one history page and writes it through to Room. */
    public Single<Result<MessagePageDto>> refreshHistory(String conversationId, @Nullable Long beforeSeq) {
        return refreshHistory(conversationId, beforeSeq, MessageApi.DEFAULT_PAGE_SIZE);
    }

    /** Fetches one history page with an explicit page limit and writes it through to Room. */
    public Single<Result<MessagePageDto>> refreshHistory(
            String conversationId, @Nullable Long beforeSeq, int limit) {
        return operationTracker.track(call(messageApi.getMessages(
                conversationId, beforeSeq, null, limit))
                .flatMap(result -> {
                    if (result instanceof Result.Success<?> success) {
                        MessagePageDto page = (MessagePageDto) success.getValue();
                        return storeHistoryItems(conversationId, page.getItems())
                                .andThen(Single.just(result));
                    }
                    return Single.just(result);
                }).subscribeOn(Schedulers.io()));
    }

    public Single<MessageJump> loadUntilLoaded(String conversationId, String messageId) {
        return loadUntilLoaded(conversationId, messageId, MAX_JUMP_PAGES);
    }

    /**
     * Pages backward until the target is stored so a quote or pin can scroll
     * outside the currently loaded window. Each page uses the regular
     * write-through path and is bounded by {@code maxPages}.
     */
    public Single<MessageJump> loadUntilLoaded(String conversationId, String messageId, int maxPages) {
        return operationTracker.track(messageDao.exists(messageId).flatMap(found -> {
            if (found) return Single.just(MessageJump.Found);
            return messageDao.minSeq(conversationId).flatMap(min -> {
                if (min > 0L) return loadOlderPages(conversationId, messageId, maxPages);
                return refreshHistory(conversationId).flatMap(first -> {
                    if (first instanceof Result.Failure<?> failure) {
                        return Single.just(new MessageJump.Failed(failure.getError()));
                    }
                    return messageDao.exists(messageId).flatMap(nowFound -> nowFound
                            ? Single.just(MessageJump.Found)
                            : loadOlderPages(conversationId, messageId, maxPages));
                });
            });
        }).subscribeOn(Schedulers.io()));
    }

    /**
     * Loads history around a known sequence number (e.g. an Ask citation).
     * Within {@code maxPages * MAX_PAGE_SIZE} of the local tail, pages backward
     * contiguously with 100-item pages so Room history stays gap-free; beyond that
     * horizon, fetches directly around {@code targetSeq} while recording the
     * contiguous tail floor so the isolated window is cleaned on conversation reopen.
     */
    public Single<MessageJump> loadUntilLoaded(
            String conversationId, String messageId, @Nullable Long targetSeq, int maxPages) {
        if (targetSeq == null || targetSeq <= 0L) {
            return loadUntilLoaded(conversationId, messageId, maxPages);
        }
        return operationTracker.track(messageDao.exists(messageId).flatMap(found -> {
            if (found) return Single.just(MessageJump.Found);
            return messageDao.minSeq(conversationId).flatMap(min -> {
                if (min > 0L) {
                    return loadTargetedBySeq(conversationId, messageId, targetSeq, min, maxPages);
                }
                return refreshHistory(conversationId).flatMap(first -> {
                    if (first instanceof Result.Failure<?> failure) {
                        return Single.just(new MessageJump.Failed(failure.getError()));
                    }
                    return messageDao.exists(messageId).flatMap(nowFound -> {
                        if (nowFound) return Single.just(MessageJump.Found);
                        return messageDao.minSeq(conversationId).flatMap(nextMin -> nextMin > 0L
                                ? loadTargetedBySeq(conversationId, messageId, targetSeq, nextMin, maxPages)
                                : Single.just(MessageJump.NotFound));
                    });
                });
            });
        }).subscribeOn(Schedulers.io()));
    }

    private Single<MessageJump> loadTargetedBySeq(
            String conversationId, String messageId, long targetSeq, long minSeq, int maxPages) {
        if (targetSeq >= minSeq) {
            return fetchAnchoredAtSeq(conversationId, messageId, targetSeq, 0L);
        }
        long contiguousHorizon = (long) Math.max(1, maxPages) * MessageApi.MAX_PAGE_SIZE;
        if (minSeq - targetSeq <= contiguousHorizon) {
            return loadOlderPages(
                    conversationId, messageId, targetSeq, Math.max(1, maxPages), MessageApi.MAX_PAGE_SIZE);
        }
        return fetchAnchoredAtSeq(conversationId, messageId, targetSeq, minSeq);
    }

    private Single<MessageJump> fetchAnchoredAtSeq(
            String conversationId, String messageId, long targetSeq, long floorIfOlder) {
        long anchorBeforeSeq = targetSeq > Long.MAX_VALUE - JUMP_ANCHOR_LOOKAHEAD
                ? Long.MAX_VALUE
                : targetSeq + JUMP_ANCHOR_LOOKAHEAD;
        return fetchAndPersistAnchoredPage(conversationId, messageId, targetSeq, anchorBeforeSeq, floorIfOlder, true);
    }

    private Single<MessageJump> fetchAndPersistAnchoredPage(
            String conversationId,
            String messageId,
            long targetSeq,
            long beforeSeq,
            long floorIfOlder,
            boolean allowExactRetry) {
        return call(messageApi.getMessages(conversationId, beforeSeq, null, MessageApi.DEFAULT_PAGE_SIZE))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        return Single.just(new MessageJump.Failed(failure.getError()));
                    }
                    MessagePageDto page = (MessagePageDto) ((Result.Success<?>) result).getValue();
                    List<MessageDto> items = page.getItems() == null ? Collections.emptyList() : page.getItems();
                    Completable recordFloor = shouldRecordJumpFloor(floorIfOlder, items)
                            ? recordHistoryJumpFloorIfAbsent(conversationId, floorIfOlder)
                            : Completable.complete();
                    return recordFloor
                            .andThen(storeHistoryItems(conversationId, items))
                            .andThen(messageDao.exists(messageId))
                            .flatMap(found -> {
                                if (found) return Single.just(MessageJump.Found);
                                if (allowExactRetry && page.getHasMore() && !items.isEmpty()
                                        && lowestSeqInPage(items) > targetSeq && beforeSeq > targetSeq + 1L) {
                                    return fetchAndPersistAnchoredPage(
                                            conversationId, messageId, targetSeq, targetSeq + 1L, floorIfOlder, false);
                                }
                                return Single.just(MessageJump.NotFound);
                            });
                });
    }

    private static boolean shouldRecordJumpFloor(long floorIfOlder, List<MessageDto> items) {
        return floorIfOlder > 0L && lowestSeqInPage(items) < floorIfOlder;
    }

    private static long lowestSeqInPage(List<MessageDto> items) {
        long lowest = Long.MAX_VALUE;
        for (MessageDto dto : items) {
            if (dto != null && dto.getSeq() != null && dto.getSeq() < lowest) {
                lowest = dto.getSeq();
            }
        }
        return lowest;
    }

    private Completable recordHistoryJumpFloorIfAbsent(String conversationId, long floorSeq) {
        Completable write = tokenStore == null ? null : tokenStore.recordHistoryJumpFloorIfAbsent(conversationId, floorSeq);
        return write == null ? Completable.complete() : write;
    }

    private Completable cleanupJumpIslandFloor(String conversationId) {
        Single<Long> consume = tokenStore == null ? null : tokenStore.consumeHistoryJumpFloor(conversationId);
        if (consume == null) {
            return Completable.complete();
        }
        return consume.flatMapCompletable(floor -> {
            if (floor == null || floor <= 0L) {
                return Completable.complete();
            }
            Completable delete = messageDao.deleteBelowSeq(conversationId, floor);
            return delete == null ? Completable.complete() : delete;
        });
    }

    private Single<MessageJump> loadOlderPages(String conversationId, String messageId, int pagesLeft) {
        return loadOlderPages(conversationId, messageId, null, pagesLeft, MessageApi.DEFAULT_PAGE_SIZE);
    }

    private Single<MessageJump> loadOlderPages(
            String conversationId, String messageId, @Nullable Long stopAtSeq, int pagesLeft, int limit) {
        if (pagesLeft <= 0) return Single.just(MessageJump.NotFound);
        return messageDao.minSeq(conversationId).flatMap(oldest -> {
            if (oldest <= 0L || (stopAtSeq != null && oldest <= stopAtSeq)) {
                return Single.just(MessageJump.NotFound);
            }
            return refreshHistory(conversationId, oldest, limit).flatMap(pageResult -> {
                if (pageResult instanceof Result.Failure<?> failure) {
                    return Single.just(new MessageJump.Failed(failure.getError()));
                }
                MessagePageDto page = (MessagePageDto) ((Result.Success<?>) pageResult).getValue();
                return messageDao.exists(messageId).flatMap(found -> {
                    if (found) return Single.just(MessageJump.Found);
                    if (!page.getHasMore()) return Single.just(MessageJump.NotFound);
                    return loadOlderPages(conversationId, messageId, stopAtSeq, pagesLeft - 1, limit);
                });
            });
        });
    }

    /**
     * Shared write-through for history and reconnect resync. Message rows
     * upsert by id. Reaction summaries replace stored rows only when the DTO
     * actually contains the field; absent ({@code null}) summaries preserve
     * local reaction state.
     */
    private Completable storeHistoryItems(String conversationId, List<MessageDto> items) {
        List<MessageEntity> deletedEntities = new ArrayList<>();
        Completable writes = Flowable.fromIterable(items).concatMapCompletable(dto -> {
            if (syncEngine != null) return syncEngine.applyServerHistoryOrEvent(dto, conversationId, false, true);
            if (hasSyncVersion(dto)) return Completable.complete();
            MessageEntity entity = toEntity(dto, conversationId);
            if (entity == null) return Completable.complete();
            return messageDao.byId(entity.getId()).map(Optional::of).defaultIfEmpty(Optional.empty())
                    .flatMapCompletable(existingOpt -> {
                        Completable write = Completable.complete();
                        if (existingOpt.isEmpty()) {
                            write = messageDao.upsert(entity);
                        } else {
                            MessageEntity existing = existingOpt.get();
                            if (existing.getGeneration() > 0) return Completable.complete();
                            if (existing.getDeletedAtEpochMs() == null && entity.getDeletedAtEpochMs() != null) {
                                write = messageDao.update(copyMessage(existing, "", null,
                                        existing.getEditedAtEpochMs(), entity.getDeletedAtEpochMs(),
                                        existing.getReplyToSnippet()));
                            } else if (existing.getDeletedAtEpochMs() == null
                                    && (!Objects.equals(existing.getContent(), entity.getContent())
                                    || !Objects.equals(existing.getEditedAtEpochMs(), entity.getEditedAtEpochMs()))) {
                                write = messageDao.update(copyMessage(existing, entity.getContent(),
                                        existing.getAttachmentsJson(), entity.getEditedAtEpochMs() != null
                                                ? entity.getEditedAtEpochMs() : existing.getEditedAtEpochMs(),
                                        existing.getDeletedAtEpochMs(), existing.getReplyToSnippet()));
                            }
                        }
                        if (entity.getDeletedAtEpochMs() != null) {
                            deletedEntities.add(entity);
                                    write = write.andThen(conversationDao.byId(entity.getConversationId())
                                    .flatMapCompletable(row -> Objects.equals(row.getLastMessageSeq(), entity.getSeq())
                                            ? conversationDao.markLastMessageDeleted(entity.getConversationId())
                                            : Completable.complete()));
                        }
                        return write;
                    });
        });
        Completable cleanup = Flowable.fromIterable(deletedEntities).concatMapCompletable(entity ->
                reactionDao.deleteForMessage(entity.getId())
                        .andThen(pinDao.delete(entity.getConversationId(), entity.getId()))
                        .andThen(messageDao.clearReplySnippets(entity.getId())));
        return writes.andThen(cleanup).andThen(currentUserId().map(Optional::of)
                .defaultIfEmpty(Optional.empty()).flatMapCompletable(myIdOpt -> {
                    List<String> owners = new ArrayList<>();
                    List<MessageReactionEntity> rows = new ArrayList<>();
                    Completable collect = Flowable.fromIterable(items).concatMapMaybe(dto -> {
                        if (hasSyncVersion(dto)) return Maybe.empty();
                        if (dto.getDeletedAt() != null && !dto.getDeletedAt().isBlank()) return Maybe.empty();
                        List<ReactionSummaryDto> summaries = dto.getReactions();
                        if (summaries == null) return Maybe.empty();
                        return messageDao.byId(dto.getId()).filter(row -> row.getDeletedAtEpochMs() == null && row.getGeneration() == 0)
                                .map(row -> new HistoryReactions(dto, row));
                    }).doOnNext(entry -> {
                        owners.add(entry.dto.getId());
                        String resolvedConversationId = entry.dto.getConversationId() != null
                                ? entry.dto.getConversationId() : conversationId;
                        for (ReactionSummaryDto summary : entry.dto.getReactions()) {
                            MessageReactionEntity reaction = toReactionEntity(summary, entry.dto.getId(),
                                    resolvedConversationId, myIdOpt.orElse(null));
                            if (reaction != null) rows.add(reaction);
                        }
                    }).ignoreElements();
                    return collect.andThen(Completable.defer(() -> reactionDao.replaceForMessages(owners, rows)));
                }));
    }

    /**
     * Edits an own TEXT message optimistically, then PATCHes the server. On
     * failure, restores the exact old row only if no newer server write landed.
     * Blank and identical content are no-ops and never reach the network.
     */
    public Single<Result<Unit>> editMessage(String conversationId, String messageId, String newContent) {
        return editMessage(conversationId, messageId, newContent, null, null);
    }

    public Single<Result<Unit>> editMessage(String conversationId, String messageId,
            String newContent, @Nullable List<MessageMention> mentions,
            @Nullable Boolean mentionAll) {
        String trimmed = newContent.trim();
        if (trimmed.isEmpty()) return Single.just(Result.failure(new ApiError.Unknown(ERROR_VALIDATION_FAILED)));
        AtomicReference<MessageEntity> optimisticRef = new AtomicReference<>();
        AtomicReference<MessageEntity> beforeRef = new AtomicReference<>();
        return operationTracker.track(messageDao.byId(messageId).map(Optional::of)
                .defaultIfEmpty(Optional.empty()).<Result<Unit>>flatMap(beforeOpt -> {
            if (beforeOpt.isEmpty()) return Single.just(Result.failure(new ApiError.Unknown(ERROR_MESSAGE_NOT_FOUND)));
            MessageEntity before = beforeOpt.get();
            beforeRef.set(before);
            return isMine(before.getSenderId()).<Result<Unit>>flatMap(mine -> {
                if (!mine) return Single.just(Result.failure(new ApiError.Unknown(ERROR_NOT_MESSAGE_AUTHOR)));
                if (!MessageDto.TYPE_TEXT.equals(before.getType())) {
                    return Single.just(Result.failure(new ApiError.Unknown(ERROR_VALIDATION_FAILED)));
                }
                if (before.getDeletedAtEpochMs() != null) {
                    return Single.just(Result.failure(new ApiError.Unknown(ERROR_MESSAGE_DELETED)));
                }
                String nextMentionsJson = mentions == null
                        ? before.getMentionsJson() : MessageMentionCodec.encode(mentions);
                boolean nextMentionAll = mentionAll == null ? before.isMentionAll() : mentionAll;
                if (Objects.equals(before.getContent(), trimmed)
                        && Objects.equals(before.getMentionsJson(), nextMentionsJson)
                        && before.isMentionAll() == nextMentionAll) {
                    return Single.just(new Result.Success<>(Unit.INSTANCE));
                }
                MessageEntity optimistic = copyMessage(before, trimmed, before.getAttachmentsJson(),
                        System.currentTimeMillis(), before.getDeletedAtEpochMs(), before.getReplyToSnippet(),
                        nextMentionsJson, nextMentionAll);
                optimisticRef.set(optimistic);
                return messageDao.update(optimistic).andThen(call(messageApi.editMessage(conversationId,
                                messageId, new EditMessageRequest(trimmed, mentions, mentionAll))))
                        .<Result<Unit>>flatMap(result -> {
                            if (result instanceof Result.Success<?> success) {
                                MessageDto dto = (MessageDto) success.getValue();
                                MessageEntity server = toEntity(dto, conversationId);
                                if (server == null || server.getDeletedAtEpochMs() != null) {
                                    return Single.just(new Result.Success<>(Unit.INSTANCE));
                                }
                                MessageEntity authoritative = copyMessage(server, server.getContent(),
                                        server.getAttachmentsJson(), server.getEditedAtEpochMs() != null
                                                ? server.getEditedAtEpochMs() : optimistic.getEditedAtEpochMs(),
                                        server.getDeletedAtEpochMs(), server.getReplyToSnippet(),
                                        server.getMentionsJson(), server.isMentionAll());
                                return messageDao.byId(messageId).map(Optional::of).defaultIfEmpty(Optional.empty())
                                        .<Result<Unit>>flatMap(current -> {
                                            if (current.isEmpty() || !sameMessage(current.get(), optimistic)) {
                                                return Single.just(new Result.Success<>(Unit.INSTANCE));
                                            }
                                            return messageDao.update(authoritative)
                                                    .andThen(refreshLastMessagePreview(authoritative))
                                                    .andThen(Single.just(new Result.Success<>(Unit.INSTANCE)));
                                        });
                            }
                            return rollbackEdit(messageId, before, optimistic)
                                    .andThen(Single.just(Result.cast(result)));
                        });
            });
        }).onErrorResumeNext(error -> {
            MessageEntity optimistic = optimisticRef.get();
            MessageEntity before = beforeRef.get();
            Completable rollback = optimistic != null && before != null
                    ? rollbackEdit(messageId, before, optimistic) : Completable.complete();
            return rollback.andThen(Single.error(error));
        }).doOnDispose(() -> {
            MessageEntity optimistic = optimisticRef.get();
            MessageEntity before = beforeRef.get();
            if (optimistic != null && before != null) scheduleDetached(rollbackEdit(messageId, before, optimistic));
        }).subscribeOn(Schedulers.io()));
    }

    private Completable rollbackEdit(String messageId, MessageEntity before, MessageEntity optimistic) {
        return messageDao.byId(messageId).flatMapCompletable(current -> sameMessage(current, optimistic)
                ? messageDao.update(before) : Completable.complete());
    }

    /**
     * Requests server-authorized deletion for everyone. The optimistic tombstone clears content,
     * attachments, reactions, and pins; a failed request restores the prior
     * state only if no newer update replaced it. The server checks author or
     * current group-admin permission. A concurrent delete event wins.
     */
    public Single<Result<Unit>> deleteMessage(String conversationId, String messageId) {
        return operationTracker.track(Single.defer(() -> {
            if (!pendingDeleteIds.add(messageId)) return Single.just(new Result.Success<>(Unit.INSTANCE));
            confirmedDeleteIds.remove(messageId);
            AtomicReference<DeleteRollback> rollbackRef = new AtomicReference<>();
            Single<Result<Unit>> operation = messageDao.byId(messageId).map(Optional::of)
                .defaultIfEmpty(Optional.empty()).flatMap(beforeOpt -> {
                    if (beforeOpt.isEmpty()) return Single.just(Result.failure(new ApiError.Unknown(ERROR_MESSAGE_NOT_FOUND)));
                    MessageEntity before = beforeOpt.get();
                    if (before.getDeletedAtEpochMs() != null) {
                        return Single.just(new Result.Success<>(Unit.INSTANCE));
                    }
                    return reactionDao.forMessage(messageId).flatMap(reactions ->
                            pinDao.find(conversationId, messageId).map(Optional::of)
                                    .defaultIfEmpty(Optional.empty()).flatMap(pinOpt ->
                                            isLastMessage(before).flatMap(wasLast -> {
                                                MessageEntity optimistic = copyMessage(before, "", null,
                                                        before.getEditedAtEpochMs(), System.currentTimeMillis(),
                                                        before.getReplyToSnippet());
                                                DeleteRollback state = new DeleteRollback(before, optimistic,
                                                        reactions, pinOpt.orElse(null), wasLast);
                                                rollbackRef.set(state);
                                                Completable prepare = messageDao.update(optimistic)
                                                        .andThen(reactionDao.deleteForMessage(messageId))
                                                        .andThen(pinDao.delete(conversationId, messageId));
                                                if (wasLast) prepare = prepare.andThen(
                                                        conversationDao.markLastMessageDeleted(conversationId));
                                                return prepare.andThen(call(messageApi.deleteMessage(conversationId, messageId)))
                                                        .flatMap(result -> {
                                                            if (result instanceof Result.Success<?>) {
                                                                return messageDao.clearReplySnippets(messageId)
                                                                        .andThen(Single.just(new Result.Success<>(Unit.INSTANCE)));
                                                            }
                                                            return (confirmedDeleteIds.contains(messageId)
                                                                    ? Completable.complete()
                                                                    : rollbackDeleteIfUnchanged(conversationId, state))
                                                                    .andThen(Single.just(Result.cast(result)));
                                                        });
                                            })));
                });
        return operation.onErrorResumeNext(error -> {
                    DeleteRollback state = rollbackRef.get();
                    Completable rollback = state != null && !confirmedDeleteIds.contains(messageId)
                            ? rollbackDeleteIfUnchanged(conversationId, state) : Completable.complete();
                    return rollback.andThen(Single.error(error));
                }).doOnDispose(() -> {
                    DeleteRollback state = rollbackRef.get();
                    if (state == null) {
                        pendingDeleteIds.remove(messageId);
                        confirmedDeleteIds.remove(messageId);
                    } else {
                        Completable cleanup = Completable.defer(() -> confirmedDeleteIds.contains(messageId)
                                        ? Completable.complete() : rollbackDeleteIfUnchanged(conversationId, state))
                                .doFinally(() -> {
                                    pendingDeleteIds.remove(messageId);
                                    confirmedDeleteIds.remove(messageId);
                                });
                        scheduleDetached(cleanup);
                    }
                })
                .doOnSuccess(ignored -> clearDeleteState(messageId))
                .doOnError(ignored -> clearDeleteState(messageId))
                .subscribeOn(Schedulers.io());
        }));
    }

    private void clearDeleteState(String messageId) {
        pendingDeleteIds.remove(messageId);
        confirmedDeleteIds.remove(messageId);
    }

    private Completable rollbackDeleteIfUnchanged(String conversationId, DeleteRollback state) {
        return messageDao.byId(state.before.getId()).flatMapCompletable(current -> {
            if (!sameMessage(current, state.optimistic)) return Completable.complete();
            Completable restore = messageDao.update(state.before)
                    .andThen(reactionDao.forMessage(state.before.getId()).flatMapCompletable(existing ->
                            existing.isEmpty() ? reactionDao.upsertAll(state.reactions) : Completable.complete()));
            if (state.pin != null) {
                restore = restore.andThen(pinDao.find(conversationId, state.before.getId()).isEmpty()
                        .flatMapCompletable(absent -> absent ? pinDao.upsert(state.pin) : Completable.complete()));
            }
            if (!state.wasLast) return restore;
            return restore.andThen(conversationDao.byId(conversationId).map(Optional::of)
                    .defaultIfEmpty(Optional.empty()).flatMapCompletable(conversation -> {
                        if (conversation.isPresent()
                                && Objects.equals(conversation.get().getLastMessageSeq(), state.before.getSeq())
                                && conversation.get().getLastMessageDeleted()) {
                            return conversationDao.updateLastMessageContent(conversationId,
                                    state.before.getSeq(), state.before.getContent() != null
                                            ? state.before.getContent() : state.before.getType());
                        }
                        return Completable.complete();
                    }));
        });
    }

    public Single<Result<MessageSearchResult>> searchMessages(String conversationId, String query) {
        return searchMessages(conversationId, query, null, MessageApi.DEFAULT_SEARCH_LIMIT);
    }

    /**
     * Searches one conversation on the server and writes results through Room
     * so a selected hit is available to {@link #loadUntilLoaded} immediately.
     */
    public Single<Result<MessageSearchResult>> searchMessages(String conversationId, String query,
            @Nullable Long beforeSeq) {
        return searchMessages(conversationId, query, beforeSeq, MessageApi.DEFAULT_SEARCH_LIMIT);
    }

    public Single<Result<MessageSearchResult>> searchMessages(String conversationId, String query,
            @Nullable Long beforeSeq, int limit) {
        String trimmed = query.trim();
        if (trimmed.length() < MIN_SEARCH_CHARS) {
            return Single.just(new Result.Success<>(new MessageSearchResult(Collections.emptyList(), false, null)));
        }
        return operationTracker.track(call(messageApi.searchMessages(conversationId, trimmed,
                        Math.max(1, Math.min(limit, MAX_SEARCH_LIMIT)), beforeSeq))
                .<Result<MessageSearchResult>>flatMap(result -> {
                    if (!(result instanceof Result.Success<?> success)) return Single.just(Result.cast(result));
                    MessagePageDto page = (MessagePageDto) success.getValue();
                    return storeHistoryItems(conversationId, page.getItems())
                            .andThen(tokenStore.observeLocallyHiddenMessageIds()
                                    .first(Collections.emptySet()))
                            .flatMap(hiddenIds -> currentUserId().map(Optional::of)
                                    .defaultIfEmpty(Optional.empty())
                                    .toFlowable()
                                    .firstOrError()
                                    .<Result<MessageSearchResult>>map(myIdOpt -> {
                                List<ChatMessage> items = new ArrayList<>();
                                for (MessageDto dto : page.getItems()) {
                                    MessageEntity entity = toEntity(dto, conversationId);
                                    if (entity == null || hiddenIds.contains(entity.getId())) continue;
                                    List<ReactionChip> chips = new ArrayList<>();
                                    if (dto.getReactions() != null) {
                                        for (ReactionSummaryDto summary : dto.getReactions()) {
                                            MessageReactionEntity reaction = toReactionEntity(summary,
                                                    entity.getId(), conversationId, myIdOpt.orElse(null));
                                            if (reaction != null) chips.add(toChip(reaction));
                                        }
                                    }
                                    items.add(toChatMessage(entity, myIdOpt.orElse(null), chips));
                                }
                                return new Result.Success<>(new MessageSearchResult(items,
                                        page.getHasMore(), page.getNextBeforeSeq()));
                            }));
                }).subscribeOn(Schedulers.io()));
    }

    /** True when {@code row} is the inbox preview used by edit and delete. */
    private Single<Boolean> isLastMessage(MessageEntity row) {
        return conversationDao.byId(row.getConversationId()).map(conversation ->
                Objects.equals(conversation.getLastMessageSeq(), row.getSeq())).defaultIfEmpty(false);
    }

    /** Rewrites the inbox snippet after an edit, guarded by the same sequence. */
    private Completable refreshLastMessagePreview(MessageEntity row) {
        return isLastMessage(row).flatMapCompletable(last -> last
                ? conversationDao.updateLastMessageContent(row.getConversationId(), row.getSeq(),
                        row.getContent() != null ? row.getContent() : row.getType())
                : Completable.complete());
    }

    /**
     * Adds a SENDING outbox row immediately; delivery resolves asynchronously.
     * Media type and attachments are persisted on the outbox so retries after
     * restart reconstruct the same attachment ids and pending bubble.
     */
    public Completable send(String conversationId, String content) {
        return send(conversationId, content, null, MessageDto.TYPE_TEXT, Collections.emptyList());
    }

    public Completable send(String conversationId, String content, @Nullable String replyToId) {
        return send(conversationId, content, replyToId, MessageDto.TYPE_TEXT, Collections.emptyList());
    }

    public Completable send(String conversationId, String content, @Nullable String replyToId,
            String type, List<AttachmentDto> attachments) {
        return send(conversationId, content, replyToId, type, attachments, List.of(), false);
    }

    /**
     * The outbox row is durable; only the immediate delivery attempt failed.
     * Callers must keep the composer text out of the box: a later resend would
     * mint a second client message id for the same words.
     */
    public static final class QueuedForDeliveryException extends RuntimeException {
        public QueuedForDeliveryException(@NonNull Throwable cause) {
            super(cause);
        }
    }

    public Completable send(String conversationId, String content, @Nullable String replyToId,
            String type, List<AttachmentDto> attachments, List<MessageMention> mentions,
            boolean mentionAll) {
        if (removedConversations.contains(conversationId)) {
            return operationTracker.trackCancellable(Completable.fromAction(this::emitNotMember)
                    .andThen(Completable.error(
                            new IllegalStateException("Not a member of this conversation"))));
        }
        return operationTracker.trackCancellable(Completable.defer(() -> {
            AtomicReference<OutboxEntity> accepted = new AtomicReference<>();
            SessionBoundRequest bound = tokenRefresher == null
                    ? null : new SessionBoundRequest(tokenRefresher.sessionEpoch());
            Completable write = ownerOf(bound)
                .switchIfEmpty(Maybe.error(new IllegalStateException("No active account")))
                .flatMapCompletable(ownerUserId -> nextOutboxCreatedAt(ownerUserId)
                        .flatMapCompletable(createdAt -> {
                            String attachmentsJson = "";
                            if (!attachments.isEmpty()) {
                                try { attachmentsJson = attachmentsAdapter.toJson(attachments); }
                                catch (RuntimeException ignored) { attachmentsJson = ""; }
                            }
                            OutboxEntity entry = new OutboxEntity(UUID.randomUUID().toString(),
                                    conversationId, type, content, replyToId, OutboxState.SENDING,
                                    createdAt, attachmentsJson, MessageMentionCodec.encode(mentions),
                                    mentionAll, ownerUserId);
                            Completable save = bound == null ? outboxDao.insert(entry)
                                    : Completable.fromAction(() -> {
                                        if (!tokenRefresher.runIfSessionCurrent(bound.epoch(),
                                                () -> outboxDao.insertNew(entry))) {
                                            throw new CancellationException("Account changed");
                                        }
                                    });
                            return save.andThen(Completable.fromAction(() -> {
                                accepted.set(entry);
                                if (offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
                            }));
                        })).subscribeOn(Schedulers.io());
            return outboxWrites.enqueue(conversationId, write)
                    .andThen(Completable.defer(() -> currentUserId().flatMapCompletable(current ->
                            dispatchWhenReady(accepted.get(), current, false))
                            .onErrorResumeNext(error -> accepted.get() == null
                                    ? Completable.error(error)
                                    : Completable.error(new QueuedForDeliveryException(error)))));
        }));
    }

    /** Accepts a selected file only after its encrypted copy and outbox row are durable. */
    public Completable queueAttachment(String conversationId, Uri uri, @Nullable Long durationMs,
            @Nullable String replyToId, AttachmentSendTicket ticket) {
        return operationTracker.track(Completable.defer(() -> {
            if (attachmentRepository == null) {
                return Completable.error(new IllegalStateException("Attachment staging unavailable"));
            }
            String id = ticket.id();
            attachmentTickets.put(id, ticket);
            SessionBoundRequest bound = new SessionBoundRequest(tokenRefresher.sessionEpoch());
            Completable write = ownerOf(bound)
                    .switchIfEmpty(Maybe.error(new CancellationException("No active account")))
                    .flatMapCompletable(owner ->
                            nextOutboxCreatedAt(owner).flatMapCompletable(createdAt ->
                                    attachmentRepository.stageUpload(uri, owner, id, metadata -> {
                                        String name = metadata.getDisplayName() == null
                                                ? "attachment" : metadata.getDisplayName();
                                        String mime = attachmentRepository.resolveMime(metadata.getMimeType(), null);
                                        Long resolvedDuration = durationMs != null ? durationMs : metadata.getDurationMs();
                                        String payload = anyAdapter.toJson(Map.of(
                                                "mime", mime,
                                                "durationMs", resolvedDuration == null ? -1 : resolvedDuration));
                                        OutboxEntity row = new OutboxEntity(id, conversationId,
                                                metadata.getType(), name, replyToId, OutboxState.WAITING_UPLOAD,
                                                createdAt, payload, "[]", false, owner);
                                        acceptStagedAttachment(row, bound, ticket);
                                    }, fraction -> uploadProgressEvents.onNext(
                                            new UploadProgress(id, Math.max(0f, Math.min(1f, fraction)))))))
                    .subscribeOn(Schedulers.io());
            return outboxWrites.enqueue(conversationId, write);
        }));
    }

    private void acceptStagedAttachment(OutboxEntity row, SessionBoundRequest bound,
            AttachmentSendTicket ticket) {
        boolean accepted = tokenRefresher.runIfSessionCurrent(bound.epoch(), () -> {
            if (removedConversations.contains(row.getConversationId())) {
                throw new CancellationException("Conversation membership ended");
            }
            ticket.accept(row.getOwnerUserId(), () -> outboxDao.insertNew(row));
        });
        if (!accepted) throw new CancellationException("Account changed");
        // Schedule even if the picker UI has gone away.
        offlineOutboxScheduler.schedule();
    }

    public void finishAttachmentStaging(AttachmentSendTicket ticket) {
        if (!ticket.isCancelled()) attachmentTickets.remove(ticket.id(), ticket);
    }

    public Single<Boolean> cancelAttachmentStaging(AttachmentSendTicket ticket) {
        if (!ticket.cancel()) return Single.just(false);
        SingleSubject<Boolean> result = SingleSubject.create();
        Completable.fromAction(() -> {
            String owner = ticket.owner();
            if (owner != null) {
                outboxDao.deleteInTransaction(ticket.id(), owner);
                discardStagedUpload(owner, ticket.id());
                offlineOutboxScheduler.schedule();
            }
            attachmentTickets.remove(ticket.id(), ticket);
        }).subscribeOn(Schedulers.io()).subscribe(() -> result.onSuccess(true), result::onError);
        return result.hide();
    }

    private Maybe<String> ownerOf(@Nullable SessionBoundRequest bound) {
        return bound == null ? currentUserId() : tokenStore.readTokensForSession(bound.epoch())
                .flatMap(tokens -> Maybe.fromCallable(() -> TimeAndJwt.userIdFromJwt(
                        tokens.getAccessToken(), moshi)));
    }

    private Single<SessionBoundRequest> boundSession(String owner) {
        return tokenStore.readSessionSnapshot().flatMapMaybe(snapshot ->
                        tokenStore.readTokensForSession(snapshot.getEpoch())
                                .filter(tokens -> owner.equals(TimeAndJwt.userIdFromJwt(
                                        tokens.getAccessToken(), moshi)))
                                .map(tokens -> new SessionBoundRequest(snapshot.getEpoch())))
                .switchIfEmpty(Single.error(new CancellationException("Account changed")));
    }

    /** Stable FIFO key despite same-millisecond sends or a wall-clock setback. */
    private Single<Long> nextOutboxCreatedAt(String ownerUserId) {
        return outboxDao.pendingOrdered(ownerUserId).first(Collections.emptyList()).map(rows -> {
            long persistedMax = 0L;
            for (OutboxEntity row : rows) persistedMax = Math.max(persistedMax, row.getCreatedAt());
            long now = System.currentTimeMillis();
            final long prior = lastOutboxCreatedAt.get();
            long next = Math.max(now, Math.max(persistedMax + 1L, prior + 1L));
            while (true) {
                long observed = lastOutboxCreatedAt.get();
                next = Math.max(next, observed + 1L);
                if (lastOutboxCreatedAt.compareAndSet(observed, next)) return next;
            }
        });
    }

    /** Requeues and dispatches a FAILED bubble after the user taps retry. */
    public Completable retry(String clientMessageId) {
        return operationTracker.track(currentUserId().flatMapCompletable(ownerUserId ->
                outboxDao.byId(clientMessageId, ownerUserId)
                        .flatMapCompletable(old -> {
                            if (removedConversations.contains(old.getConversationId())) {
                                return outboxDao.delete(old.getClientMessageId(), ownerUserId)
                                        .andThen(Completable.fromAction(this::emitNotMember));
                            }
                            if (OutboxState.WAITING_UPLOAD.equals(old.getState())
                                    || OutboxState.UPLOAD_READY.equals(old.getState())
                                    || stagedAttachmentRejection(old) != null) {
                                return Completable.complete();
                            }
                            return nextOutboxCreatedAt(ownerUserId).flatMapCompletable(createdAt -> {
                                String state = switch (old.getState()) {
                                    case OutboxState.FAILED_UPLOAD -> OutboxState.WAITING_UPLOAD;
                                    case OutboxState.FAILED_UPLOAD_SEND -> OutboxState.UPLOAD_READY;
                                    default -> OutboxState.SENDING;
                                };
                                OutboxEntity queued = new OutboxEntity(old.getClientMessageId(),
                                        old.getConversationId(), old.getType(), old.getContent(),
                                        old.getReplyToId(), state, createdAt,
                                        old.getAttachmentsJson(), old.getMentionsJson(),
                                        old.isMentionAll(), ownerUserId);
                                Completable requeue;
                                if (OutboxState.WAITING_UPLOAD.equals(state)
                                        || OutboxState.UPLOAD_READY.equals(state)) {
                                    requeue = boundSession(ownerUserId).flatMapCompletable(bound ->
                                            Completable.fromAction(() -> tokenRefresher.runIfSessionCurrent(
                                                    bound.epoch(), () -> outboxDao.requeueUpload(
                                                            old.getClientMessageId(), ownerUserId,
                                                            old.getState(), old.getCreatedAt(),
                                                            old.getAttachmentsJson(), state, createdAt))));
                                } else {
                                    requeue = outboxDao.insert(queued);
                                }
                                return requeue.andThen(Completable.fromAction(() -> {
                                    if (offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
                                })).andThen(flushOutbox());
                            });
                        })).subscribeOn(Schedulers.io()));
    }

    /** Removes the rejected local queue entry and its staged copy after user confirmation. */
    public Completable discardRejectedAttachment(ChatMessage message) {
        String id = message.getClientMessageId();
        ChatMessage.AttachmentRejection rejection = message.getAttachmentRejection();
        if (id == null || rejection == null || !message.getMine()
                || message.getStatus() != DeliveryStatus.FAILED || message.isDeleted()
                || attachmentRepository == null || tokenRefresher == null) {
            return Completable.complete();
        }
        return operationTracker.track(currentUserId().flatMapCompletable(owner ->
                boundSession(owner).flatMapCompletable(bound -> outboxDao.byId(id, owner)
                        .filter(row -> message.getConversationId().equals(row.getConversationId())
                                && message.getCreatedAtEpochMs() == row.getCreatedAt()
                                && stagedAttachmentRejection(row) == rejection)
                        .flatMapCompletable(row -> Completable.fromAction(() -> {
                            AtomicBoolean removed = new AtomicBoolean();
                            tokenRefresher.runIfSessionCurrent(bound.epoch(), () -> removed.set(
                                    outboxDao.deleteRejectedUpload(id, owner, row.getConversationId(),
                                            row.getCreatedAt(), row.getAttachmentsJson()) == 1));
                            if (removed.get()) discardStagedUpload(owner, id);
                        })))).subscribeOn(Schedulers.io()));
    }

    /** Flushes SENDING rows in queue order, normally after a connection or reconnect. */
    public Completable flushOutbox() {
        return flushOutbox(false);
    }

    /** Uses REST acknowledgements so WorkManager can retry uncertain sends with backoff. */
    public Completable flushOutboxForWorker() {
        if (attachmentRepository == null) return flushOutbox(true);
        return Completable.fromAction(() -> attachmentRepository.pruneStagedUploads(outboxDao))
                .subscribeOn(Schedulers.io()).andThen(flushOutbox(true));
    }

    private Completable flushOutbox(boolean workerAttempt) {
        return operationTracker.track(currentUserId().flatMapCompletable(ownerUserId ->
                outboxDao.pendingList(ownerUserId).flatMapCompletable(entries ->
                        Flowable.fromIterable(entries).concatMapCompletable(entry ->
                                dispatchWhenReady(entry, ownerUserId, workerAttempt)))))
                .subscribeOn(Schedulers.io());
    }

    private Completable dispatchWhenReady(OutboxEntity entry, String owner, boolean workerAttempt) {
        if (!owner.equals(entry.getOwnerUserId())) return Completable.complete();
        if (attachmentRepository == null) return dispatchOutbox(entry, owner, workerAttempt);
        return outboxDao.hasEarlierUpload(owner, entry.getConversationId(), entry.getCreatedAt())
                .flatMapCompletable(blocked -> {
                    if (blocked) return Completable.complete();
                    if (OutboxState.WAITING_UPLOAD.equals(entry.getState())
                            || OutboxState.UPLOAD_READY.equals(entry.getState())) {
                        if (!workerAttempt) return Completable.fromAction(offlineOutboxScheduler::schedule);
                        return outboxDao.byId(entry.getClientMessageId(), owner)
                                .filter(current -> entry.getState().equals(current.getState()))
                                .flatMapCompletable(current -> boundSession(owner)
                                        .flatMapCompletable(bound -> {
                                            AttachmentSendTicket ticket = attachmentTickets.get(current.getClientMessageId());
                                            return ticket == null || ticket.claim()
                                                    ? dispatchUpload(current, bound) : Completable.complete();
                                        }));
                    }
                    return dispatchOutbox(entry, owner, workerAttempt);
                });
    }

    private Completable dispatchUpload(OutboxEntity row, SessionBoundRequest bound) {
        String conversationId = row.getConversationId();
        return call(mediaEligibilityApi.getE2ee(conversationId, bound))
                .flatMapCompletable(eligibility -> {
                    if (eligibility instanceof Result.Success<?> success) {
                        if (((ConversationE2eeDto) success.getValue()).isEnabled()) {
                            return failStagedUpload(row, bound, new ApiError.Unknown(ERROR_E2EE_MEDIA_UNSUPPORTED));
                        }
                    } else {
                        ApiError error = ((Result.Failure<?>) eligibility).getError();
                        // The server checks membership before returning this code for groups.
                        if (!(error instanceof ApiError.Unknown unknown)
                                || !"E2EE_UNSUPPORTED_CONVERSATION".equals(unknown.getCode())) {
                            return failStagedUpload(row, bound, error);
                        }
                    }
                    return keysetTrustBlocksPlaintext(row.getOwnerUserId(), conversationId)
                            .flatMapCompletable(blocked -> blocked
                                    ? failStagedUpload(row, bound,
                                            new ApiError.Unknown(ERROR_E2EE_DOWNGRADE_BLOCKED))
                                    : OutboxState.UPLOAD_READY.equals(row.getState())
                                            ? sendUploadedAttachment(row, bound) : uploadStagedFile(row, bound));
                });
    }

    private Completable uploadStagedFile(OutboxEntity row, SessionBoundRequest bound) {
        return Completable.defer(() -> {
            Object data;
            try {
                data = anyAdapter.fromJson(row.getAttachmentsJson());
            } catch (IOException | com.squareup.moshi.JsonDataException invalid) {
                return failStagedUpload(row, bound, new ApiError.Unknown(AttachmentRepository.ERROR_UNREADABLE));
            }
            if (!(data instanceof Map<?, ?> fields) || !(fields.get("mime") instanceof String mime)) {
                return failStagedUpload(row, bound, new ApiError.Unknown(AttachmentRepository.ERROR_UNREADABLE));
            }
            Long duration = fields.get("durationMs") instanceof Number number && number.longValue() >= 0
                    ? number.longValue() : null;
            String id = row.getClientMessageId();
            String owner = row.getOwnerUserId();
            return attachmentRepository.uploadStaged(owner, id, row.getContent(), mime, duration, bound)
                    .doOnNext(event -> {
                        if (event instanceof AttachmentUploadEvent.Progress progress) {
                            uploadProgressEvents.onNext(new UploadProgress(
                                    id, Math.max(0f, Math.min(1f, progress.getFraction()))));
                        }
                    })
                    .filter(event -> !(event instanceof AttachmentUploadEvent.Progress))
                    .firstOrError()
                    .flatMapCompletable(event -> {
                        if (event instanceof AttachmentUploadEvent.Failed failed) {
                            ApiError error = failed.getError();
                            ChatMessage.AttachmentRejection rejection = error instanceof ApiError.Unknown unknown
                                    ? attachmentRejection(unknown.getCode()) : null;
                            return failStagedUpload(row, bound, error,
                                    rejection == null ? null : rejectedUploadMetadata(fields, rejection));
                        }
                        AttachmentDto attachment = ((AttachmentUploadEvent.Uploaded) event).getAttachment();
                        AtomicBoolean promoted = new AtomicBoolean();
                        tokenRefresher.runIfSessionCurrent(bound.epoch(), () -> promoted.set(
                                outboxDao.markUploadReady(id, owner,
                                        AttachmentDto.messageTypeForMime(attachment.getMimeType()),
                                        attachmentsAdapter.toJson(List.of(attachment))) == 1));
                        if (!promoted.get()) return Completable.complete();
                        discardStagedUpload(owner, id);
                        return outboxDao.byId(id, owner)
                                .flatMapCompletable(ready -> sendUploadedAttachment(ready, bound));
                    });
        });
    }

    private Completable sendUploadedAttachment(OutboxEntity row, SessionBoundRequest bound) {
        return outboxDao.byId(row.getClientMessageId(), row.getOwnerUserId())
                .filter(current -> OutboxState.UPLOAD_READY.equals(current.getState()))
                .flatMapCompletable(current -> sendCurrentUploadedAttachment(current, bound));
    }

    private Completable sendCurrentUploadedAttachment(OutboxEntity row, SessionBoundRequest bound) {
        String conversationId = row.getConversationId();
        SendMessageRequest request = new SendMessageRequest(row.getClientMessageId(), row.getType(),
                row.getContent(), row.getReplyToId(), attachmentIds(row), List.of(), false);
        return call(messageApi.sendMessage(conversationId, request, bound)).flatMapCompletable(result -> {
            if (result instanceof Result.Success<?> success) {
                return syncEngine.applyServerMessage((MessageDto) success.getValue(),
                        conversationId, bound.epoch());
            }
            return failStagedUpload(row, bound, ((Result.Failure<?>) result).getError());
        });
    }

    private Completable failStagedUpload(OutboxEntity row, SessionBoundRequest bound, ApiError error) {
        return failStagedUpload(row, bound, error, null);
    }

    private Completable failStagedUpload(OutboxEntity row, SessionBoundRequest bound, ApiError error,
            @Nullable String rejectedMetadata) {
        if (error instanceof ApiError.Network || error instanceof ApiError.RateLimited
                || error instanceof ApiError.Unknown unknown && unknown.getHttpStatus() >= 500) {
            return Completable.error(new IOException("Attachment delivery will retry"));
        }
        String id = row.getClientMessageId();
        String owner = row.getOwnerUserId();
        boolean removed = error instanceof ApiError.Unknown unknown
                && (ERROR_NOT_MEMBER.equals(unknown.getCode())
                        || ERROR_CONVERSATION_NOT_FOUND.equals(unknown.getCode()));
        return Completable.fromAction(() -> {
            boolean applied = tokenRefresher.runIfSessionCurrent(bound.epoch(), () -> {
                if (removed) {
                    outboxDao.deleteInTransaction(id, owner);
                } else if (OutboxState.WAITING_UPLOAD.equals(row.getState())) {
                    outboxDao.failUpload(id, owner, rejectedMetadata);
                } else {
                    outboxDao.failUploadedSend(id, owner);
                }
                if (rejectedMetadata == null) interactionEvents.onNext(error);
            });
            if (applied && removed) {
                discardStagedUpload(owner, id);
            }
        });
    }

    private String rejectedUploadMetadata(Map<?, ?> fields, ChatMessage.AttachmentRejection rejection) {
        // Awaiting uploads carry a metadata object. Preserve its kind and existing fields.
        Map<Object, Object> metadata = new LinkedHashMap<>(fields);
        metadata.put(STAGED_ATTACHMENT_REJECTION, rejection.name());
        return anyAdapter.toJson(metadata);
    }

    @Nullable
    private ChatMessage.AttachmentRejection stagedAttachmentRejection(OutboxEntity row) {
        if (!OutboxState.FAILED_UPLOAD.equals(row.getState())) return null;
        try {
            Object data = anyAdapter.fromJson(row.getAttachmentsJson());
            return data instanceof Map<?, ?> fields
                    ? attachmentRejection(fields.get(STAGED_ATTACHMENT_REJECTION)) : null;
        } catch (IOException | com.squareup.moshi.JsonDataException invalid) {
            return null;
        }
    }

    @Nullable
    private static ChatMessage.AttachmentRejection attachmentRejection(@Nullable Object code) {
        if (!(code instanceof String value)) return null;
        return switch (value) {
            case "FILE_TOO_LARGE" -> ChatMessage.AttachmentRejection.FILE_TOO_LARGE;
            case AttachmentRepository.ERROR_MIME_NOT_ALLOWED -> ChatMessage.AttachmentRejection.MIME_NOT_ALLOWED;
            default -> null;
        };
    }

    private void discardStagedUpload(String owner, String id) {
        try {
            attachmentRepository.discardStagedUpload(owner, id);
        } catch (IOException failure) {
            // Unreferenced files are also collected when the worker resumes.
        }
    }

    private Completable dispatchOutbox(
            OutboxEntity entry, String ownerUserId, boolean workerAttempt) {
        if (!ownerUserId.equals(entry.getOwnerUserId())) return Completable.complete();
        return waitForOutboxDispatch(entry, ownerUserId, workerAttempt, operationTracker.currentGeneration());
    }

    private Completable waitForOutboxDispatch(
            OutboxEntity entry, String ownerUserId, boolean workerAttempt, long generation) {
        OutboxDispatchKey key = new OutboxDispatchKey(ownerUserId, entry.getClientMessageId());
        return Completable.defer(() -> {
            if (!operationTracker.isCurrent(generation)) return Completable.complete();
            CompletableSubject finished = CompletableSubject.create();
            CompletableSubject active = outboxDispatches.putIfAbsent(key, finished);
            if (active != null) {
                return active.andThen(waitForOutboxDispatch(entry, ownerUserId, workerAttempt, generation));
            }
            // Both the foreground and WorkManager can hold stale SENDING snapshots.
            // Re-read after acquiring the dispatch slot before using either transport.
            return Completable.defer(() -> sendableOutboxRow(entry, ownerUserId)
                            .flatMapCompletable(current -> dispatchWithRealtimeGrace(
                                    current, key, workerAttempt, generation)))
                    .doFinally(() -> {
                        outboxDispatches.remove(key, finished);
                        finished.onComplete();
                    });
        });
    }

    private Maybe<OutboxEntity> sendableOutboxRow(OutboxEntity attempt, String ownerUserId) {
        return outboxDao.byId(attempt.getClientMessageId(), ownerUserId)
                .filter(current -> OutboxState.SENDING.equals(current.getState())
                        && current.getCreatedAt() == attempt.getCreatedAt());
    }

    private Completable dispatchWithRealtimeGrace(OutboxEntity entry, OutboxDispatchKey key,
            boolean workerAttempt, long generation) {
        if (!operationTracker.isCurrent(generation)) return Completable.complete();
        RealtimeOutboxSend pending = realtimeOutboxSends.get(key);
        if (pending == null || pending.createdAt() != entry.getCreatedAt()) {
            return dispatchCurrentOutbox(entry, key.ownerUserId(), workerAttempt);
        }
        // An accepted WebSocket write has no server receipt yet. A foreground
        // flush can continue to later messages while the worker waits for this one.
        if (!workerAttempt) return Completable.complete();
        Completable noLongerSending = outboxDao.pendingOrdered(key.ownerUserId())
                .filter(rows -> rows.stream().noneMatch(row ->
                        row.getClientMessageId().equals(key.clientMessageId())
                                && row.getCreatedAt() == pending.createdAt()
                                && OutboxState.SENDING.equals(row.getState())))
                .firstElement().ignoreElement();
        Completable disconnected = session.getIsOpen().filter(open -> !open)
                .firstElement().ignoreElement();
        return Completable.ambArray(pending.finished(), noLongerSending, disconnected)
                .andThen(Completable.defer(() -> {
                    finishRealtimeSend(key, pending);
                    return sendableOutboxRow(entry, key.ownerUserId())
                            .flatMapCompletable(current -> operationTracker.isCurrent(generation)
                                    ? dispatchCurrentOutbox(current, key.ownerUserId(), true)
                                    : Completable.complete());
                }));
    }

    private boolean sendRealtime(OutboxEntity entry, String ownerUserId, SendMessageRequest request) {
        OutboxDispatchKey key = new OutboxDispatchKey(ownerUserId, entry.getClientMessageId());
        RealtimeOutboxSend pending = new RealtimeOutboxSend(entry.getCreatedAt(), CompletableSubject.create());
        realtimeOutboxSends.put(key, pending);
        boolean accepted = false;
        try {
            accepted = session.sendMessage(entry.getConversationId(), request);
            if (accepted) {
                timerScheduler.scheduleDirect(() -> finishRealtimeSend(key, pending),
                        REALTIME_SEND_ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            }
            return accepted;
        } finally {
            if (!accepted) finishRealtimeSend(key, pending);
        }
    }

    private void finishRealtimeSend(OutboxDispatchKey key, @Nullable RealtimeOutboxSend pending) {
        if (pending != null && realtimeOutboxSends.remove(key, pending)) {
            pending.finished().onComplete();
        }
    }

    private Completable dispatchCurrentOutbox(
            OutboxEntity entry, String ownerUserId, boolean workerAttempt) {
        if (removedConversations.contains(entry.getConversationId())) {
            return outboxDao.delete(entry.getClientMessageId(), ownerUserId)
                    .andThen(Completable.fromAction(this::emitNotMember));
        }
        return Completable.fromAction(session::ensureConnected).andThen(Completable.defer(() ->
                prepareSendRequest(entry, ownerUserId, false).flatMapCompletable(request -> {
            if (!workerAttempt && sendRealtime(entry, ownerUserId, request)) {
                return Completable.complete();
            }
            if (!workerAttempt && session.isCurrentlyOpen()) {
                if (offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
                return Completable.complete();
            }
            return call(messageApi.sendMessage(entry.getConversationId(), request)).flatMapCompletable(result -> {
                if (result instanceof Result.Success<?> success) {
                    return acknowledge(ownerUserId, entry.getConversationId(),
                            (MessageDto) success.getValue());
                }
                ApiError error = ((Result.Failure<?>) result).getError();
                String e2eeCode = error instanceof ApiError.Unknown unknown
                        ? unknown.getCode() : null;
                if (ERROR_E2EE_STALE_DEVICES.equals(e2eeCode)) {
                    // The member-device list changed mid-send: refresh and retry once.
                    return Completable.fromAction(() -> {
                                if (e2eeSession != null) {
                                    e2eeSession.invalidateDevices(entry.getConversationId());
                                }
                            })
                            .andThen(prepareSendRequest(entry, ownerUserId, true))
                            .flatMapCompletable(retry ->
                                    call(messageApi.sendMessage(entry.getConversationId(), retry))
                                            .flatMapCompletable(retryResult ->
                                                    completeSend(entry, ownerUserId, retryResult, workerAttempt)));
                }
                if (ERROR_E2EE_REQUIRED.equals(e2eeCode)) {
                    // The flag flipped on after this message queued: re-read it, encrypt, retry.
                    return e2eeRefreshFlag(entry.getConversationId())
                            .andThen(prepareSendRequest(entry, ownerUserId, true))
                            .flatMapCompletable(retry ->
                                    call(messageApi.sendMessage(entry.getConversationId(), retry))
                                            .flatMapCompletable(retryResult ->
                                                    completeSend(entry, ownerUserId, retryResult,
                                                            workerAttempt)));
                }
                if (ERROR_E2EE_NOT_ENABLED.equals(e2eeCode)) {
                    // Never downgrade a message composed under encryption to
                    // plaintext: refresh the local flag, fail the row, and let
                    // the user resend under the now-visible conversation state.
                    return e2eeRefreshFlag(entry.getConversationId())
                            .andThen(completeSend(entry, ownerUserId, result, workerAttempt));
                }
                return completeSend(entry, ownerUserId, result, workerAttempt);
            });
        })).onErrorResumeNext(error -> pauseOnTerminalE2eeRefusal(entry, ownerUserId, error)));
    }

    /**
     * Maps the outbox row to the wire request, encrypting via {@link E2eeSession}
     * when the conversation row says E2EE is enabled. {@code forced} is set by
     * the retry paths after a fresh device list or flag, bypassing the cached
     * entity so a stale flag cannot loop the same failure. When the flag is
     * off but a durable trust record exists, the row is refused with
     * {@code E2EE_DOWNGRADE_BLOCKED} rather than sent as plaintext: a remotely
     * toggled flag can never strip encryption from a verified conversation.
     */
    private Single<SendMessageRequest> prepareSendRequest(
            OutboxEntity entry, String ownerUserId, boolean forced) {
        SendMessageRequest base = new SendMessageRequest(entry.getClientMessageId(), entry.getType(),
                entry.getContent(), entry.getReplyToId(), attachmentIds(entry),
                MessageMentionCodec.decode(entry.getMentionsJson()), entry.isMentionAll());
        if (e2eeSession == null) {
            return Single.just(base);
        }
        return conversationDao.byId(entry.getConversationId())
                .map(ConversationEntity::isE2eeEnabled)
                .defaultIfEmpty(false)
                .flatMap(enabled -> {
                    if (!enabled) {
                        // A durable trust record means this conversation was
                        // verified: a remotely flipped-off flag can never pull
                        // its sends back to plaintext. Refuse locally instead.
                        return keysetTrustBlocksPlaintext(ownerUserId, entry.getConversationId())
                                .flatMap(blocked -> blocked
                                        ? Single.error(new E2eeSession.E2eeException(
                                                ERROR_E2EE_DOWNGRADE_BLOCKED))
                                        : Single.just(base));
                    }
                    if (entry.getContent() == null || entry.getContent().isBlank()) {
                        return Single.just(base);
                    }
                    return e2eeSession.encryptFor(entry.getConversationId(), entry.getContent(),
                                    ownerUserId, entry.getClientMessageId())
                            // A built encrypted request proves the roster parsed
                            // and the trust verdict allowed it: every pause
                            // episode recorded for this pair has ended, so its
                            // notice re-arms for the next refusal.
                            .doOnSuccess(ignored -> keysetPauseNotified.remove(
                                    ownerUserId + ':' + entry.getConversationId()))
                            .map(encrypted -> base.withContent(encrypted.content())
                                    .withEncryption(encrypted.encryption(),
                                            toEnvelopeDtos(encrypted.envelopes())));
                });
    }

    /**
     * Whether a stored trust record exists for this owner/conversation — the
     * pair was verified, or changed since. When it does, a server-controlled
     * E2EE-off flag must not strip encryption: sending the plaintext request
     * is refused before it is ever built.
     */
    private Single<Boolean> keysetTrustBlocksPlaintext(String ownerUserId, String conversationId) {
        if (keysetTrustStore == null) return Single.just(false);
        return keysetTrustStore.state(ownerUserId, conversationId).map(Optional::isPresent);
    }

    /**
     * Terminal pause for rows the local E2EE trust gate refused: the verified
     * keyset changed, a trusted conversation would go out as plaintext, or the
     * roster cannot be parsed into a direct transcript. The row becomes
     * {@link OutboxState#FAILED_PAUSED} — a FAILED row stamped so the UI can
     * tell pause-caused failures from ordinary rejections — with its content
     * intact for a manual resend after re-verification — no automatic retry,
     * no rate-limit reschedule, never a plaintext request.
     * Refusals notify once per conversation per episode rather than once per
     * row; every other error propagates untouched.
     */
    private Completable pauseOnTerminalE2eeRefusal(
            OutboxEntity entry, String ownerUserId, Throwable error) {
        if (!(error instanceof E2eeSession.E2eeException)) {
            return Completable.error(error);
        }
        String code = error.getMessage();
        if (!ERROR_E2EE_KEYSET_CHANGED.equals(code)
                && !ERROR_E2EE_DOWNGRADE_BLOCKED.equals(code)
                && !ERROR_E2EE_KEYSET_INVALID.equals(code)) {
            return Completable.error(error);
        }
        return emitTerminalPauseOnce(ownerUserId, entry.getConversationId(), code)
                .onErrorComplete()
                .andThen(outboxDao.updateState(entry.getClientMessageId(),
                        ownerUserId, OutboxState.FAILED_PAUSED));
    }

    /**
     * The refusal code of the open terminal-pause episode for this owner and
     * conversation — the same marker that dedupes its notice — or empty when
     * no episode stands. Of the terminal codes only
     * {@link #ERROR_E2EE_KEYSET_INVALID} has no durable read-back (an unusable
     * roster leaves no trust record), so before it is reported the episode is
     * re-proved against a fresh roster check: a roster that now yields a
     * keyset verdict ends the episode, while an unusable roster or an
     * inconclusive check keeps the marker and the pause stays closed.
     */
    public Single<Optional<String>> keysetPauseCode(String ownerUserId, String conversationId) {
        String key = ownerUserId + ':' + conversationId;
        return Single.fromCallable(() -> Optional.ofNullable(keysetPauseNotified.get(key)))
                .flatMap(episode -> {
                    if (episode.isEmpty()) {
                        return Single.just(Optional.empty());
                    }
                    String code = episode.get().substring(0, episode.get().indexOf(':'));
                    if (!ERROR_E2EE_KEYSET_INVALID.equals(code)) {
                        return Single.just(Optional.of(code));
                    }
                    return revalidateInvalidKeysetEpisode(ownerUserId, conversationId,
                                    episode.get())
                            .andThen(Single.fromCallable(() ->
                                    Optional.ofNullable(keysetPauseNotified.get(key))
                                            .map(e -> e.substring(0, e.indexOf(':')))));
                });
    }

    /**
     * Re-proves an open INVALID episode against a fresh roster snapshot: the
     * member list is refetched bypassing the device cache and put through the
     * same transcript and trust verdict an encrypted send would face. Any
     * verdict — match, first-use, or a fresh keyset change — retires the
     * episode marker; a newly detected change keeps sends paused through the
     * durable CHANGED record the verdict itself just wrote. Only the probed
     * episode value is removed, so a newer refusal racing the check still
     * stands. Every failure keeps the marker: an unreadable roster or an
     * inconclusive check never unpauses.
     */
    private Completable revalidateInvalidKeysetEpisode(String ownerUserId,
            String conversationId, String episode) {
        if (e2eeSession == null) {
            return Completable.complete();
        }
        String key = ownerUserId + ':' + conversationId;
        return Single.<byte[]>defer(() -> {
                    e2eeSession.invalidateDevices(conversationId);
                    return e2eeSession.currentTranscript(conversationId);
                })
                .flatMapCompletable(transcript -> keysetTrustStore == null
                        ? Completable.fromAction(() -> keysetPauseNotified.remove(key, episode))
                        : keysetTrustStore
                                .checkBeforeEncrypt(ownerUserId, conversationId, transcript)
                                .doOnSuccess(ignored -> keysetPauseNotified.remove(key, episode))
                                .ignoreElement())
                // A fresh INVALID only says the roster yields no direct
                // transcript: a healed non-direct shape and an unusable
                // roster share the code, so the shape verdict decides which
                // one stands.
                .onErrorResumeNext(error -> isKeysetInvalid(error)
                        ? revalidateNonDirectShape(ownerUserId, conversationId, key, episode)
                        : Completable.complete())
                .onErrorComplete();
    }

    /**
     * The second leg of an INVALID probe: {@code currentTranscript} found no
     * direct transcript on the fresh snapshot, which conflates a roster that
     * healed into a non-direct shape — a group, a collapsed membership —
     * with one that is still unusable. The send path separates the two
     * through the trust record, and the same basis applies here: a fully
     * formed non-direct shape is checked through
     * {@link KeysetTrustStore#checkUntrackedShape}, where an untracked pair
     * lets the next send proceed and a tracked pair durably records
     * CHANGED — either verdict ends the INVALID episode, so the marker is
     * retired. A roster that still forms a direct shape, carries a
     * malformed row or unusable key material, is disabled, or cannot be
     * re-read keeps the marker: sends would refuse the same way or fail
     * before any verdict exists.
     */
    private Completable revalidateNonDirectShape(String ownerUserId,
            String conversationId, String key, String episode) {
        if (e2eeSession == null) {
            return Completable.complete();
        }
        return e2eeSession.e2eeState(conversationId)
                .flatMapCompletable(state -> {
                    if (!state.isEnabled() || !isNonDirectKeysetShape(state.getDevices())) {
                        return Completable.complete();
                    }
                    return keysetTrustStore == null
                            ? Completable.fromAction(() -> keysetPauseNotified.remove(key, episode))
                            : keysetTrustStore
                                    .checkUntrackedShape(ownerUserId, conversationId)
                                    .flatMapCompletable(verdict -> Completable.fromAction(
                                            () -> keysetPauseNotified.remove(key, episode)));
                })
                .onErrorComplete();
    }

    /**
     * Whether the roster is a fully formed non-direct shape: every member
     * row carries its fields and key material the encrypt path would
     * accept, yet the distinct users are not a pair — the healed-group or
     * collapsed-membership case the send path resolves through the trust
     * record. A roster with a malformed row or unusable key material is
     * not non-direct here: a send would refuse it before any keyset
     * verdict exists, so the episode stays closed and no verdict is
     * written.
     */
    private static boolean isNonDirectKeysetShape(List<MemberDeviceDto> devices) {
        Set<String> users = new HashSet<>();
        for (MemberDeviceDto device : devices) {
            if (device == null || device.getUserId() == null
                    || device.getDeviceId() == null
                    || E2eeCrypto.memberPublicKey(device.getPublicKey()) == null) {
                return false;
            }
            users.add(device.getUserId());
        }
        return users.size() != 2;
    }

    /** Whether the refusal is the unparsed-direct-transcript signal this probe disambiguates. */
    private static boolean isKeysetInvalid(Throwable error) {
        return error instanceof E2eeSession.E2eeException
                && ERROR_E2EE_KEYSET_INVALID.equals(error.getMessage());
    }

    /**
     * Emits the terminal refusal {@code code} once per conversation per
     * episode. A stored trust record identifies its episode by update stamp:
     * rows pausing on the same change share its stamp, while a change after
     * re-verification rewrites the record with a new stamp and notifies again.
     * A refusal that left no record — an unusable roster that was never
     * verified — shares one unattributed episode until a successful encrypted
     * send clears the marker.
     */
    private Completable emitTerminalPauseOnce(String ownerUserId, String conversationId,
            String code) {
        if (keysetTrustStore == null) {
            return Completable.fromAction(() -> interactionEvents.onNext(
                    new ApiError.Unknown(code)));
        }
        return keysetTrustStore.state(ownerUserId, conversationId)
                .flatMapCompletable(record -> Completable.fromAction(() -> {
                    String episode = code + ':' + record
                            .map(KeysetTrustStore.Record::updatedAtMs)
                            .orElse(NO_RECORD_EPISODE);
                    AtomicBoolean emit = new AtomicBoolean();
                    keysetPauseNotified.compute(ownerUserId + ':' + conversationId,
                            (key, previous) -> {
                                if (episode.equals(previous)) return previous;
                                emit.set(true);
                                return episode;
                            });
                    if (emit.get()) {
                        interactionEvents.onNext(new ApiError.Unknown(code));
                    }
                }));
    }

    /** Re-reads the server E2EE flag into the local conversation row. */
    private Completable e2eeRefreshFlag(String conversationId) {
        if (e2eeSession == null) return Completable.complete();
        return e2eeSession.e2eeState(conversationId)
                .flatMapCompletable(state -> conversationDao.updateE2eeEnabled(
                        conversationId, state.isEnabled()))
                .onErrorComplete();
    }

    private static List<com.nexachat.core.network.dto.E2eeEnvelopeDto> toEnvelopeDtos(
            List<com.nexachat.core.crypto.E2eeCrypto.Envelope> envelopes) {
        List<com.nexachat.core.network.dto.E2eeEnvelopeDto> out = new ArrayList<>(envelopes.size());
        for (com.nexachat.core.crypto.E2eeCrypto.Envelope envelope : envelopes) {
            out.add(new com.nexachat.core.network.dto.E2eeEnvelopeDto(
                    envelope.deviceId(), envelope.wrappedKey()));
        }
        return out;
    }

    /** Terminal send handling: acknowledge on success, classify the failure. */
    private Completable completeSend(OutboxEntity entry, String ownerUserId, Result<?> result, boolean workerAttempt) {
        if (result instanceof Result.Success<?> success) {
            return acknowledge(ownerUserId, entry.getConversationId(),
                    (MessageDto) success.getValue());
        }
        ApiError error = ((Result.Failure<?>) result).getError();
        boolean rateLimited = error instanceof ApiError.RateLimited;
        boolean transientFailure = error instanceof ApiError.Network
                || rateLimited
                || (error instanceof ApiError.Unknown unknown
                        && (unknown.getHttpStatus() >= 500
                                || ERROR_INTERNAL.equals(unknown.getCode())));
        if (transientFailure) {
            if (workerAttempt) {
                return Completable.error(new IOException("outbox delivery will retry"));
            }
            if (rateLimited) scheduleRateLimitRetry();
            if (offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
            return Completable.complete();
        }
        if (error instanceof ApiError.Unknown unknown
                && ERROR_VALIDATION_FAILED.equals(unknown.getCode())) {
            return rejectInvalidSend(entry, ownerUserId);
        }
        if (error instanceof ApiError.Unknown unknown
                && (ERROR_NOT_MEMBER.equals(unknown.getCode())
                || ERROR_CONVERSATION_NOT_FOUND.equals(unknown.getCode()))) {
            removedConversations.add(entry.getConversationId());
            interactionEvents.onNext(new ApiError.Unknown(ERROR_NOT_MEMBER));
        } else if (error instanceof ApiError.Unknown unknown
                && (ERROR_NOT_ADMIN.equals(unknown.getCode())
                || ERROR_E2EE_MEDIA_UNSUPPORTED.equals(unknown.getCode())
                || ERROR_E2EE_NOT_ENABLED.equals(unknown.getCode())
                || ERROR_E2EE_KEYSET_CHANGED.equals(unknown.getCode())
                || ERROR_E2EE_DOWNGRADE_BLOCKED.equals(unknown.getCode())
                || ERROR_E2EE_KEYSET_INVALID.equals(unknown.getCode()))) {
            interactionEvents.onNext(unknown);
        }
        return outboxDao.updateState(entry.getClientMessageId(), ownerUserId,
                OutboxState.FAILED);
    }

    private Completable rejectInvalidSend(OutboxEntity entry, String ownerUserId) {
        String clientId = entry.getClientMessageId();
        return outboxDao.updateState(clientId, ownerUserId, OutboxState.FAILED)
                .andThen(Completable.fromAction(() -> sendValidationFailures.onNext(
                        new SendValidationFailure(entry.getConversationId(), clientId))));
    }

    private List<String> attachmentIds(OutboxEntity entry) {
        List<String> ids = new ArrayList<>();
        for (AttachmentDto attachment : attachments(entry.getAttachmentsJson())) {
            if (attachment.getId() != null) ids.add(attachment.getId());
        }
        return ids;
    }

    /** Shared acknowledgement path for the REST fallback and realtime dedup. */
    private Completable acknowledge(String conversationId, MessageDto dto) {
        return currentUserId().flatMapCompletable(ownerUserId ->
                acknowledge(ownerUserId, conversationId, dto));
    }

    private Completable acknowledge(String ownerUserId, String conversationId, MessageDto dto) {
        if (syncEngine != null) return syncEngine.applyServerMessage(dto, conversationId);
        if (hasSyncVersion(dto)) return Completable.complete();
        MessageEntity entity = toEntity(dto, conversationId);
        if (entity == null) return Completable.complete();
        Completable ack = entity.getClientMessageId() == null ? Completable.complete()
                : outboxDao.delete(entity.getClientMessageId(), ownerUserId);
        return ack.andThen(messageDao.upsert(entity)).andThen(updateInboxProjection(entity));
    }

    /**
     * POSTs the read watermark, then recomputes unread from local rows newer
     * than the acknowledged sequence. The caller's own non-deleted messages
     * do not count. A preview already ahead of stored history is left as it
     * is, so a late receipt cannot wipe a badge the message table cannot yet
     * explain. An inbox page whose {@code lastMessageSeq} matches local state
     * still replaces that count. The sequence is clamped into
     * {@code [1, lastMessageSeq]} so a stale caller can never make the server
     * reject the receipt, and a value that does not advance the acknowledged
     * watermark sends nothing. The watermark itself only moves after the
     * server accepts the receipt: a failed POST leaves it where it was so the
     * next caller event retries the same or a newer sequence, while
     * {@link #adoptInboxReadSeq} keeps seeding server-confirmed values
     * immediately. Duplicates from concurrent calls are safe because the
     * server's markRead is monotonic.
     */
    public Completable sendRead(String conversationId, long upToSeq) {
        return operationTracker.track(readCeilingSeq(conversationId).flatMapCompletable(lastSeq -> {
            long clamped = Math.min(upToSeq, lastSeq);
            if (clamped <= 0L) return Completable.complete();
            // Non-mutating peek: only suppress an acknowledged duplicate. The
            // advance happens below, after the REST receipt succeeds.
            long previous = lastMarkedRead.getOrDefault(conversationId, 0L);
            if (clamped <= previous) return Completable.complete();
            session.sendReadAck(conversationId, clamped);
            return call(messageApi.markRead(conversationId, new ReadRequest(clamped)))
                    .flatMapCompletable(result -> {
                        if (!(result instanceof Result.Success<?>)) return Completable.complete();
                        lastMarkedRead.compute(conversationId, (key, last) -> {
                            long before = last == null ? 0L : last;
                            return clamped > before ? clamped : before;
                        });
                        return applyLocalUnread(conversationId, clamped);
                    })
                    .subscribeOn(Schedulers.io());
        }));
    }

    /**
     * Sets unread to the number of someone else's live rows above {@code acknowledgedSeq}.
     * When the inbox preview is already past both that watermark and the stored
     * rows, the current badge stays until those rows arrive.
     */
    private Completable applyLocalUnread(String conversationId, long acknowledgedSeq) {
        return currentUserId().defaultIfEmpty("").flatMapCompletable(ownerId ->
                messageDao.messagesForConversation(conversationId).firstOrError().flatMapCompletable(rows ->
                        conversationDao.byId(conversationId).map(Optional::of).defaultIfEmpty(Optional.empty())
                                .flatMapCompletable(optional -> {
                                    int unread = 0;
                                    long maxStoredSeq = 0L;
                                    for (MessageEntity row : rows) {
                                        if (row.getSeq() > maxStoredSeq) maxStoredSeq = row.getSeq();
                                        if (row.getSeq() <= acknowledgedSeq || row.getDeletedAtEpochMs() != null) {
                                            continue;
                                        }
                                        if (!ownerId.isEmpty() && ownerId.equals(row.getSenderId())) continue;
                                        unread++;
                                    }
                                    ConversationEntity conversation = optional.orElse(null);
                                    if (unread == 0 && conversation != null
                                            && conversation.getLastMessageSeq() > acknowledgedSeq
                                            && conversation.getLastMessageSeq() > maxStoredSeq) {
                                        return Completable.complete();
                                    }
                                    int current = conversation == null ? 0 : conversation.getUnreadCount();
                                    if (unread == current) return Completable.complete();
                                    if (unread == 0) return conversationDao.clearUnread(conversationId);
                                    return conversationDao.incrementUnread(conversationId, unread - current);
                                })));
    }

    /**
     * Upper bound for a read receipt. The conversation row carries the last
     * sequence confirmed for the inbox, while the message store can be ahead
     * after a forward resync; both are bounded by the server's latest sequence,
     * so the higher of the two is still a valid watermark.
     */
    private Single<Long> readCeilingSeq(String conversationId) {
        return messageDao.maxSeq(conversationId).flatMap(localMax ->
                conversationDao.byId(conversationId)
                        .map(conversation -> Math.max(conversation.getLastMessageSeq(), localMax))
                        .defaultIfEmpty(localMax));
    }

    private Completable routeSessionEvent(ChatEvent event) {
        if (event instanceof ChatEvent.MessageCreated created) return onMessageCreated(created);
        if (event instanceof ChatEvent.MessageUpdated updated) return onMessageUpdated(updated);
        if (event instanceof ChatEvent.MessageDeleted deleted) return onMessageDeleted(deleted);
        if (event instanceof ChatEvent.UserTyping typing) {
            if (ephemeralRouter == null && typing.getConversationId() != null) {
                typingEvents.onNext(new TypingEvent(typing.getConversationId(), typing.getUserId(), typing.getDisplayName()));
            }
            return Completable.complete();
        }
        if (event instanceof ChatEvent.MessageRead read) {
            String conversationId = read.getConversationId();
            if (conversationId == null) return Completable.complete();
            readEvents.onNext(new ReadEvent(conversationId, read.getUserId(), read.getUpToSeq()));
            Long seq = read.getUpToSeq();
            if (seq == null || read.getUserId() == null) return Completable.complete();
            return currentUserId().map(Optional::of).defaultIfEmpty(Optional.empty())
                    .flatMapCompletable(myIdOpt -> {
                        if (myIdOpt.isEmpty()) return Completable.complete();
                        if (myIdOpt.get().equals(read.getUserId())) {
                            adoptInboxReadSeq(conversationId, seq);
                            return conversationDao.clearUnreadIfReadUpTo(conversationId, seq);
                        }
                        return conversationDao.bumpPeerReadSeq(conversationId, seq);
                    });
        }
        if (event instanceof ChatEvent.MessageDelivered delivered) {
            String conversationId = delivered.getConversationId();
            if (conversationId == null) return Completable.complete();
            Long seq = delivered.getUpToSeq();
            if (seq == null || delivered.getUserId() == null) return Completable.complete();
            return currentUserId().map(myId -> !myId.equals(delivered.getUserId())).defaultIfEmpty(false)
                    .flatMapCompletable(isPeer -> isPeer
                            ? conversationDao.bumpPeerDeliveredSeq(conversationId, seq) : Completable.complete());
        }
        if (event instanceof ChatEvent.SendRejected rejected) {
            String clientId = rejected.getClientMessageId();
            if (clientId == null) return Completable.complete();
            if (ERROR_RATE_LIMITED.equals(rejected.getCode())) {
                scheduleRateLimitRetry();
                return Completable.complete();
            }
            // E2EE rejections arrive here (instead of as REST failures) for
            // messages sent over the socket; they get the same handling.
            if (ERROR_E2EE_STALE_DEVICES.equals(rejected.getCode())
                    || ERROR_E2EE_REQUIRED.equals(rejected.getCode())) {
                return currentUserId().flatMapCompletable(ownerUserId ->
                        outboxDao.byId(clientId, ownerUserId).flatMapCompletable(entry ->
                                Completable.fromAction(() -> {
                                            if (e2eeSession != null) {
                                                e2eeSession.invalidateDevices(
                                                        entry.getConversationId());
                                            }
                                        })
                                        .andThen(ERROR_E2EE_REQUIRED.equals(rejected.getCode())
                                                ? e2eeRefreshFlag(entry.getConversationId())
                                                : Completable.complete())
                                        .andThen(Completable.defer(() -> {
                                            OutboxDispatchKey key = new OutboxDispatchKey(ownerUserId, clientId);
                                            RealtimeOutboxSend pending = realtimeOutboxSends.get(key);
                                            if (pending != null && pending.createdAt() == entry.getCreatedAt()) {
                                                finishRealtimeSend(key, pending);
                                            }
                                            return dispatchOutbox(entry, ownerUserId, true);
                                        }))));
            }
            if (ERROR_E2EE_NOT_ENABLED.equals(rejected.getCode())) {
                return currentUserId().flatMapCompletable(ownerUserId ->
                        outboxDao.byId(clientId, ownerUserId).flatMapCompletable(entry ->
                                e2eeRefreshFlag(entry.getConversationId()))
                                .andThen(Completable.fromAction(() ->
                                        interactionEvents.onNext(
                                                new ApiError.Unknown(ERROR_E2EE_NOT_ENABLED))))
                                .andThen(outboxDao.updateState(clientId, ownerUserId,
                                        OutboxState.FAILED)));
            }
            if (ERROR_VALIDATION_FAILED.equals(rejected.getCode())) {
                return currentUserId().flatMapCompletable(ownerUserId ->
                        outboxDao.byId(clientId, ownerUserId).flatMapCompletable(entry ->
                                rejectInvalidSend(entry, ownerUserId)));
            }
            if (ERROR_NOT_MEMBER.equals(rejected.getCode())
                    || ERROR_CONVERSATION_NOT_FOUND.equals(rejected.getCode())) {
                interactionEvents.onNext(new ApiError.Unknown(ERROR_NOT_MEMBER));
            } else if (ERROR_NOT_ADMIN.equals(rejected.getCode())
                    || ERROR_E2EE_KEYSET_CHANGED.equals(rejected.getCode())
                    || ERROR_E2EE_DOWNGRADE_BLOCKED.equals(rejected.getCode())
                    || ERROR_E2EE_KEYSET_INVALID.equals(rejected.getCode())) {
                interactionEvents.onNext(new ApiError.Unknown(rejected.getCode()));
            }
            return currentUserId().flatMapCompletable(ownerUserId ->
                    outboxDao.updateState(clientId, ownerUserId, OutboxState.FAILED));
        }
        if (event instanceof ChatEvent.ConversationUpdated updated) {
            return onConversationUpdated(updated);
        }
        if (event instanceof ChatEvent.ReactionUpdated reaction) return onReactionUpdated(reaction);
        if (event instanceof ChatEvent.PinUpdated pin) return onPinUpdated(pin);
        return Completable.complete();
    }

    /**
     * Tracks membership snapshots. A self-removal blocks future sends before
     * they reach the outbox, while re-adding clears the block.
     */
    private Completable onConversationUpdated(ChatEvent.ConversationUpdated update) {
        String conversationId = update.getConversationId();
        if (conversationId == null) return Completable.complete();
        return currentUserId().map(Optional::of).defaultIfEmpty(Optional.empty())
                .flatMapCompletable(myId -> {
                    String userId = myId.orElse(null);
                    if (update.isSelfRemoval(userId)) {
                        removedConversations.add(conversationId);
                        activeConversation.compareAndSet(conversationId, null);
                        if (userId == null) return Completable.complete();
                        Completable deleted = outboxDao.deleteForConversation(conversationId, userId);
                        return attachmentRepository == null ? deleted : deleted.andThen(
                                Completable.fromAction(() -> attachmentRepository.pruneStagedUploads(outboxDao))
                                        .subscribeOn(Schedulers.io()));
                    }
                    if (userId != null && update.getMemberIds().contains(userId)) {
                        removedConversations.remove(conversationId);
                    }
                    return Completable.complete();
                });
    }

    private void emitNotMember() {
        interactionEvents.onNext(new ApiError.Unknown(ERROR_NOT_MEMBER));
    }

    private Completable onMessageCreated(ChatEvent.MessageCreated event) {
        MessageDto dto = event.getMessage();
        String conversationId = firstNonNull(dto.getConversationId(), event.getConversationId());
        if (conversationId == null) return Completable.complete();
        MessageEntity entity = toEntity(dto, conversationId);
        if (entity == null) return Completable.complete();
        Completable acknowledge = Completable.complete();
        if (entity.getClientMessageId() != null) {
            acknowledge = currentUserId().flatMapCompletable(ownerUserId ->
                    isMine(entity.getSenderId()).flatMapCompletable(mine -> mine
                            ? outboxDao.delete(entity.getClientMessageId(), ownerUserId)
                            : Completable.complete()));
        }
        Completable deliveryAck = isMine(entity.getSenderId()).flatMapCompletable(mine -> {
            if (!mine && entity.getSeq() > 0) {
                session.sendDeliveryAck(entity.getConversationId(), entity.getSeq());
            }
            return Completable.complete();
        });
        if (syncEngine != null) {
            return syncEngine.applyServerMessage(dto, conversationId,
                    !Objects.equals(activeConversation.get(), conversationId)).andThen(deliveryAck)
                    .andThen(isMine(entity.getSenderId()).flatMapCompletable(mine ->
                            !mine && Objects.equals(activeConversation.get(), conversationId)
                                    ? sendRead(conversationId, entity.getSeq()) : Completable.complete()));
        }
        if (hasSyncVersion(dto)) return Completable.complete();
        Completable legacyWrite = acknowledge.andThen(messageDao.upsert(entity))
                .andThen(deliveryAck).andThen(updateInboxProjection(entity));
        return messageDao.byId(entity.getId()).map(row -> row.getGeneration() > 0)
                .defaultIfEmpty(false).flatMapCompletable(versioned -> versioned
                        ? Completable.complete() : legacyWrite);
    }

    private Completable updateInboxProjection(MessageEntity entity) {
        return isMine(entity.getSenderId()).flatMapCompletable(mine -> {
            boolean openHere = Objects.equals(activeConversation.get(), entity.getConversationId());
            Completable update = conversationDao.updateLastMessage(entity.getConversationId(), entity.getSeq(),
                    entity.getContent() != null ? entity.getContent() : entity.getType(),
                    entity.getSenderDisplayName(), entity.getCreatedAt(), entity.isEncrypted(),
                    entity.getType());
            if (!mine && !openHere) update = update.andThen(conversationDao.incrementUnread(entity.getConversationId(), 1));
            if (!mine && openHere) update = update.andThen(sendRead(entity.getConversationId(), entity.getSeq()));
            return update;
        });
    }

    /**
     * Applies the authoritative MESSAGE_UPDATED content and timestamp. Late or
     * duplicate broadcasts are idempotent; tombstoned rows never resurrect.
     */
    private static boolean hasSyncVersion(MessageDto dto) {
        return dto.getChangeVersion() != null || dto.getGeneration() != null;
    }

    private Completable onMessageUpdated(ChatEvent.MessageUpdated event) {
        MessageDto dto = event.getMessage();
        String conversationId = firstNonNull(dto.getConversationId(), event.getConversationId());
        if (conversationId == null) return Completable.complete();
        if (syncEngine != null) return syncEngine.applyServerMessage(dto, conversationId);
        if (hasSyncVersion(dto)) return Completable.complete();
        MessageEntity server = toEntity(dto, conversationId);
        if (server == null) return Completable.complete();
        return messageDao.byId(server.getId()).map(Optional::of).defaultIfEmpty(Optional.empty())
                .flatMapCompletable(rowOpt -> {
                    if (rowOpt.isEmpty()) return messageDao.upsert(server);
                    MessageEntity row = rowOpt.get();
                    if (row.getGeneration() > 0 || row.getDeletedAtEpochMs() != null) return Completable.complete();
                    long editedAt = server.getEditedAtEpochMs() != null
                            ? server.getEditedAtEpochMs() : System.currentTimeMillis();
                    MessageEntity updated = copyMessage(row, server.getContent(), row.getAttachmentsJson(),
                            editedAt, row.getDeletedAtEpochMs(), row.getReplyToSnippet(),
                            server.getMentionsJson(), server.isMentionAll());
                    Completable write = sameMessage(updated, row) ? Completable.complete() : messageDao.update(updated);
                    return write.andThen(refreshLastMessagePreview(updated));
                });
    }

    /**
     * Applies MESSAGE_DELETED as a tombstone, removing reaction and pin rows.
     * Duplicate broadcasts retain the first deletion timestamp.
     */
    private Completable onMessageDeleted(ChatEvent.MessageDeleted event) {
        String messageId = event.getMessageId();
        String conversationId = event.getConversationId();
        if (messageId == null || conversationId == null) return Completable.complete();
        if (syncEngine != null) {
            boolean versioned = event.getChangeVersion() != null || event.getGeneration() != null;
            if (versioned && (event.getChangeVersion() == null || event.getGeneration() == null)) {
                return Completable.complete();
            }
            return syncEngine.applyServerDelete(messageId, conversationId,
                    versioned ? event.getChangeVersion() : 0, versioned ? event.getGeneration() : 0,
                    Optional.ofNullable(TimeAndJwt.isoToEpochMsOrNull(event.getDeletedAt()))
                            .orElse(System.currentTimeMillis()))
                    .andThen(messageDao.byId(messageId).doOnSuccess(row -> {
                        if (row.getDeletedAtEpochMs() != null && pendingDeleteIds.contains(messageId)) {
                            confirmedDeleteIds.add(messageId);
                        }
                    }).ignoreElement());
        }
        if (event.getChangeVersion() != null || event.getGeneration() != null) return Completable.complete();
        if (pendingDeleteIds.contains(messageId)) confirmedDeleteIds.add(messageId);
        long deletedAt = Optional.ofNullable(TimeAndJwt.isoToEpochMsOrNull(event.getDeletedAt()))
                .orElse(System.currentTimeMillis());
        Completable update = messageDao.byId(messageId).flatMapCompletable(row -> {
            if (!conversationId.equals(row.getConversationId())) return Completable.complete();
            Completable write = row.getDeletedAtEpochMs() == null
                    ? messageDao.update(copyMessage(row, "", null, row.getEditedAtEpochMs(), deletedAt,
                            row.getReplyToSnippet()))
                    : Completable.complete();
            return write.andThen(isLastMessage(row).flatMapCompletable(last -> last
                    ? conversationDao.markLastMessageDeleted(conversationId) : Completable.complete()));
        });
        Completable legacyDelete = update.andThen(reactionDao.deleteForMessage(messageId))
                .andThen(pinDao.delete(conversationId, messageId))
                .andThen(messageDao.clearReplySnippets(messageId));
        return messageDao.byId(messageId).map(row -> row.getGeneration() > 0).defaultIfEmpty(false)
                .flatMapCompletable(versioned -> versioned ? Completable.complete() : legacyDelete);
    }

    private void scheduleRateLimitRetry() {
        synchronized (rateLimitRetryLock) {
            if (rateLimitRetry != null && !rateLimitRetry.isDisposed()) return;
            rateLimitRetry = timerScheduler.scheduleDirect(() -> {
                synchronized (rateLimitRetryLock) { rateLimitRetry = null; }
                Disposable disposable = flushOutbox().subscribe(() -> {}, RxJavaPlugins::onError);
                subscriptions.add(disposable);
            }, RATE_LIMIT_RETRY_DELAY_MS, TimeUnit.MILLISECONDS);
            subscriptions.add(rateLimitRetry);
        }
    }

    private Completable resyncOnReconnect() {
        Completable sync = syncEngine != null ? syncEngine.sync().onErrorComplete() : Completable.complete();
        return sync.andThen(flushOutbox()).andThen(Maybe.fromCallable(activeConversation::get)
                .flatMapCompletable(conversationId -> resyncForward(conversationId)
                        .andThen(messageDao.maxSeq(conversationId)
                                .flatMapCompletable(seq -> sendRead(conversationId, seq)))
                        .andThen(refreshPins(conversationId).ignoreElement())));
    }

    /**
     * Replaces the stored reaction summary. Events can arrive before their
     * message row because reactions are keyed by message id and joined at render.
     */
    private Completable onReactionUpdated(ChatEvent.ReactionUpdated event) {
        if (event.getMessageId() == null || event.getConversationId() == null) return Completable.complete();
        String messageId = event.getMessageId();
        String conversationId = event.getConversationId();
        return currentUserId().map(Optional::of).defaultIfEmpty(Optional.empty()).flatMapCompletable(myIdOpt -> {
            List<MessageReactionEntity> rows = new ArrayList<>();
            for (ReactionSummaryDto summary : event.getReactions()) {
                MessageReactionEntity row = toReactionEntity(summary, messageId, conversationId, myIdOpt.orElse(null));
                if (row != null) rows.add(row);
            }
            return reactionDao.replaceForMessage(messageId, rows);
        });
    }

    /** Upserts a pin on {@code pinned=true} and removes it on {@code false}. */
    private Completable onPinUpdated(ChatEvent.PinUpdated event) {
        if (event.getMessageId() == null || event.getConversationId() == null || event.getPinned() == null) {
            return Completable.complete();
        }
        if (event.getPinned()) {
            return pinDao.upsert(new PinnedMessageEntity(event.getConversationId(), event.getMessageId(),
                    System.currentTimeMillis()));
        }
        return pinDao.delete(event.getConversationId(), event.getMessageId());
    }

    /** Flips the local reaction and durably queues the desired server state. */
    public Completable toggleReaction(String messageId, String conversationId, String emoji) {
        return operationTracker.track(Completable.fromAction(() -> {
            requireOfflineOutbox();
            AtomicReference<Boolean> schedule = new AtomicReference<>(false);
            appDatabase.runInTransaction(() -> {
                List<MessageReactionEntity> before = offlineOutboxDao.getReactionsBlocking(messageId);
                MessageReactionEntity existing = reactionForEmoji(before, emoji);
                boolean wasReacted = existing != null && existing.getReactedByMe();
                int previousCount = existing == null ? 0 : existing.getCount();
                boolean desired = !wasReacted;
                List<MessageReactionEntity> optimistic = toggledCopy(
                        before, messageId, conversationId, emoji);
                QueuedInteraction previous = latestInteractionBlocking(
                        messageId, conversationId, emoji, true);
                long createdAt = nextOfflineActionCreatedAtBlocking();

                if (previous != null && isUnleased(previous.row)
                        && previous.action.desiredState() != desired) {
                    offlineOutboxDao.deleteByIdBlocking(previous.row.getId());
                    replaceReactionsBlocking(messageId, optimistic);
                    return;
                }

                boolean stateBefore = previous == null ? wasReacted : previous.action.desiredState();
                int countBefore = previous == null ? previousCount : reactionCountAfter(previous.action);
                String actionType = desired
                        ? OfflineOutboxAction.REACTION_ADD : OfflineOutboxAction.REACTION_REMOVE;
                OfflineOutboxAction action = newOfflineAction(actionType, messageId,
                        conversationId, emoji, createdAt, stateBefore, countBefore, 0L);
                replaceReactionsBlocking(messageId, optimistic);
                insertOfflineActionBlocking(action);
                schedule.set(true);
            });
            if (schedule.get() && offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
        }).subscribeOn(Schedulers.io()));
    }

    /** One set endpoint dispatches a persisted action; the idempotency key never changes. */
    public Single<ApiResult<?>> dispatchOfflineAction(OfflineOutboxEntity item) {
        try {
            OfflineOutboxAction action = OfflineOutboxAction.fromJson(item.getPayloadJson(), moshi);
            if (!item.getActionType().equals(action.getActionType())
                    || !item.getIdempotencyKey().equals(action.getIdempotencyKey())
                    || item.getCreatedAtEpochMs() != action.getCreatedAt()) {
                return Single.error(new IOException("offline outbox payload does not match row"));
            }
            return operationTracker.track(offlineActionApi.dispatch(action));
        } catch (IOException | RuntimeException invalidPayload) {
            return Single.error(new IOException("invalid offline outbox payload", invalidPayload));
        }
    }

    /** Re-encodes a persisted action with the next attempt count, preserving its idempotency key. */
    public String payloadWithAttemptCount(OfflineOutboxEntity item, int attempts) throws IOException {
        OfflineOutboxAction action = OfflineOutboxAction.fromJson(item.getPayloadJson(), moshi);
        return action.withAttemptCount(attempts).toJson(moshi);
    }

    /** Marks a terminal action failure and restores/rebases local state atomically. */
    public Completable failOfflineAction(OfflineOutboxEntity item, ApiError error) {
        return operationTracker.track(Completable.fromAction(() -> {
            requireOfflineOutbox();
            AtomicReference<Boolean> changed = new AtomicReference<>(false);
            appDatabase.runInTransaction(() -> {
                OfflineOutboxEntity current = offlineOutboxDao.findByIdBlocking(item.getId());
                if (current == null || !com.nexachat.core.database.OutboxState.IN_PROGRESS
                        .equals(current.getState())) return;
                OfflineOutboxAction action = null;
                try {
                    action = OfflineOutboxAction.fromJson(current.getPayloadJson(), moshi);
                } catch (IOException ignored) {
                    // A corrupt action cannot safely mutate a reaction or pin row.
                }
                if (offlineOutboxDao.markFailedBlocking(current.getId(), System.currentTimeMillis()) == 0) {
                    return;
                }
                if (action != null) rebaseAfterFailureBlocking(action);
                changed.set(true);
            });
            if (changed.get()) interactionEvents.onNext(error);
        }).subscribeOn(Schedulers.io()));
    }

    private void rebaseAfterFailureBlocking(OfflineOutboxAction failed) {
        boolean state = failed.getStateBefore();
        int count = failed.getReactionCountBefore();
        long pinnedAt = failed.getPinnedAtBefore();
        for (OfflineOutboxEntity queued : offlineOutboxDao.getActiveInteractionsBlocking()) {
            if (!isActive(queued) || queued.getCreatedAtEpochMs() <= failed.getCreatedAt()) continue;
            OfflineOutboxAction action;
            try {
                action = OfflineOutboxAction.fromJson(queued.getPayloadJson(), moshi);
            } catch (IOException ignored) {
                continue;
            }
            if (!sameTarget(action, failed)) continue;
            OfflineOutboxAction rebased = action.withBeforeState(state, count, pinnedAt);
            if (action.desiredState() == state) {
                offlineOutboxDao.deleteByIdBlocking(queued.getId());
                continue;
            }
            try {
                offlineOutboxDao.updatePayloadBlocking(queued.getId(), rebased.toJson(moshi));
            } catch (IOException ignored) {
                continue;
            }
            if (action.isReaction()) {
                count = Math.max(0, count + (action.desiredState() ? 1 : -1));
            }
            state = action.desiredState();
            pinnedAt = OfflineOutboxAction.PIN.equals(action.getActionType())
                    ? action.getCreatedAt() : 0L;
        }
        if (failed.isReaction()) {
            List<MessageReactionEntity> current = offlineOutboxDao.getReactionsBlocking(failed.getMessageId());
            List<MessageReactionEntity> restored = new ArrayList<>();
            for (MessageReactionEntity row : current) {
                if (!failed.getEmoji().equals(row.getEmoji())) restored.add(row);
            }
            if (count > 0) restored.add(new MessageReactionEntity(failed.getMessageId(),
                    failed.getConversationId(), failed.getEmoji(), count, state));
            replaceReactionsBlocking(failed.getMessageId(), restored);
        } else if (state) {
            offlineOutboxDao.insertPinBlocking(new PinnedMessageEntity(failed.getConversationId(),
                    failed.getMessageId(), pinnedAt > 0L ? pinnedAt : failed.getCreatedAt()));
        } else {
            offlineOutboxDao.deletePinBlocking(failed.getConversationId(), failed.getMessageId());
        }
    }

    private OfflineOutboxAction newOfflineAction(String actionType, String messageId,
            String conversationId, @Nullable String emoji, long createdAt,
            boolean stateBefore, int reactionCountBefore, long pinnedAtBefore) {
        String key = UUID.randomUUID().toString();
        return new OfflineOutboxAction(actionType, messageId, conversationId, emoji,
                key, createdAt, 0, stateBefore, reactionCountBefore, pinnedAtBefore);
    }

    private void insertOfflineActionBlocking(OfflineOutboxAction action) {
        try {
            String json = action.toJson(moshi);
            offlineOutboxDao.insertBlocking(new OfflineOutboxEntity(
                    UUID.randomUUID().toString(), action.getIdempotencyKey(), action.getActionType(),
                    json, com.nexachat.core.database.OutboxState.PENDING, 0,
                    action.getCreatedAt(), 0L));
        } catch (IOException failure) {
            throw new IllegalStateException("could not encode offline outbox action", failure);
        }
    }

    private long nextOfflineActionCreatedAtBlocking() {
        long lastCreatedAt = offlineOutboxDao.maxCreatedAtBlocking();
        return Math.max(System.currentTimeMillis(), lastCreatedAt + 1L);
    }

    private QueuedInteraction latestInteractionBlocking(String messageId, String conversationId,
            @Nullable String emoji, boolean reaction) {
        QueuedInteraction latest = null;
        for (OfflineOutboxEntity row : offlineOutboxDao.getActiveInteractionsBlocking()) {
            if (!isActive(row)) continue;
            try {
                OfflineOutboxAction action = OfflineOutboxAction.fromJson(row.getPayloadJson(), moshi);
                if (sameTarget(action, messageId, conversationId, emoji, reaction)
                        && (latest == null || action.getCreatedAt() > latest.action.getCreatedAt())) {
                    latest = new QueuedInteraction(row, action);
                }
            } catch (IOException ignored) {
                // Leave malformed rows for the dispatcher to mark as failed.
            }
        }
        return latest;
    }

    private void replaceReactionsBlocking(String messageId, List<MessageReactionEntity> rows) {
        offlineOutboxDao.deleteReactionsBlocking(messageId);
        if (!rows.isEmpty()) offlineOutboxDao.insertReactionsBlocking(rows);
    }

    private static MessageReactionEntity reactionForEmoji(List<MessageReactionEntity> rows, String emoji) {
        for (MessageReactionEntity row : rows) if (emoji.equals(row.getEmoji())) return row;
        return null;
    }

    private static int reactionCountAfter(OfflineOutboxAction action) {
        if (action.desiredState() == action.getStateBefore()) return action.getReactionCountBefore();
        return Math.max(0, action.getReactionCountBefore() + (action.desiredState() ? 1 : -1));
    }

    private static boolean isActive(OfflineOutboxEntity row) {
        String state = row.getState();
        return com.nexachat.core.database.OutboxState.PENDING.equals(state)
                || com.nexachat.core.database.OutboxState.SENDING.equals(state)
                || com.nexachat.core.database.OutboxState.IN_PROGRESS.equals(state);
    }

    private static boolean isUnleased(OfflineOutboxEntity row) {
        return com.nexachat.core.database.OutboxState.PENDING.equals(row.getState())
                || com.nexachat.core.database.OutboxState.SENDING.equals(row.getState());
    }

    private static boolean sameTarget(OfflineOutboxAction left, OfflineOutboxAction right) {
        return sameTarget(left, right.getMessageId(), right.getConversationId(),
                right.getEmoji(), right.isReaction());
    }

    private static boolean sameTarget(OfflineOutboxAction action, String messageId,
            String conversationId, @Nullable String emoji, boolean reaction) {
        return action.getMessageId().equals(messageId)
                && action.getConversationId().equals(conversationId)
                && action.isReaction() == reaction
                && (!reaction || Objects.equals(action.getEmoji(), emoji));
    }

    private void requireOfflineOutbox() {
        if (appDatabase == null || offlineOutboxDao == null || offlineActionApi == null) {
            throw new IllegalStateException("offline outbox dependencies are unavailable");
        }
    }

    private static final class QueuedInteraction {
        final OfflineOutboxEntity row;
        final OfflineOutboxAction action;
        QueuedInteraction(OfflineOutboxEntity row, OfflineOutboxAction action) {
            this.row = row;
            this.action = action;
        }
    }

    private ReactionUpdateDtoBox optionalReactionPayload(Object body) {
        try {
            if (body == null) return new ReactionUpdateDtoBox(null);
            return new ReactionUpdateDtoBox(((com.nexachat.core.network.dto.ReactionUpdateDto) body).getReactions());
        } catch (ClassCastException ignored) {
            return new ReactionUpdateDtoBox(null);
        }
    }

    /** Returns an optimistic copy of {@code before} with the current user's emoji flipped. */
    private List<MessageReactionEntity> toggledCopy(List<MessageReactionEntity> before,
            String messageId, String conversationId, String emoji) {
        MessageReactionEntity existing = null;
        for (MessageReactionEntity row : before) if (emoji.equals(row.getEmoji())) { existing = row; break; }
        List<MessageReactionEntity> result = new ArrayList<>();
        if (existing != null && existing.getReactedByMe()) {
            int remaining = existing.getCount() - 1;
            for (MessageReactionEntity row : before) {
                if (!emoji.equals(row.getEmoji())) result.add(row);
                else if (remaining > 0) result.add(new MessageReactionEntity(messageId, conversationId,
                        emoji, remaining, false));
            }
        } else {
            for (MessageReactionEntity row : before) {
                if (emoji.equals(row.getEmoji())) continue;
                result.add(row);
            }
            result.add(new MessageReactionEntity(messageId, conversationId, emoji,
                    existing == null ? 1 : existing.getCount() + 1, true));
        }
        return result;
    }

    /**
     * Refreshes pins from GET /pins. Tolerates documented response spellings
     * and writes the complete set through Room.
     */
    public Single<Result<Unit>> refreshPins(String conversationId) {
        return operationTracker.track(call(messageApi.getPins(conversationId)).<Result<Unit>>flatMap(result -> {
            if (!(result instanceof Result.Success<?> success)) return Single.just(Result.cast(result));
            try {
                String body = ((ResponseBody) success.getValue()).string();
                PinsBody parsed = parsePinsBody(conversationId, body);
                Completable embedded = parsed.embedded.isEmpty() ? Completable.complete()
                        : messageDao.upsertAll(mapEntities(parsed.embedded, conversationId));
                return embedded.andThen(pinDao.replaceForConversation(conversationId, parsed.pins))
                        .andThen(Single.just(new Result.Success<>(Unit.INSTANCE)));
            } catch (IOException | RuntimeException error) {
                return Single.just(Result.failure(new ApiError.Network("body read failed")));
            }
        }).subscribeOn(Schedulers.io()));
    }

    /** Optimistically pins a message and queues the desired state in the same Room transaction. */
    public Completable pinMessage(String conversationId, String messageId) {
        return operationTracker.track(setPinState(conversationId, messageId, true));
    }

    /** Optimistically removes a pin and queues the desired state in the same Room transaction. */
    public Completable unpinMessage(String conversationId, String messageId) {
        return operationTracker.track(setPinState(conversationId, messageId, false));
    }

    private Completable setPinState(String conversationId, String messageId, boolean desired) {
        return Completable.fromAction(() -> {
            requireOfflineOutbox();
            AtomicReference<Boolean> schedule = new AtomicReference<>(false);
            appDatabase.runInTransaction(() -> {
                PinnedMessageEntity current = offlineOutboxDao.findPinBlocking(conversationId, messageId);
                boolean wasPinned = current != null;
                QueuedInteraction previous = latestInteractionBlocking(
                        messageId, conversationId, null, false);
                if (wasPinned == desired) return;
                long createdAt = nextOfflineActionCreatedAtBlocking();
                if (previous != null && isUnleased(previous.row)
                        && previous.action.desiredState() != desired) {
                    offlineOutboxDao.deleteByIdBlocking(previous.row.getId());
                    writePinStateBlocking(conversationId, messageId, desired, createdAt);
                    return;
                }
                boolean stateBefore = previous == null ? wasPinned : previous.action.desiredState();
                long pinnedAtBefore = previous == null
                        ? (current == null ? 0L : current.getPinnedAt())
                        : (previous.action.desiredState() ? previous.action.getCreatedAt() : 0L);
                String actionType = desired ? OfflineOutboxAction.PIN : OfflineOutboxAction.UNPIN;
                OfflineOutboxAction action = newOfflineAction(actionType, messageId,
                        conversationId, null, createdAt, stateBefore, 0, pinnedAtBefore);
                writePinStateBlocking(conversationId, messageId, desired, createdAt);
                insertOfflineActionBlocking(action);
                schedule.set(true);
            });
            if (schedule.get() && offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
        }).subscribeOn(Schedulers.io());
    }

    private void writePinStateBlocking(
            String conversationId, String messageId, boolean pinned, long pinnedAt) {
        if (pinned) {
            offlineOutboxDao.insertPinBlocking(new PinnedMessageEntity(
                    conversationId, messageId, pinnedAt));
        } else {
            offlineOutboxDao.deletePinBlocking(conversationId, messageId);
        }
    }

    /** Forward resync pages until the server reports no further history. */
    public Completable resyncForward(String conversationId) {
        return operationTracker.track(messageDao.maxSeq(conversationId).flatMapCompletable(afterSeq -> {
            if (afterSeq <= 0L) return refreshHistory(conversationId).ignoreElement();
            return resyncForwardPage(conversationId, afterSeq);
        }).subscribeOn(Schedulers.io()));
    }

    private Completable resyncForwardPage(String conversationId, long afterSeq) {
        return call(messageApi.getMessages(conversationId, null, afterSeq, MessageApi.DEFAULT_PAGE_SIZE))
                .flatMapCompletable(result -> {
                    if (!(result instanceof Result.Success<?> success)) return Completable.complete();
                    MessagePageDto page = (MessagePageDto) success.getValue();
                    return storeHistoryItems(conversationId, page.getItems()).andThen(Single.fromCallable(() -> {
                        long lastSeq = afterSeq;
                        for (MessageDto dto : page.getItems()) {
                            MessageEntity entity = toEntity(dto, conversationId);
                            if (entity != null) lastSeq = Math.max(lastSeq, entity.getSeq());
                        }
                        return lastSeq;
                    })).flatMapCompletable(lastSeq -> !page.getHasMore() || lastSeq <= afterSeq
                            ? Completable.complete() : resyncForwardPage(conversationId, lastSeq));
                });
    }

    /** Resets process-local account state after logout or the next successful login. */
    private void resetSessionState() {
        lastMarkedRead.clear();
        activeConversation.set(null);
        removedConversations.clear();
        pendingDeleteIds.clear();
        confirmedDeleteIds.clear();
        keysetPauseNotified.clear();
        tokenToUser = null;
        lastOutboxCreatedAt.set(0L);
        Disposable retry = rateLimitRetry;
        if (retry != null) retry.dispose();
        rateLimitRetry = null;
    }

    /** Access-token subject, memoized until the token changes. */
    public Maybe<String> currentUserId() {
        return tokenStore.readTokens().flatMap(tokens -> {
            String token = tokens.getAccessToken();
            TokenUser cached = tokenToUser;
            if (cached != null && cached.token.equals(token)) return Maybe.just(cached.userId);
            String userId = TimeAndJwt.userIdFromJwt(token, moshi);
            if (userId == null || userId.isBlank()) return Maybe.empty();
            tokenToUser = new TokenUser(token, userId);
            return Maybe.just(userId);
        }).subscribeOn(Schedulers.io());
    }

    public Single<Boolean> isMine(@Nullable String senderId) {
        if (senderId == null) return Single.just(false);
        return currentUserId().map(senderId::equals).defaultIfEmpty(false);
    }

    /** Builds the render model from a persisted message and its reaction rows. */
    private ChatMessage toChatMessage(MessageEntity row, @Nullable String myId, List<ReactionChip> reactions) {
        // An expired row that the server sweep has not tombstoned yet renders as
        // a tombstone locally so its content cannot linger on screen.
        boolean expired = row.getDeletedAtEpochMs() == null
                && row.isExpired(System.currentTimeMillis());
        Long deletedAt = row.getDeletedAtEpochMs() != null
                ? row.getDeletedAtEpochMs() : expired ? row.getExpiresAtEpochMs() : null;
        return new ChatMessage(row.getId(), row.getConversationId(), row.getSeq(), row.getSenderId(),
                row.getSenderDisplayName(), row.getType(), expired ? "" : row.getContent(),
                row.getReplyToId(), row.getReplyToSenderName(), row.getReplyToSnippet(),
                row.getCreatedAt(), row.getClientMessageId(), DeliveryStatus.SENT,
                Objects.equals(row.getSenderId(), myId),
                expired ? Collections.emptyList() : attachments(row.getAttachmentsJson()),
                expired ? Collections.emptyList() : reactions, row.getEditedAtEpochMs(),
                deletedAt, MessageMentionCodec.decode(row.getMentionsJson()),
                row.isMentionAll(), row.isEncrypted(), row.isDecryptFailed(),
                row.isReplyToEncrypted(), false, row.getExpiresAtEpochMs());
    }

    private ChatMessage toChatMessage(OutboxEntity row) {
        boolean pausedRefusal = OutboxState.FAILED_PAUSED.equals(row.getState());
        boolean awaitingUpload = OutboxState.WAITING_UPLOAD.equals(row.getState())
                || OutboxState.FAILED_UPLOAD.equals(row.getState());
        return new ChatMessage(row.getClientMessageId(), row.getConversationId(), null, "", null,
                awaitingUpload ? MessageDto.TYPE_TEXT : row.getType(), row.getContent(), row.getReplyToId(),
                null, null, row.getCreatedAt(),
                row.getClientMessageId(), pausedRefusal || OutboxState.FAILED.equals(row.getState())
                        || OutboxState.FAILED_UPLOAD.equals(row.getState())
                        || OutboxState.FAILED_UPLOAD_SEND.equals(row.getState())
                        ? DeliveryStatus.FAILED : DeliveryStatus.SENDING,
                true, awaitingUpload ? Collections.emptyList() : attachments(row.getAttachmentsJson()),
                Collections.emptyList(), null, null,
                MessageMentionCodec.decode(row.getMentionsJson()), row.isMentionAll(),
                false, false, false, pausedRefusal, null, stagedAttachmentRejection(row));
    }

    private ChatMessage pinStub(PinnedMessageEntity pin) {
        return new ChatMessage(pin.getMessageId(), pin.getConversationId(), null, "", null,
                MessageDto.TYPE_TEXT, null, null, null, null, pin.getPinnedAt(), null,
                DeliveryStatus.SENT, false, Collections.emptyList(), Collections.emptyList(), null, null);
    }

    @Nullable
    private MessageEntity toEntity(MessageDto dto, @Nullable String fallbackConversationId) {
        String conversationId = firstNonNull(dto.getConversationId(), fallbackConversationId);
        if (conversationId == null) return null;
        boolean deleted = dto.getDeletedAt() != null && !dto.getDeletedAt().isBlank();
        String attachmentsJson = null;
        if (!deleted && !dto.getAttachments().isEmpty()) {
            try { attachmentsJson = attachmentsAdapter.toJson(dto.getAttachments()); }
            catch (RuntimeException ignored) { attachmentsJson = null; }
        }
        E2eeMessageMapping.Resolved resolved = deleted
                ? new E2eeMessageMapping.Resolved("", false, false)
                : E2eeMessageMapping.resolve(dto, conversationId, null, e2eeSession);
        boolean replyToEncrypted = E2eeMessageMapping.replyTargetEncrypted(dto.getReplyTo());
        return new MessageEntity(dto.getId(), conversationId, dto.getSeq() == null ? 0L : dto.getSeq(),
                Optional.ofNullable(dto.getResolvedSenderId()).orElse(""), dto.getResolvedSenderName(),
                dto.getResolvedType(), deleted ? "" : resolved.content(), dto.getClientMessageId(),
                dto.getResolvedReplyToId(), dto.getReplyTo() == null ? null : dto.getReplyTo().getResolvedSenderName(),
                dto.getReplyTo() == null || replyToEncrypted ? null : dto.getReplyTo().getResolvedSnippet(),
                TimeAndJwt.isoToEpochMs(dto.getCreatedAt()), attachmentsJson,
                TimeAndJwt.isoToEpochMsOrNull(dto.getEditedAt()), TimeAndJwt.isoToEpochMsOrNull(dto.getDeletedAt()),
                deleted ? "[]" : MessageMentionCodec.encode(dto.getMentions()),
                !deleted && dto.isMentionAll(),
                dto.getChangeVersion() == null ? 0 : dto.getChangeVersion(),
                dto.getGeneration() == null ? 0 : dto.getGeneration(),
                resolved.encrypted(), resolved.decryptFailed(), replyToEncrypted,
                TimeAndJwt.isoToEpochMsOrNull(dto.getExpiresAt()));
    }

    /** Parses attachmentsJson; missing, blank, or malformed data becomes an empty list. */
    private List<AttachmentDto> attachments(@Nullable String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            List<AttachmentDto> parsed = attachmentsAdapter.fromJson(json);
            return parsed == null ? Collections.emptyList() : parsed;
        } catch (IOException | RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    @Nullable
    /**
     * Converts a REST or realtime summary to a Room row. Explicit reactedByMe
     * wins; otherwise userIds is used when the current user id is known.
     */
    private MessageReactionEntity toReactionEntity(ReactionSummaryDto summary, String messageId,
            String conversationId, @Nullable String myId) {
        String emoji = summary.getEmoji();
        if (emoji == null || emoji.isBlank()) return null;
        Integer count = summary.getCount();
        Boolean reactedByMe = summary.getReactedByMe();
        if (reactedByMe == null) reactedByMe = summary.getByMe();
        if (reactedByMe == null) reactedByMe = myId != null && summary.getUserIds().contains(myId);
        return new MessageReactionEntity(messageId, conversationId, emoji,
                Math.max(0, count == null ? summary.getUserIds().size() : count), reactedByMe);
    }

    private ReactionChip toChip(MessageReactionEntity row) {
        return new ReactionChip(row.getEmoji(), row.getCount(), row.getReactedByMe());
    }

    /**
     * Parses GET /pins variants into rows, preserving wire order through
     * descending pinnedAt timestamps for deterministic banner ordering.
     */
    private PinsBody parsePinsBody(String conversationId, String body) throws IOException {
        Object parsed = anyAdapter.fromJson(body);
        List<?> entries;
        if (parsed instanceof List<?> list) {
            entries = list;
        } else if (parsed instanceof Map<?, ?> map) {
            List<?> found = null;
            for (String key : PIN_LIST_KEYS) if (map.get(key) instanceof List<?> list) { found = list; break; }
            if (found == null) {
                for (Object value : map.values()) if (value instanceof List<?> list) { found = list; break; }
            }
            if (found == null) return new PinsBody(Collections.emptyList(), Collections.emptyList());
            entries = found;
        } else {
            return new PinsBody(Collections.emptyList(), Collections.emptyList());
        }
        long now = System.currentTimeMillis();
        List<PinnedMessageEntity> pins = new ArrayList<>();
        List<MessageDto> embedded = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Object entry = entries.get(i);
            String id = pinMessageIdOf(entry);
            if (id != null) pins.add(new PinnedMessageEntity(conversationId, id, now - i));
            if (entry instanceof Map<?, ?> map && map.containsKey("message")) {
                try {
                    MessageDto dto = messageAdapter.fromJsonValue(map.get("message"));
                    if (dto != null) embedded.add(dto);
                } catch (RuntimeException ignored) {
                    // Ignore malformed embedded rows, while retaining valid pin ids.
                }
            }
        }
        return new PinsBody(pins, embedded);
    }

    @Nullable
    /** Extracts a pin id from a bare string or an object containing the id. */
    private String pinMessageIdOf(Object entry) {
        if (entry instanceof String value) return value.isBlank() ? null : value;
        if (!(entry instanceof Map<?, ?> map)) return null;
        Object value = map.get("messageId");
        if (!(value instanceof String)) value = map.get("id");
        if (value instanceof String id) return id;
        Object message = map.get("message");
        if (message instanceof Map<?, ?> nested) {
            value = nested.get("id");
            if (!(value instanceof String)) value = nested.get("messageId");
            if (value instanceof String id) return id;
        }
        return null;
    }

    /**
     * Adapts the shared network result into the repository Result contract.
     * Retrofit and mapping work remain cancellable through the returned Single.
     */
    /**
     * Adapts safeApiCall into the repository Result contract. Empty successful
     * bodies can surface as an erased cast later, so they become a typed
     * unexpected-empty-body failure instead of escaping the stream.
     */
    private <T> Single<Result<T>> call(Call<T> call) {
        return ApiResult.safeApiCall(call)
                .doOnSuccess(result ->
                        restReachabilityEvents.onNext(!(result instanceof ApiResult.NetworkError<?>)))
                .<Result<T>>map(result -> {
            if (result instanceof ApiResult.Success<?> success) {
                @SuppressWarnings("unchecked") T body = (T) success.getBody();
                return new Result.Success<>(body);
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                return Result.failure(ApiError.from(http.getStatus(), http.getErrorCode()));
            }
            ApiResult.NetworkError<?> network = (ApiResult.NetworkError<?>) result;
            return Result.failure(new ApiError.Network(network.getCause().getMessage()));
        }).onErrorReturn(error -> {
            Exceptions.throwIfFatal(error);
            return Result.failure(error instanceof ClassCastException
                    ? new ApiError.Unknown("UNEXPECTED_EMPTY_BODY")
                    : new ApiError.Network(error.getMessage()));
        }).subscribeOn(Schedulers.io());
    }

    private void collectInBackground(Completable stream) {
        Disposable disposable = stream.subscribeOn(Schedulers.io()).subscribe(() -> {}, RxJavaPlugins::onError);
        subscriptions.add(disposable);
    }

    /** Reports a routed-item failure so a transient error cannot kill a realtime pump. */
    private boolean reportPumpError(Throwable error) {
        RxJavaPlugins.onError(error);
        return true;
    }

    private void scheduleDetached(Completable cleanup) {
        Disposable disposable = operationTracker.track(cleanup)
                .subscribeOn(Schedulers.io()).subscribe(() -> {}, RxJavaPlugins::onError);
        subscriptions.add(disposable);
    }

    /** Stops repository-owned realtime subscriptions and any delayed retry. */
    public void dispose() {
        subscriptions.dispose();
        Disposable retry = rateLimitRetry;
        if (retry != null) retry.dispose();
    }

    private static String firstNonNull(@Nullable String first, @Nullable String second) {
        return first != null ? first : second;
    }

    private static boolean samePin(PinnedMessageEntity left, PinnedMessageEntity right) {
        return left.getConversationId().equals(right.getConversationId())
                && left.getMessageId().equals(right.getMessageId()) && left.getPinnedAt() == right.getPinnedAt();
    }

    private static boolean sameMessage(MessageEntity left, MessageEntity right) {
        return Objects.equals(left.getId(), right.getId())
                && Objects.equals(left.getConversationId(), right.getConversationId())
                && left.getSeq() == right.getSeq() && Objects.equals(left.getSenderId(), right.getSenderId())
                && Objects.equals(left.getSenderDisplayName(), right.getSenderDisplayName())
                && Objects.equals(left.getType(), right.getType()) && Objects.equals(left.getContent(), right.getContent())
                && Objects.equals(left.getClientMessageId(), right.getClientMessageId())
                && Objects.equals(left.getReplyToId(), right.getReplyToId())
                && Objects.equals(left.getReplyToSenderName(), right.getReplyToSenderName())
                && Objects.equals(left.getReplyToSnippet(), right.getReplyToSnippet())
                && left.getCreatedAt() == right.getCreatedAt()
                && Objects.equals(left.getAttachmentsJson(), right.getAttachmentsJson())
                && Objects.equals(left.getEditedAtEpochMs(), right.getEditedAtEpochMs())
                && Objects.equals(left.getDeletedAtEpochMs(), right.getDeletedAtEpochMs())
                && Objects.equals(left.getMentionsJson(), right.getMentionsJson())
                && left.isMentionAll() == right.isMentionAll()
                && left.getChangeVersion() == right.getChangeVersion()
                && left.getGeneration() == right.getGeneration();
    }

    private static MessageEntity copyMessage(MessageEntity source, @Nullable String content,
            @Nullable String attachmentsJson, @Nullable Long editedAtEpochMs,
            @Nullable Long deletedAtEpochMs, @Nullable String replyToSnippet) {
        return copyMessage(source, content, attachmentsJson, editedAtEpochMs, deletedAtEpochMs,
                replyToSnippet, deletedAtEpochMs == null ? source.getMentionsJson() : "[]",
                deletedAtEpochMs == null && source.isMentionAll());
    }

    private static MessageEntity copyMessage(MessageEntity source, @Nullable String content,
            @Nullable String attachmentsJson, @Nullable Long editedAtEpochMs,
            @Nullable Long deletedAtEpochMs, @Nullable String replyToSnippet,
            String mentionsJson, boolean mentionAll) {
        return new MessageEntity(source.getId(), source.getConversationId(), source.getSeq(),
                source.getSenderId(), source.getSenderDisplayName(), source.getType(), content,
                source.getClientMessageId(), source.getReplyToId(), source.getReplyToSenderName(),
                replyToSnippet, source.getCreatedAt(), attachmentsJson, editedAtEpochMs, deletedAtEpochMs,
                mentionsJson, mentionAll, source.getChangeVersion(), source.getGeneration(),
                source.isEncrypted(), source.isDecryptFailed(), source.isReplyToEncrypted(),
                source.getExpiresAtEpochMs());
    }

    private List<MessageEntity> mapEntities(List<MessageDto> dtos, String conversationId) {
        List<MessageEntity> entities = new ArrayList<>(dtos.size());
        for (MessageDto dto : dtos) {
            MessageEntity entity = toEntity(dto, conversationId);
            if (entity != null) entities.add(entity);
        }
        return entities;
    }

    private static final class TokenUser {
        final String token;
        final String userId;
        TokenUser(String token, String userId) { this.token = token; this.userId = userId; }
    }
    private static final class DeleteRollback {
        final MessageEntity before;
        final MessageEntity optimistic;
        final List<MessageReactionEntity> reactions;
        @Nullable final PinnedMessageEntity pin;
        final boolean wasLast;
        DeleteRollback(MessageEntity before, MessageEntity optimistic, List<MessageReactionEntity> reactions,
                @Nullable PinnedMessageEntity pin, boolean wasLast) {
            this.before = before; this.optimistic = optimistic; this.reactions = reactions;
            this.pin = pin; this.wasLast = wasLast;
        }
    }
    private static final class HistoryReactions {
        final MessageDto dto;
        final MessageEntity row;
        HistoryReactions(MessageDto dto, MessageEntity row) { this.dto = dto; this.row = row; }
    }
    private static final class MessageSnapshot {
        final List<MessageEntity> messages;
        final List<OutboxEntity> pending;
        final List<MessageReactionEntity> reactions;
        final Set<String> hiddenIds;
        final String ownerUserId;
        MessageSnapshot(List<MessageEntity> messages, List<OutboxEntity> pending,
                List<MessageReactionEntity> reactions, String ownerUserId) {
            this(messages, pending, reactions, ownerUserId, Collections.emptySet());
        }
        MessageSnapshot(List<MessageEntity> messages, List<OutboxEntity> pending,
                List<MessageReactionEntity> reactions, String ownerUserId, Set<String> hiddenIds) {
            this.messages = messages; this.pending = pending; this.reactions = reactions;
            this.ownerUserId = ownerUserId; this.hiddenIds = hiddenIds;
        }
        MessageSnapshot withHiddenIds(Set<String> hiddenIds) {
            return new MessageSnapshot(messages, pending, reactions, ownerUserId, hiddenIds);
        }
    }
    private static final class PinSnapshot {
        final List<PinnedMessageEntity> pins;
        final List<MessageEntity> messages;
        final Set<String> hiddenIds;
        PinSnapshot(List<PinnedMessageEntity> pins, List<MessageEntity> messages) {
            this(pins, messages, Collections.emptySet());
        }
        PinSnapshot(List<PinnedMessageEntity> pins, List<MessageEntity> messages, Set<String> hiddenIds) {
            this.pins = pins; this.messages = messages; this.hiddenIds = hiddenIds;
        }
        PinSnapshot withHiddenIds(Set<String> hiddenIds) {
            return new PinSnapshot(pins, messages, hiddenIds);
        }
    }
    private static final class PinsBody {
        final List<PinnedMessageEntity> pins;
        final List<MessageDto> embedded;
        PinsBody(List<PinnedMessageEntity> pins, List<MessageDto> embedded) {
            this.pins = pins; this.embedded = embedded;
        }
    }
    private static final class ReactionUpdateDtoBox {
        @Nullable final List<ReactionSummaryDto> value;
        ReactionUpdateDtoBox(@Nullable List<ReactionSummaryDto> value) { this.value = value; }
    }
}
