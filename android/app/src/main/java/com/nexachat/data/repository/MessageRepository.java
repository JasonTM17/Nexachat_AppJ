package com.nexachat.data.repository;

import static com.nexachat.data.mapper.MessageEntityMapper.firstNonNull;
import static com.nexachat.data.mapper.MessageEntityMapper.hasSyncVersion;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.crypto.E2eeCrypto;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.crypto.KeysetTrustStore;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.database.entity.OutboxEntity;
import com.nexachat.core.database.support.OutboxState;
import com.nexachat.core.database.dao.OfflineOutboxDao;
import com.nexachat.core.database.entity.OfflineOutboxEntity;
import com.nexachat.core.database.dao.PinDao;
import com.nexachat.core.database.entity.PinnedMessageEntity;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.api.E2eeApi;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.client.NetworkMonitor;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.ConversationE2eeDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.network.dto.SendMessageRequest;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.core.storage.TokenStore;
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
import com.nexachat.data.mapper.ChatMessageMapper;
import com.nexachat.data.mapper.MessageEntityMapper;
import com.nexachat.data.model.AttachmentSendTicket;
import com.nexachat.data.model.AttachmentUploadEvent;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.model.MessageSearchResult;
import com.nexachat.data.model.ReadEvent;
import com.nexachat.data.model.TypingEvent;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.support.MessageCalls;
import com.nexachat.data.support.MessageHistory;
import com.nexachat.data.support.MessageHistoryStore;
import com.nexachat.data.support.MessageJump;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.support.MessageMutations;
import com.nexachat.data.support.MessageReadReceipts;
import com.nexachat.data.support.OfflineActionApi;
import com.nexachat.data.support.PinResponseParser;
import com.nexachat.data.support.ReactionChip;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.data.support.StagedUploadMetadata;
import com.nexachat.data.support.TimeAndJwt;
import com.nexachat.data.sync.MessageInteractionOutbox;
import com.nexachat.data.sync.OfflineOutboxScheduler;
import com.nexachat.data.sync.OutboxWriteQueue;
import com.nexachat.data.sync.SyncDrainProbe;
import com.nexachat.data.sync.SyncEngine;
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
    public static final long JUMP_ANCHOR_LOOKAHEAD = MessageApi.DEFAULT_PAGE_SIZE / 2L;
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

    private final MessageApi messageApi;
    private final MessageDao messageDao;
    private final ConversationDao conversationDao;
    private final OutboxDao outboxDao;
    private final ReactionDao reactionDao;
    private final PinDao pinDao;
    private final MessageCalls calls;
    private final MessageEntityMapper entities;
    private final MessageInteractionOutbox interactions;
    private final MessageHistoryStore historyStore;
    private final MessageHistory history;
    private final MessageMutations mutations;
    private final MessageReadReceipts receipts;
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
    private final JsonAdapter<Object> anyAdapter;
    private final ChatMessageMapper messageMapper;
    private final StagedUploadMetadata uploadMetadata;
    private final Scheduler timerScheduler;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    /** Conversation currently visible; its incoming messages must not bump unread count. */
    private final AtomicReference<String> activeConversation = new AtomicReference<>();
    /**
     * Per-conversation generation bumped by {@link #closeConversation(String)}.
     * A delayed {@link #openConversation(String)} activation started before the
     * close (for example a slow cleanup while the user backgrounds the chat)
     * must not re-activate or re-watch the conversation.
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> conversationCloseVersions =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong conversationResetEpoch =
            new java.util.concurrent.atomic.AtomicLong();
    /** Serializes conversation activation/close so a read receipt cannot race a close. */
    private final Object conversationLifecycleLock = new Object();
    /** Conversations the server proved the caller no longer belongs to. */
    private final java.util.Set<String> removedConversations = ConcurrentHashMap.newKeySet();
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
    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, Moshi moshi, Scheduler timerScheduler) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler,
                null, null, null, null, new SessionOperationTracker(), null);
    }

    /** Test constructor for the reconnect pipeline's engine and account-session boundary. */
    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
            ConversationDao conversationDao, OutboxDao outboxDao, ReactionDao reactionDao,
            PinDao pinDao, RealtimeSession session, TokenStore tokenStore,
            SessionEvents sessionEvents, SyncEngine syncEngine, Moshi moshi,
            Scheduler timerScheduler, SessionOperationTracker operationTracker) {
        this(messageApi, messageDao, conversationDao, outboxDao, reactionDao, pinDao,
                session, tokenStore, sessionEvents, moshi, timerScheduler,
                null, null, null, null, operationTracker, null, null, syncEngine);
    }

    /** Local persistence test constructor with the production timer default. */
    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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

    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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

    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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

    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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

    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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

    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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

    public MessageRepository(MessageApi messageApi, MessageDao messageDao,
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
        PinResponseParser pinParser = new PinResponseParser(moshi);
        this.uploadMetadata = new StagedUploadMetadata(anyAdapter);
        this.messageMapper = new ChatMessageMapper(attachmentsAdapter, uploadMetadata, System::currentTimeMillis);
        this.calls = new MessageCalls(restReachabilityEvents::onNext);
        this.entities = new MessageEntityMapper(attachmentsAdapter, e2eeSession);
        this.interactions = new MessageInteractionOutbox(appDatabase, offlineOutboxDao, offlineActionApi,
                offlineOutboxScheduler, moshi, operationTracker, interactionEvents::onNext);
        this.historyStore = new MessageHistoryStore(messageDao, conversationDao, reactionDao, pinDao,
                syncEngine, entities, this::currentUserId);
        this.history = new MessageHistory(messageApi, calls, messageDao, tokenStore, operationTracker,
                entities, messageMapper, historyStore, pinParser, this::currentUserId);
        this.mutations = new MessageMutations(messageApi, calls, messageDao, conversationDao,
                reactionDao, pinDao, syncEngine, entities, operationTracker, this::isMine, this::scheduleDetached);
        this.receipts = new MessageReadReceipts(messageApi, calls, messageDao, conversationDao,
                session, operationTracker, this::currentUserId);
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
                        MessageSnapshot::withHiddenIds)
                        .switchMap(this::withExpiryTicks))
                .concatMapSingle(snapshot -> Single.fromCallable(() -> {
                    Map<String, List<ReactionChip>> chips = new java.util.HashMap<>();
                    for (MessageReactionEntity reaction : snapshot.reactions) {
                        chips.computeIfAbsent(reaction.getMessageId(), ignored -> new ArrayList<>())
                                .add(messageMapper.toChip(reaction));
                    }
                    List<ChatMessage> result = new ArrayList<>(snapshot.messages.size() + snapshot.pending.size());
                    java.util.Set<String> storedClientIds = new java.util.HashSet<>();
                    for (MessageEntity message : snapshot.messages) {
                        if (message.getClientMessageId() != null) {
                            storedClientIds.add(message.getClientMessageId());
                        }
                        if (snapshot.hiddenIds.contains(message.getId())) continue;
                        result.add(messageMapper.toChatMessage(message, snapshot.ownerUserId,
                                chips.getOrDefault(message.getId(), Collections.emptyList())));
                    }
                    snapshot.pending.stream()
                            .filter(item -> conversationId.equals(item.getConversationId()))
                            .filter(item -> !storedClientIds.contains(item.getClientMessageId()))
                            .map(messageMapper::toChatMessage).forEach(result::add);
                    return result;
                }))
                // Room re-runs the conversation query on every messages-table
                // invalidation (including other conversations, outbox ticks and
                // reaction edits). Drop value-equal snapshots off the main thread
                // so ChatViewModel/ChatTimeline never remap or deep-compare them.
                .distinctUntilChanged()
                // Drain observer counter (issue #266 phase 0): counts emissions
                // that reach consumers; no-op unless the SyncDrain logcat gate
                // is enabled.
                .doOnNext(messages -> {
                    if (syncEngine != null) syncEngine.drainProbe.onMessagesEmission();
                })
                .subscribeOn(Schedulers.io());
    }

    /**
     * Appends exact expiry wakeups only when this conversation snapshot has
     * visible, not-yet-deleted rows whose deadline is still in the future.
     * Conversations without disappearing messages never schedule a timer and
     * never remap on a periodic tick; each scheduled deadline fires once so
     * the mapper tombstones the row at its expiry.
     */
    private Flowable<MessageSnapshot> withExpiryTicks(MessageSnapshot snapshot) {
        long now = System.currentTimeMillis();
        java.util.TreeSet<Long> deadlines = null;
        for (MessageEntity row : snapshot.messages) {
            if (snapshot.hiddenIds.contains(row.getId())) continue;
            Long expiresAt = row.getExpiresAtEpochMs();
            if (expiresAt == null || row.getDeletedAtEpochMs() != null || expiresAt <= now) {
                continue;
            }
            if (deadlines == null) deadlines = new java.util.TreeSet<>();
            deadlines.add(expiresAt);
        }
        if (deadlines == null) {
            return Flowable.just(snapshot);
        }
        Flowable<MessageSnapshot> stream = Flowable.just(snapshot);
        for (long deadline : deadlines) {
            stream = stream.concatWith(Flowable.defer(() -> {
                long delay = Math.max(0L, deadline - System.currentTimeMillis());
                return messageExpiryTimer(delay).take(1).map(ignored -> snapshot);
            }));
        }
        return stream;
    }

    /** Expiry timer for messagesFlow; replaced in tests to control wakeups. */
    public Flowable<Long> messageExpiryTimer(long delayMs) {
        return Flowable.timer(delayMs, TimeUnit.MILLISECONDS, timerScheduler);
    }

    /** Shared drain probe of the attached sync engine; null when no engine is wired. */
    @Nullable
    public SyncDrainProbe drainProbe() {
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
    public void onInboxPagePersistCompleted() {
        SyncEngine engine = this.syncEngine;
        if (engine != null) engine.onInboxPagePersistCompleted();
    }

    /**
     * Pinned messages for the banner, newest pin first. Messages outside local
     * history still appear as id-only stubs so the banner count matches server state.
     */
    public Flowable<List<ChatMessage>> pinsFlow(String conversationId) {
        return pinDao.pinnedFor(conversationId)
                .switchMap(pins -> {
                    if (pins.isEmpty()) {
                        // Most conversations have no pins: skip the full conversation
                        // query, hidden-id read and owner lookup entirely.
                        return Flowable.just(Collections.<ChatMessage>emptyList());
                    }
                    // Resolve the owner once per pin-set change, not on every
                    // message/hidden-id/expiry emission. Observe only the pinned
                    // ids instead of remapping the whole conversation.
                    List<String> pinIds = new ArrayList<>(pins.size());
                    for (PinnedMessageEntity pin : pins) {
                        pinIds.add(pin.getMessageId());
                    }
                    return currentUserId().map(Optional::of).defaultIfEmpty(Optional.empty())
                            .toFlowable()
                            .switchMap(myId -> Flowable.combineLatest(
                                    messageDao.observeByIds(pinIds),
                                    tokenStore.observeLocallyHiddenMessageIds(),
                                    (messages, hiddenIds) -> new PinSnapshot(pins, messages, hiddenIds))
                                    .switchMap(this::withPinExpiryTicks)
                                    .map(snapshot -> mapPinned(snapshot, myId))
                                    .distinctUntilChanged());
                })
                .subscribeOn(Schedulers.io());
    }

    private List<ChatMessage> mapPinned(PinSnapshot snapshot, Optional<String> myId) {
        Map<String, MessageEntity> byId = new java.util.HashMap<>();
        for (MessageEntity message : snapshot.messages) byId.put(message.getId(), message);
        List<ChatMessage> result = new ArrayList<>(snapshot.pins.size());
        for (PinnedMessageEntity pin : snapshot.pins) {
            if (snapshot.hiddenIds.contains(pin.getMessageId())) continue;
            MessageEntity stored = byId.get(pin.getMessageId());
            result.add(stored == null ? messageMapper.pinStub(pin) : messageMapper.toChatMessage(stored, myId.orElse(null),
                    Collections.emptyList()));
        }
        return result;
    }

    /** Expiry re-evaluation source for the pinned banner; replaced in tests. */
    public Flowable<Long> pinExpiryTicks() {
        return Flowable.interval(30, TimeUnit.SECONDS,
                Schedulers.computation()).startWithItem(0L);
    }

    /**
     * Only subscribe to the pin expiry re-evaluation source when a visible
     * pinned message still has a future deadline, and stop ticking once every
     * pinned preview has expired; banners without expiring pins do no periodic
     * mapping work.
     */
    private Flowable<PinSnapshot> withPinExpiryTicks(PinSnapshot snapshot) {
        if (snapshot.pins.isEmpty()) {
            return Flowable.just(snapshot);
        }
        Map<String, MessageEntity> byId = new java.util.HashMap<>();
        for (MessageEntity message : snapshot.messages) byId.put(message.getId(), message);
        if (!hasPendingPinExpiry(snapshot, byId, System.currentTimeMillis())) {
            return Flowable.just(snapshot);
        }
        // Emit the current snapshot immediately; only then subscribe to the
        // expiry source, skipping its priming emission (the initial map just ran).
        return Flowable.just(snapshot).concatWith(Flowable.defer(() ->
                pinExpiryTicks()
                        .skip(1)
                        .takeUntil(ignored ->
                                !hasPendingPinExpiry(snapshot, byId, System.currentTimeMillis()))
                        .map(ignored -> snapshot)));
    }

    private static boolean hasPendingPinExpiry(
            PinSnapshot snapshot,
            Map<String, MessageEntity> messagesById,
            long now) {
        for (PinnedMessageEntity pin : snapshot.pins) {
            if (snapshot.hiddenIds.contains(pin.getMessageId())) continue;
            MessageEntity stored = messagesById.get(pin.getMessageId());
            if (stored == null || stored.getDeletedAtEpochMs() != null) continue;
            Long expiresAt = stored.getExpiresAtEpochMs();
            if (expiresAt != null && expiresAt > now) {
                return true;
            }
        }
        return false;
    }

    /**
     * Marks the conversation visible, watches its topic, marks stored history
     * read, and starts the outbox. History paging remains separate so callers
     * can observe the returned {@code hasMore} value.
     */
    public Completable openConversation(String conversationId) {
        long closeVersion = conversationCloseVersions.getOrDefault(conversationId, 0L);
        long resetEpoch = conversationResetEpoch.get();
        return operationTracker.track(Completable.defer(() -> {
            if (!isOpenAttemptCurrent(conversationId, closeVersion, resetEpoch)) {
                return Completable.complete();
            }
            return history.cleanupJumpIslandFloor(conversationId)
                    .andThen(Completable.defer(() -> {
                        if (!activateConversationIfCurrent(
                                conversationId, closeVersion, resetEpoch)) {
                            return Completable.complete();
                        }
                        Completable syncChain = resyncForward(conversationId)
                                .andThen(Completable.defer(() -> isOpenAttemptCurrent(
                                        conversationId, closeVersion, resetEpoch)
                                        ? messageDao.maxSeq(conversationId)
                                                .flatMapCompletable(seq -> sendRead(conversationId, seq))
                                        : Completable.complete()))
                                .andThen(Completable.defer(() -> isOpenAttemptCurrent(
                                        conversationId, closeVersion, resetEpoch)
                                        ? flushOutbox() : Completable.complete()));
                        Completable pinsRefresh = refreshPins(conversationId)
                                .ignoreElement()
                                .subscribeOn(Schedulers.io());
                        return Completable.mergeArrayDelayError(syncChain, pinsRefresh);
                    }));
        })).subscribeOn(Schedulers.io());
    }

    private boolean isOpenAttemptCurrent(
            String conversationId, long closeVersion, long resetEpoch) {
        return conversationResetEpoch.get() == resetEpoch
                && conversationCloseVersions.getOrDefault(conversationId, 0L) == closeVersion;
    }

    private boolean activateConversationIfCurrent(
            String conversationId, long closeVersion, long resetEpoch) {
        synchronized (conversationLifecycleLock) {
            if (!isOpenAttemptCurrent(conversationId, closeVersion, resetEpoch)) return false;
            activeConversation.set(conversationId);
            session.ensureConnected();
            session.watchConversation(conversationId);
            return true;
        }
    }

    public void closeConversation(String conversationId) {
        synchronized (conversationLifecycleLock) {
            conversationCloseVersions.merge(conversationId, 1L, Long::sum);
            if (Objects.equals(activeConversation.get(), conversationId)) {
                activeConversation.set(null);
            }
            session.unwatchConversation(conversationId);
        }
    }

    /**
     * Restores the visible conversation synchronously when the chat screen
     * resumes from background before the async reopen sync runs, so an early
     * incoming message is treated as read in the open thread.
     */
    public void resumeConversation(@NonNull String conversationId) {
        synchronized (conversationLifecycleLock) {
            activeConversation.set(conversationId);
            session.ensureConnected();
            session.watchConversation(conversationId);
        }
    }

    /** In-memory read watermark used before a chat marks messages read; for UI anchoring only. */
    public long peekLocalReadSeq(@NonNull String conversationId) {
        return receipts.peekLocalReadSeq(conversationId);
    }

    /**
     * Seeds the local read watermark from inbox or delta payloads without
     * sending a read receipt. Values only move forward.
     */
    public void adoptInboxReadSeq(@NonNull String conversationId, long lastReadSeq) {
        receipts.adoptInboxReadSeq(conversationId, lastReadSeq);
    }

    public void adoptInboxReadSeqFromCache(@NonNull String conversationId, long lastReadSeq) {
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
        return history.refreshHistory(conversationId, beforeSeq, limit);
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
        return history.loadUntilLoaded(conversationId, messageId, maxPages);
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
        return history.loadUntilLoaded(conversationId, messageId, targetSeq, maxPages);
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
        return mutations.editMessage(conversationId, messageId, newContent, mentions, mentionAll);
    }

    /**
     * Requests server-authorized deletion for everyone. The optimistic tombstone clears content,
     * attachments, reactions, and pins; a failed request restores the prior
     * state only if no newer update replaced it. The server checks author or
     * current group-admin permission. A concurrent delete event wins.
     */
    public Single<Result<Unit>> deleteMessage(String conversationId, String messageId) {
        return mutations.deleteMessage(conversationId, messageId);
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
        return history.searchMessages(conversationId, query, beforeSeq, limit);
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
        return sendInternal(conversationId, content, replyToId, type, attachments, mentions,
                mentionAll, null);
    }

    /**
     * Sends an inline notification reply and reports whether it was accepted for delivery.
     * Delivered, realtime-accepted and durably queued rows return true; terminal rejections
     * and rows stamped {@code FAILED_PAUSED} by the local E2EE trust gate return false.
     */
    public Single<Boolean> sendNotificationReply(String conversationId, String content) {
        AtomicReference<OutboxEntity> accepted = new AtomicReference<>();
        return sendInternal(conversationId, content, null, MessageDto.TYPE_TEXT,
                Collections.emptyList(), Collections.emptyList(), false, accepted)
                .onErrorResumeNext(error -> error instanceof QueuedForDeliveryException
                        ? Completable.complete() : Completable.error(error))
                .andThen(Single.defer(() -> {
                    OutboxEntity entry = accepted.get();
                    if (entry == null) {
                        return Single.just(false);
                    }
                    return outboxDao.byId(entry.getClientMessageId(), entry.getOwnerUserId())
                            .map(row -> !isTerminalOutboxFailure(row.getState()))
                            .defaultIfEmpty(true);
                }));
    }

    private static boolean isTerminalOutboxFailure(@Nullable String state) {
        return OutboxState.FAILED.equals(state)
                || OutboxState.FAILED_PAUSED.equals(state)
                || OutboxState.FAILED_UPLOAD.equals(state)
                || OutboxState.FAILED_UPLOAD_SEND.equals(state);
    }

    private Completable sendInternal(String conversationId, String content, @Nullable String replyToId,
            String type, List<AttachmentDto> attachments, List<MessageMention> mentions,
            boolean mentionAll, @Nullable AtomicReference<OutboxEntity> acceptedOut) {
        if (removedConversations.contains(conversationId)) {
            return operationTracker.trackCancellable(Completable.fromAction(this::emitNotMember)
                    .andThen(Completable.error(
                            new IllegalStateException("Not a member of this conversation"))));
        }
        return operationTracker.trackCancellable(Completable.defer(() -> {
            AtomicReference<OutboxEntity> accepted =
                    acceptedOut == null ? new AtomicReference<>() : acceptedOut;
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
        }).subscribeOn(Schedulers.io()).toSingleDefault(true).subscribe(result);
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
                                    || uploadMetadata.rejectionOf(old) != null) {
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
                                && uploadMetadata.rejectionOf(row) == rejection)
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
        return calls.call(mediaEligibilityApi.getE2ee(conversationId, bound))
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
                                    ? StagedUploadMetadata.attachmentRejection(unknown.getCode()) : null;
                            return failStagedUpload(row, bound, error,
                                    rejection == null ? null : uploadMetadata.withRejection(fields, rejection));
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
        return calls.call(messageApi.sendMessage(conversationId, request, bound)).flatMapCompletable(result -> {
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
            return calls.call(messageApi.sendMessage(entry.getConversationId(), request)).flatMapCompletable(result -> {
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
                                    calls.call(messageApi.sendMessage(entry.getConversationId(), retry))
                                            .flatMapCompletable(retryResult ->
                                                    completeSend(entry, ownerUserId, retryResult, workerAttempt)));
                }
                if (ERROR_E2EE_REQUIRED.equals(e2eeCode)) {
                    // The flag flipped on after this message queued: re-read it, encrypt, retry.
                    return e2eeRefreshFlag(entry.getConversationId())
                            .andThen(prepareSendRequest(entry, ownerUserId, true))
                            .flatMapCompletable(retry ->
                                    calls.call(messageApi.sendMessage(entry.getConversationId(), retry))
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
        for (AttachmentDto attachment : messageMapper.attachments(entry.getAttachmentsJson())) {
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
        MessageEntity entity = entities.toEntity(dto, conversationId);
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
        return receipts.sendRead(conversationId, upToSeq);
    }

    private Completable routeSessionEvent(ChatEvent event) {
        if (event instanceof ChatEvent.MessageCreated created) return onMessageCreated(created);
        if (event instanceof ChatEvent.MessageUpdated updated) return mutations.onMessageUpdated(updated);
        if (event instanceof ChatEvent.MessageDeleted deleted) return mutations.onMessageDeleted(deleted);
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
        if (event instanceof ChatEvent.ReactionUpdated reaction) return historyStore.onReactionUpdated(reaction);
        if (event instanceof ChatEvent.PinUpdated pin) return historyStore.onPinUpdated(pin);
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
        MessageEntity entity = entities.toEntity(dto, conversationId);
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

    /** Flips the local reaction and durably queues the desired server state. */
    public Completable toggleReaction(String messageId, String conversationId, String emoji) {
        return interactions.toggleReaction(messageId, conversationId, emoji);
    }

    /** One set endpoint dispatches a persisted action; the idempotency key never changes. */
    public Single<ApiResult<?>> dispatchOfflineAction(OfflineOutboxEntity item) {
        return interactions.dispatchOfflineAction(item);
    }

    /** Re-encodes a persisted action with the next attempt count, preserving its idempotency key. */
    public String payloadWithAttemptCount(OfflineOutboxEntity item, int attempts) throws IOException {
        return interactions.payloadWithAttemptCount(item, attempts);
    }

    /** Marks a terminal action failure and restores/rebases local state atomically. */
    public Completable failOfflineAction(OfflineOutboxEntity item, ApiError error) {
        return interactions.failOfflineAction(item, error);
    }

    /**
     * Refreshes pins from GET /pins. Tolerates documented response spellings
     * and writes the complete set through Room.
     */
    public Single<Result<Unit>> refreshPins(String conversationId) {
        return history.refreshPins(conversationId);
    }

    /** Optimistically pins a message and queues the desired state in the same Room transaction. */
    public Completable pinMessage(String conversationId, String messageId) {
        return interactions.pinMessage(conversationId, messageId);
    }

    /** Optimistically removes a pin and queues the desired state in the same Room transaction. */
    public Completable unpinMessage(String conversationId, String messageId) {
        return interactions.unpinMessage(conversationId, messageId);
    }

    /** Forward resync pages until the server reports no further history. */
    public Completable resyncForward(String conversationId) {
        return history.resyncForward(conversationId);
    }

    /** Resets process-local account state after logout or the next successful login. */
    private void resetSessionState() {
        receipts.clearForSessionBoundary();
        synchronized (conversationLifecycleLock) {
            conversationResetEpoch.incrementAndGet();
            activeConversation.set(null);
        }
        removedConversations.clear();
        mutations.clearForSessionBoundary();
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

    private static final class TokenUser {
        public final String token;
        public final String userId;
        public TokenUser(String token, String userId) { this.token = token; this.userId = userId; }
    }
    private static final class MessageSnapshot {
        public final List<MessageEntity> messages;
        public final List<OutboxEntity> pending;
        public final List<MessageReactionEntity> reactions;
        public final Set<String> hiddenIds;
        public final String ownerUserId;
        public MessageSnapshot(List<MessageEntity> messages, List<OutboxEntity> pending,
                List<MessageReactionEntity> reactions, String ownerUserId) {
            this(messages, pending, reactions, ownerUserId, Collections.emptySet());
        }
        public MessageSnapshot(List<MessageEntity> messages, List<OutboxEntity> pending,
                List<MessageReactionEntity> reactions, String ownerUserId, Set<String> hiddenIds) {
            this.messages = messages; this.pending = pending; this.reactions = reactions;
            this.ownerUserId = ownerUserId; this.hiddenIds = hiddenIds;
        }
        public MessageSnapshot withHiddenIds(Set<String> hiddenIds) {
            return new MessageSnapshot(messages, pending, reactions, ownerUserId, hiddenIds);
        }
    }
    private static final class PinSnapshot {
        public final List<PinnedMessageEntity> pins;
        public final List<MessageEntity> messages;
        public final Set<String> hiddenIds;
        public PinSnapshot(List<PinnedMessageEntity> pins, List<MessageEntity> messages) {
            this(pins, messages, Collections.emptySet());
        }
        public PinSnapshot(List<PinnedMessageEntity> pins, List<MessageEntity> messages, Set<String> hiddenIds) {
            this.pins = pins; this.messages = messages; this.hiddenIds = hiddenIds;
        }
        public PinSnapshot withHiddenIds(Set<String> hiddenIds) {
            return new PinSnapshot(pins, messages, hiddenIds);
        }
    }
}
