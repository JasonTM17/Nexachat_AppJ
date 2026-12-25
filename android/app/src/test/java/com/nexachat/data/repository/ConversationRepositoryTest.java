package com.nexachat.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.ComposerDraftDao;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.support.ConversationWatermark;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.dao.SyncCursorDao;
import com.nexachat.core.database.entity.SyncCursorEntity;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.database.dao.PinDao;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.network.api.GroupApi;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.dto.ConversationDto;
import com.nexachat.core.network.dto.ConversationAiOptOutDto;
import com.nexachat.core.network.dto.ConversationInboxDto;
import com.nexachat.core.network.dto.InboxLastMessageDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.ConversationMemberDto;
import com.nexachat.core.network.dto.MuteRequest;
import com.nexachat.core.network.dto.ReadRequest;
import com.nexachat.core.network.dto.SyncRequest;
import com.nexachat.core.network.dto.SyncResponse;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import java.io.InputStream;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Headers;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.Timeout;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.ConversationPreferenceLanes;
import com.nexachat.data.support.ConversationPreferenceNetworkQueue;
import com.nexachat.data.support.ConversationPreferences;
import com.nexachat.data.support.GroupDetail;
import com.nexachat.data.support.InboxLastSenderStore;
import com.nexachat.data.support.InboxReadWatermarkCache;
import com.nexachat.data.support.PeerPresence;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.data.sync.SyncDrainProbe;
/** Covers complete-inbox reconciliation, write-through, and group refresh contracts. */
public final class ConversationRepositoryTest {

    private static final String MY_ID = "me-1";
    /** Watermarks the server evaluates per sync request before it ignores the rest. */
    private static final int SERVER_WATERMARK_BOUND = 50;

    private final MessageApi messageApi = org.mockito.Mockito.mock(MessageApi.class);
    private final GroupApi groupApi = org.mockito.Mockito.mock(GroupApi.class);
    private final com.nexachat.core.network.api.ConversationSettingsApi settingsApi =
            org.mockito.Mockito.mock(com.nexachat.core.network.api.ConversationSettingsApi.class);
    private final RealtimeSession session = org.mockito.Mockito.mock(RealtimeSession.class);
    private final TokenStore tokenStore = org.mockito.Mockito.mock(TokenStore.class);
    private final Context context = org.mockito.Mockito.mock(Context.class);
    private final ConversationDao conversationDao = new FakeConversationDao();
    private final AppDatabase appDatabase = org.mockito.Mockito.mock(AppDatabase.class);
    private final MessageDao messageDao = org.mockito.Mockito.mock(MessageDao.class);
    private final ReactionDao reactionDao = org.mockito.Mockito.mock(ReactionDao.class);
    private final PinDao pinDao = org.mockito.Mockito.mock(PinDao.class);
    private final OutboxDao outboxDao = org.mockito.Mockito.mock(OutboxDao.class);
    private final PresenceRepository presenceRepository =
            org.mockito.Mockito.mock(PresenceRepository.class);
    private final SessionOperationTracker operationTracker = new SessionOperationTracker();
    private final InboxReadWatermarkCache inboxReadWatermarkCache = new InboxReadWatermarkCache();
    private final MessageRepository messageRepository =
            org.mockito.Mockito.mock(MessageRepository.class);
    private final BehaviorProcessor<Map<String, PeerPresence>> presenceFlow =
            BehaviorProcessor.createDefault(Collections.emptyMap());
    private final Moshi moshi = new Moshi.Builder().build();
    private final PublishProcessor<ChatEvent> chatEvents = PublishProcessor.create();
    private final PublishProcessor<Object> resyncRequests = PublishProcessor.create();
    private final com.squareup.moshi.JsonAdapter<List<ConversationInboxDto>> inboxAdapter =
            moshi.adapter(Types.newParameterizedType(List.class, ConversationInboxDto.class));

    private ConversationRepository repository;
    /** Stand-in for the engine's probe when a test exercises drain suppression. */
    private SyncDrainProbe probe;

    @Test
    public void clearForSessionBoundaryWipesEveryInMemoryAccountStructure() throws Exception {
        buildRepository();
        // Seed the in-memory, per-account state the way a live session would.
        setOf("announcedRemovalIds").add("c-removed");
        setOf("voluntaryExitIds").add("c-left");
        setOf("locallyCreatedIds").add("c-new");
        setOf("seenInboxCursors").add("cursor-1");
        setOf("inboxWalkIds").add("c-walked");
        mapOf("inboxPresenceObservers").put("peer-1", "me-1");
        setField("nextInboxCursor", "cursor-1");
        setField("hasMoreInboxPages", true);
        setField("inboxWalkStartedAtFirstPage", true);
        setField("oldestInboxSequence", 42L);
        setField("inFlightNextInboxPage", Single.just(new Result.Success<>(Boolean.TRUE)));
        Object pending = Class.forName(
                "com.nexachat.data.repository.ConversationRepository$SelfRemovalNotice")
                .getConstructor(String.class, String.class)
                .newInstance("c-removed", "Group");
        setField("pendingSelfRemoval", pending);
        long generationBefore = (Long) field("inboxPageGeneration").get(repository);
        // A preference write still in flight for the old account.
        Object preferences = field("preferences").get(repository);
        java.lang.reflect.Field lanesField = ConversationPreferences.class.getDeclaredField("preferenceLanes");
        java.lang.reflect.Field networkField = ConversationPreferences.class.getDeclaredField("preferenceNetwork");
        lanesField.setAccessible(true);
        networkField.setAccessible(true);
        ConversationPreferenceLanes lanes = (ConversationPreferenceLanes) lanesField.get(preferences);
        ConversationPreferenceNetworkQueue network =
                (ConversationPreferenceNetworkQueue) networkField.get(preferences);
        lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        network.seedArchiveIfUnknown("c-1", true);
        assertTrue(lanes.preserveLocalOverServer("c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
        assertTrue(queueConfirmed(network, "c-1"));
        lastSenderStore().recordLive("c-1", 7L, "peer-1");
        assertEquals("peer-1", lastSenderStore().senderIdFor("c-1", 7L));

        repository.clearForSessionBoundary();

        assertTrue(setOf("announcedRemovalIds").isEmpty());
        assertTrue(setOf("voluntaryExitIds").isEmpty());
        assertTrue(setOf("locallyCreatedIds").isEmpty());
        assertTrue(setOf("seenInboxCursors").isEmpty());
        assertTrue(setOf("inboxWalkIds").isEmpty());
        assertTrue(mapOf("inboxPresenceObservers").isEmpty());
        assertNull(field("nextInboxCursor").get(repository));
        assertEquals(Boolean.FALSE, field("hasMoreInboxPages").get(repository));
        assertEquals(Boolean.FALSE, field("inboxWalkStartedAtFirstPage").get(repository));
        assertEquals(Long.MAX_VALUE, field("oldestInboxSequence").get(repository));
        assertNull(field("inFlightNextInboxPage").get(repository));
        assertNull(field("pendingSelfRemoval").get(repository));
        assertTrue((Long) field("inboxPageGeneration").get(repository) > generationBefore);
        // Preference lanes and the network queue belong to the old account too.
        assertFalse(lanes.preserveLocalOverServer("c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
        assertFalse(queueConfirmed(network, "c-1"));
        assertNull("the last-sender sidecar must be wiped at the session boundary",
                lastSenderStore().senderIdFor("c-1", 7L));
    }

    @SuppressWarnings("unchecked")
    private java.util.Set<String> setOf(String name) throws Exception {
        return (java.util.Set<String>) field(name).get(repository);
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<String, String> mapOf(String name) throws Exception {
        return (java.util.Map<String, String>) field(name).get(repository);
    }

    private java.lang.reflect.Field field(String name) throws Exception {
        java.lang.reflect.Field declared = ConversationRepository.class.getDeclaredField(name);
        declared.setAccessible(true);
        return declared;
    }

    private void setField(String name, Object value) throws Exception {
        field(name).set(repository, value);
    }

    private static boolean queueConfirmed(ConversationPreferenceNetworkQueue network, String id) {
        return network.confirmedArchived(id);
    }

    @Before
    public void setUp() throws Exception {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxJavaPlugins.setComputationSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        reset(messageApi, groupApi, settingsApi, session, tokenStore, context, appDatabase,
                messageDao, reactionDao, pinDao, outboxDao, presenceRepository);
        conversationDao.clear().blockingAwait();
        when(session.getEvents()).thenReturn(chatEvents);
        when(session.getResyncRequests()).thenReturn(resyncRequests);
        when(presenceRepository.getPresences()).thenReturn(presenceFlow);
        when(tokenStore.readTokens()).thenReturn(
                Maybe.just(new Tokens(jwtFor(MY_ID), Long.MAX_VALUE, "refresh")));
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(appDatabase).runInTransaction(any(Runnable.class));
        when(appDatabase.messageDao()).thenReturn(messageDao);
        when(appDatabase.reactionDao()).thenReturn(reactionDao);
        when(appDatabase.pinDao()).thenReturn(pinDao);
        when(appDatabase.outboxDao()).thenReturn(outboxDao);
        when(appDatabase.conversationDao()).thenReturn(conversationDao);
        when(messageDao.deleteForConversation(any())).thenReturn(Completable.complete());
        when(reactionDao.deleteForConversation(any())).thenReturn(Completable.complete());
        when(pinDao.deleteForConversation(any())).thenReturn(Completable.complete());
        com.nexachat.core.database.dao.MessageTranslationDao translationDao =
                org.mockito.Mockito.mock(com.nexachat.core.database.dao.MessageTranslationDao.class);
        when(appDatabase.messageTranslationDao()).thenReturn(translationDao);
        when(translationDao.deleteForConversation(any())).thenReturn(Completable.complete());
        when(outboxDao.deleteForConversation(any(), any())).thenReturn(Completable.complete());
    }

    @After
    public void tearDown() {
        if (repository != null) repository.close();
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    private void buildRepository() {
        repository = new ConversationRepository(
                messageApi,
                groupApi,
                settingsApi,
                conversationDao,
                presenceRepository,
                session,
                tokenStore,
                moshi,
                context,
                appDatabase,
                operationTracker,
                inboxReadWatermarkCache,
                messageRepository);
    }

    /**
     * Wires a drain probe the repository can consult, the way production
     * wiring routes the sync engine's probe through the message repository.
     * Must be called before {@link #buildRepository()} so the constructor
     * sees the stubbed accessor when it registers its drain-end hook.
     */
    private void buildRepositoryWithDrainProbe() {
        probe = new SyncDrainProbe();
        when(messageRepository.drainProbe()).thenReturn(probe);
        buildRepository();
    }

    private <T> Call<T> asCall(Response<T> response) {
        return new ImmediateCall<>(response);
    }

    /** A call whose execution first runs {@code race}, simulating a concurrent local write. */
    private <T> Call<T> racingCall(Response<T> response, Runnable race) {
        Call<T> delegate = asCall(response);
        return new Call<>() {
            @Override
            public Response<T> execute() throws java.io.IOException {
                race.run();
                return delegate.execute();
            }

            @Override
            public void enqueue(Callback<T> callback) {
                race.run();
                delegate.enqueue(callback);
            }

            @Override public boolean isExecuted() { return delegate.isExecuted(); }
            @Override public void cancel() { delegate.cancel(); }
            @Override public boolean isCanceled() { return delegate.isCanceled(); }
            @Override public Call<T> clone() { return this; }
            @Override public Request request() { return delegate.request(); }
            @Override public Timeout timeout() { return delegate.timeout(); }
        };
    }

    private void stubInbox(List<ConversationInboxDto> items) throws Exception {
        String json = inboxAdapter.toJson(items);
        when(messageApi.getConversations(any(), any()))
                .thenReturn(asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), json))));
    }

    private void stubInboxPage(String requestCursor, String nextCursor, String body) {
        Call<ResponseBody> call = asCall(inboxResponse(body, nextCursor));
        if (requestCursor == null) {
            when(messageApi.getConversations(eq(30), isNull())).thenReturn(call);
        } else {
            when(messageApi.getConversations(eq(30), eq(requestCursor))).thenReturn(call);
        }
    }

    private void stubArchivedInbox(String body) {
        when(messageApi.getArchivedConversations(eq(30), isNull())).thenReturn(
                asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), body))));
    }

    private void stubArchivedInboxPage(String requestCursor, String nextCursor, String body) {
        Call<ResponseBody> call = asCall(inboxResponse(body, nextCursor));
        if (requestCursor == null) {
            when(messageApi.getArchivedConversations(eq(30), isNull())).thenReturn(call);
        } else {
            when(messageApi.getArchivedConversations(eq(30), eq(requestCursor))).thenReturn(call);
        }
    }

    private Response<ResponseBody> inboxResponse(String body, String nextCursor) {
        Headers.Builder headers = new Headers.Builder();
        if (nextCursor != null) headers.add("X-Next-Cursor", nextCursor);
        return Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), body),
                headers.build());
    }

    private String inboxJson(Object... idAndSequences) {
        return inboxJson(false, idAndSequences);
    }

    private String inboxJsonArchived(Object... idAndSequences) {
        return inboxJson(true, idAndSequences);
    }

    private String inboxJson(boolean archived, Object... idAndSequences) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i + 1 < idAndSequences.length; i += 2) {
            if (i > 0) json.append(',');
            String id = String.valueOf(idAndSequences[i]);
            long seq = ((Number) idAndSequences[i + 1]).longValue();
            String createdAt = Instant.ofEpochSecond(seq).toString();
            json.append("{\"id\":\"").append(id)
                    .append("\",\"type\":\"GROUP\",\"title\":\"").append(id)
                    .append("\",\"members\":[]");
            if (archived) json.append(",\"archived\":true");
            json.append(",\"lastMessage\":{\"seq\":")
                    .append(seq)
                    .append(",\"type\":\"TEXT\",\"contentSnippet\":\"message-")
                    .append(seq)
                    .append("\",\"senderId\":\"sender\",\"createdAt\":\"")
                    .append(createdAt)
                    .append("\"}}");
        }
        return json.append(']').toString();
    }

    private String inboxJsonWithCount(int count) {
        Object[] idAndSequences = new Object[count * 2];
        for (int i = 0; i < count; i++) {
            idAndSequences[i * 2] = "page-" + i;
            idAndSequences[i * 2 + 1] = count - i + 10L;
        }
        return inboxJson(idAndSequences);
    }

    /**
     * Server view of POST /api/v1/sync: one delta per requested watermark the
     * caller can still reach, evaluated only inside the per-request bound.
     */
    private SyncResponse deltaResponseFor(SyncRequest request, java.util.Set<String> accessibleIds) {
        List<SyncResponse.ConversationDeltaDto> deltas = new ArrayList<>();
        int evaluated = Math.min(request.getWatermarks().size(), SERVER_WATERMARK_BOUND);
        for (SyncRequest.Watermark watermark : request.getWatermarks().subList(0, evaluated)) {
            if (accessibleIds.contains(watermark.getConversationId())) {
                deltas.add(new SyncResponse.ConversationDeltaDto(
                        watermark.getConversationId(), List.of(), List.of(), List.of(),
                        List.of(), watermark.getLastSeq(), false));
            }
        }
        return new SyncResponse(deltas, "2026-11-08T10:00:00Z");
    }

    @Test
    public void refreshInboxDropsRowsTheServerNoLongerReturns() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(conversation("conv-a", 20), conversation("conv-removed", 2)))
                .blockingAwait();
        stubInbox(List.of(inboxDto("conv-a", 20)));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a"), dao().rows.keySet());
    }

    @Test
    public void refreshInboxSinglePageConvergesWhenRemovedRowHadHigherSequence() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(conversation("conv-a", 20), conversation("conv-removed", 25)))
                .blockingAwait();
        stubInbox(List.of(inboxDto("conv-a", 20)));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a"), dao().rows.keySet());
    }

    @Test
    public void refreshInboxFirstPageOnlyConvergesViaDeltaEndpointConfirmation() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100),
                conversation("conv-removed", 110),
                conversation("conv-page2", 10))).blockingAwait();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));

        // Delta sync confirms absence of conv-removed (returns only conv-a)
        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto("conv-a", List.of(), List.of(), List.of(), List.of(), 100L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a", "conv-page2"), dao().rows.keySet());
    }

    @Test
    public void refreshInboxFirstPageDoesNotDeleteConversationThatMovedPages() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100),
                conversation("conv-moved", 110),
                conversation("conv-page2", 10))).blockingAwait();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));

        // Delta sync confirms conv-moved is still accessible by returning its delta
        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto("conv-moved", List.of(), List.of(), List.of(), List.of(), 110L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a", "conv-moved", "conv-page2"), dao().rows.keySet());
    }

    @Test
    public void refreshInboxClearsAllRowsOnAnEmptyAuthoritativeSet() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(conversation("conv-a"), conversation("conv-b"))).blockingAwait();
        stubInbox(Collections.emptyList());
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertTrue(dao().rows.isEmpty());
    }

    @Test
    public void refreshInboxMapsTheCallerMemberRoleIntoTheRow() throws Exception {
        buildRepository();
        stubInbox(List.of(inboxDto(
                "conv-g", "GROUP", "Team",
                List.of(member(MY_ID, "ADMIN"), member("u-other", "MEMBER")))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals("ADMIN", dao().rows.get("conv-g").getMyRole());
    }

    @Test
    public void refreshInboxPreservesPeerReadSeqAndKnownRoleAcrossPayloadGaps() throws Exception {
        buildRepository();
        dao().upsert(withPeerReadAndRole(conversation("conv-a"), 42L, "MEMBER")).blockingAwait();
        stubInbox(List.of(inboxDto("conv-a", "GROUP", "T", Collections.emptyList())));

        repository.refreshInbox().ignoreElement().blockingAwait();

        ConversationEntity row = dao().rows.get("conv-a");
        assertEquals(42L, row.getPeerReadSeq());
        assertEquals("MEMBER", row.getMyRole());
    }

    @Test
    public void refreshInboxPersistsE2eeFlagsFromTheServerPayload() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-e2ee")).blockingAwait();
        String createdAt = Instant.ofEpochSecond(50).toString();
        InboxLastMessageDto lastMessage = new InboxLastMessageDto(
                50L, "TEXT", null, "message-50", "sender", "Sender", "Sender",
                createdAt, null);
        ConversationInboxDto dto = new ConversationInboxDto(
                "conv-e2ee", "DIRECT", "Binh", 50L, lastMessage, null, null, createdAt, 0, 0L,
                null, null, null, null, List.of(member(MY_ID, "MEMBER")), null,
                null, null, null, null, null, null, List.of(), Boolean.TRUE, Boolean.TRUE);
        stubInbox(List.of(dto));

        repository.refreshInbox().ignoreElement().blockingAwait();

        ConversationEntity row = dao().rows.get("conv-e2ee");
        assertTrue(row.isE2eeEnabled());
        assertTrue(row.isLastMessageEncrypted());
    }

    @Test
    public void refreshInboxPersistsLastMessageTypeFromTheServerPayload() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-sys")).blockingAwait();
        String createdAt = Instant.ofEpochSecond(51).toString();
        InboxLastMessageDto lastMessage = new InboxLastMessageDto(
                51L, "SYSTEM", "An turned on end-to-end encryption", null,
                "sender", "Sender", "Sender", createdAt, null);
        ConversationInboxDto dto = new ConversationInboxDto(
                "conv-sys", "DIRECT", "Binh", 51L, lastMessage, null, null, createdAt, 0, 0L,
                null, null, null, null, List.of(member(MY_ID, "MEMBER")), null,
                null, null, null, null, null, null, List.of(), Boolean.TRUE, null);
        stubInbox(List.of(dto));

        repository.refreshInbox().ignoreElement().blockingAwait();

        ConversationEntity row = dao().rows.get("conv-sys");
        assertEquals("SYSTEM", row.getLastMessageType());
    }

    @Test
    public void refreshInboxKeepsAGroupJustCreatedWhenThePayloadPredatesIt() throws Exception {
        buildRepository();
        when(groupApi.createGroup(any())).thenReturn(
                asCall(Response.success(new ConversationDto("conv-new", "GROUP"))));
        stubInbox(List.of(inboxDto("conv-old")));

        repository.createGroup("New group", List.of("u-1")).ignoreElement().blockingAwait();
        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-old", "conv-new"), dao().rows.keySet());
        // A locally created row is not even a suspect, so the delta endpoint
        // is never asked about it.
        verify(messageApi, never()).syncDeltas(any());
    }

    @Test
    public void createdGroupIsPrunedLikeAnyRowOncePayloadHasListedIt() throws Exception {
        buildRepository();
        when(groupApi.createGroup(any())).thenReturn(
                asCall(Response.success(new ConversationDto("conv-new", "GROUP"))));
        repository.createGroup("New group", List.of("u-1")).ignoreElement().blockingAwait();

        stubInbox(List.of(inboxDto("conv-old", 20), inboxDto("conv-new")));
        repository.refreshInbox().ignoreElement().blockingAwait();
        dao().upsert(conversation("conv-new", 2)).blockingAwait();
        stubInbox(List.of(inboxDto("conv-old", 20)));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));
        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-old"), dao().rows.keySet());
    }

    @Test
    public void refreshInboxRequestsTheFirstThirtyItemPage() throws Exception {
        buildRepository();
        stubInbox(List.of(inboxDto("conv-a")));

        repository.refreshInbox().ignoreElement().blockingAwait();

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void labelFilterUsesUnpagedServerQueryAndPreservesUnrelatedRoomRows() throws Exception {
        buildRepository();
        dao().upsert(conversation("cached-unrelated", 40)).blockingAwait();
        when(messageApi.getConversations(isNull(), isNull(), eq("label-1")))
                .thenReturn(asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"),
                        "[{\"id\":\"labeled\",\"type\":\"GROUP\","
                                + "\"title\":\"Labeled\",\"members\":[],"
                                + "\"labels\":[\"label-1\"]}]"))));

        Result<java.util.Set<String>> result = repository.refreshInboxByLabel("label-1").blockingGet();

        assertEquals(java.util.Set.of("labeled"),
                ((Result.Success<java.util.Set<String>>) result).getValue());
        assertEquals(java.util.Set.of("cached-unrelated", "labeled"), dao().rows.keySet());
        assertEquals(List.of("label-1"), dao().rows.get("labeled").getLabelIds());
        verify(messageApi, times(1)).getConversations(isNull(), isNull(), eq("label-1"));
    }

    @Test
    public void partialInboxPageIsNeverUsedToPrune() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(conversation("conv-a", 1), conversation("conv-b", 2)))
                .blockingAwait();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 50));

        Result<Boolean> result = repository.refreshInboxPage().blockingGet();

        assertTrue(((Result.Success<Boolean>) result).getValue());
        assertEquals(java.util.Set.of("conv-a", "conv-b"), dao().rows.keySet());
    }

    @Test
    public void completeWalkKeepsEveryOmittedRowWhenConfirmationFails() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("local-old", 10), conversation("local-newer", 120),
                conversation("local-empty", 0)))
                .blockingAwait();
        stubInboxPage(null, "cursor-page-2", inboxJson("server-new", 100));
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenReturn(asCall(Response.error(
                500, ResponseBody.create(okhttp3.MediaType.parse("text/plain"), "sync down"))));

        Result<Boolean> first = repository.refreshInboxPage().blockingGet();
        assertTrue(((Result.Success<Boolean>) first).getValue());
        assertTrue("partial first page must not prune", dao().rows.containsKey("local-old"));

        stubInboxPage("cursor-page-2", null, inboxJson("server-old", 50));
        Result<Boolean> last = repository.loadNextInboxPage().blockingGet();

        assertFalse(((Result.Success<Boolean>) last).getValue());
        assertTrue("confirmation failure must keep the lower sequence row",
                dao().rows.containsKey("local-old"));
        assertEquals(java.util.Set.of(
                "local-old", "local-newer", "local-empty", "server-new", "server-old"),
                dao().rows.keySet());
        verify(messageDao, never()).deleteForConversationInTransaction(any());
        verify(outboxDao, never()).deleteForConversationInTransaction(any(), any());
    }

    @Test
    public void completedWalkPreservesMovedConversationAndPrunesConfirmedLoss() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(conversation("conv-moved", 3), conversation("conv-gone", 2)))
                .blockingAwait();
        ComposerDraftDao draftDao = org.mockito.Mockito.mock(ComposerDraftDao.class);
        when(appDatabase.composerDraftDao()).thenReturn(draftDao);
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();

        // A complete first page has sequences 33..4. Both cached rows lie below
        // its cursor. A new message moves conv-moved to seq 5 before page two;
        // conv-gone loses membership. Neither is returned by the final page.
        Object[] firstPage = new Object[60];
        for (int i = 0; i < 30; i++) {
            firstPage[i * 2] = "first-" + i;
            firstPage[i * 2 + 1] = 33L - i;
        }
        stubInboxPage(null, "cursor-at-4", inboxJson(firstPage));
        assertTrue(((Result.Success<Boolean>) repository.refreshInboxPage().blockingGet())
                .getValue());
        verify(messageApi, never()).syncDeltas(any(SyncRequest.class));

        stubInboxPage("cursor-at-4", null, "[]");
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenReturn(asCall(Response.success(
                new SyncResponse(List.of(new SyncResponse.ConversationDeltaDto(
                        "conv-moved", List.of(), List.of(), List.of(), List.of(), 5L, false)),
                        "2026-11-08T10:00:00Z"))));

        assertFalse(((Result.Success<Boolean>) repository.loadNextInboxPage().blockingGet())
                .getValue());
        assertTrue("moved conversation must survive a completed walk",
                dao().rows.containsKey("conv-moved"));
        assertFalse(dao().rows.containsKey("conv-gone"));
        assertEquals(31, dao().rows.size());
        verify(messageDao, never()).deleteForConversationInTransaction("conv-moved");
        verify(draftDao, never()).deleteInTransaction("conv-moved");
        verify(outboxDao, never()).deleteForConversationInTransaction("conv-moved", MY_ID);
        verify(messageDao).deleteForConversationInTransaction("conv-gone");
        verify(draftDao).deleteInTransaction("conv-gone");
        verify(outboxDao).deleteForConversationInTransaction("conv-gone", MY_ID);
        ArgumentCaptor<SyncRequest> confirm = ArgumentCaptor.forClass(SyncRequest.class);
        verify(messageApi).syncDeltas(confirm.capture());
        assertEquals(java.util.Set.of("conv-moved", "conv-gone"),
                confirm.getValue().getWatermarks().stream()
                        .map(SyncRequest.Watermark::getConversationId)
                        .collect(java.util.stream.Collectors.toSet()));
        notices.assertValueCount(1);
        assertEquals("conv-gone", notices.values().get(0).conversationId());
    }

    @Test
    public void supersededConfirmationCannotPruneLocalRows() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-kept", 3)).blockingAwait();
        ComposerDraftDao draftDao = org.mockito.Mockito.mock(ComposerDraftDao.class);
        when(appDatabase.composerDraftDao()).thenReturn(draftDao);
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, null, inboxJson("conv-top", 10));
        AtomicReference<Single<Result<Boolean>>> nextRefresh = new AtomicReference<>();
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenReturn(racingCall(
                Response.success(new SyncResponse(List.of(), "2026-11-08T10:00:00Z")),
                () -> nextRefresh.set(repository.refreshInboxPage())));

        Result<Boolean> superseded = repository.refreshInboxPage().blockingGet();

        assertTrue(superseded instanceof Result.Failure<?>);
        assertTrue("superseded confirmation must not delete its local row",
                dao().rows.containsKey("conv-kept"));
        verify(messageDao, never()).deleteForConversationInTransaction("conv-kept");
        verify(draftDao, never()).deleteInTransaction("conv-kept");
        verify(outboxDao, never()).deleteForConversationInTransaction("conv-kept", MY_ID);
        notices.assertNoValues();

        stubInboxPage(null, null, inboxJson("conv-top", 10, "conv-kept", 5));
        assertTrue(nextRefresh.get().blockingGet() instanceof Result.Success<?>);
        assertTrue(dao().rows.containsKey("conv-kept"));
    }

    @Test
    public void zeroOneAndExactlyPageSizeInboxesAreHandledWithoutExtraRequests() throws Exception {
        buildRepository();
        dao().upsert(conversation("stale", 1)).blockingAwait();
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        stubInboxPage(null, null, "[]");
        Result<Boolean> empty = repository.refreshInboxPage().blockingGet();
        assertFalse(((Result.Success<Boolean>) empty).getValue());
        assertTrue(dao().rows.isEmpty());

        stubInboxPage(null, null, inboxJson("only", 2));
        repository.refreshInboxPage().ignoreElement().blockingAwait();
        assertEquals(java.util.Set.of("only"), dao().rows.keySet());

        stubInboxPage(null, null, inboxJsonWithCount(30));
        repository.refreshInboxPage().ignoreElement().blockingAwait();
        assertEquals(30, dao().rows.size());
        verify(messageApi, times(3)).getConversations(eq(30), isNull());
    }

    @Test
    public void hydrateConversationFromInboxWalksPagesUntilTargetFound() throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 30));
        stubInboxPage("cursor-page-2", null, inboxJson("conv-target", 20));

        Result<Boolean> result = repository
                .hydrateConversationFromInbox("conv-target", false).blockingGet();

        assertTrue(((Result.Success<Boolean>) result).getValue());
        assertTrue(dao().rows.containsKey("conv-a"));
        assertTrue(dao().rows.containsKey("conv-target"));
        verify(messageApi, times(1)).getConversations(eq(30), isNull());
        verify(messageApi, times(1)).getConversations(eq(30), eq("cursor-page-2"));
    }

    @Test
    public void hydrateConversationFromInboxStopsOnRepeatedCursor() throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-loop", inboxJson("conv-a", 30));
        stubInboxPage("cursor-loop", "cursor-loop", inboxJson("conv-b", 20));

        Result<Boolean> result = repository
                .hydrateConversationFromInbox("conv-missing", false).blockingGet();

        assertFalse(((Result.Success<Boolean>) result).getValue());
        verify(messageApi, times(1)).getConversations(eq(30), isNull());
        verify(messageApi, times(1)).getConversations(eq(30), eq("cursor-loop"));
    }

    @Test
    public void exhaustedPageStopsFurtherRequests() throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 20));
        repository.refreshInboxPage().ignoreElement().blockingAwait();
        stubInboxPage("cursor-page-2", null, inboxJson("conv-b", 10));

        Result<Boolean> last = repository.loadNextInboxPage().blockingGet();
        Result<Boolean> exhausted = repository.loadNextInboxPage().blockingGet();

        assertFalse(((Result.Success<Boolean>) last).getValue());
        assertFalse(((Result.Success<Boolean>) exhausted).getValue());
        verify(messageApi, times(1)).getConversations(eq(30), eq("cursor-page-2"));
    }

    @Test
    public void concurrentLoadNextInboxPageSharesOneNetworkRequest() throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-shared", inboxJson("conv-a", 20));
        repository.refreshInboxPage().ignoreElement().blockingAwait();

        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger executes = new java.util.concurrent.atomic.AtomicInteger();
        when(messageApi.getConversations(eq(30), eq("cursor-shared"))).thenReturn(blockingInboxCall(
                inboxJson("conv-b", 10), null, entered, release, executes));

        java.util.List<Result<Boolean>> results = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        Runnable load = () -> {
            try {
                results.add(repository.loadNextInboxPage().blockingGet());
            } catch (Throwable error) {
                errors.add(error);
            }
        };
        Thread first = new Thread(load, "inbox-page-a");
        Thread second = new Thread(load, "inbox-page-b");
        first.start();
        second.start();
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        release.countDown();
        first.join(5_000);
        second.join(5_000);

        assertTrue(errors.isEmpty());
        assertEquals(2, results.size());
        assertTrue(results.get(0) instanceof Result.Success<?>);
        assertEquals(results.get(0), results.get(1));
        assertEquals(1, executes.get());
        verify(messageApi, times(1)).getConversations(eq(30), eq("cursor-shared"));
        assertEquals(java.util.Set.of("conv-a", "conv-b"), dao().rows.keySet());
    }

    private Call<ResponseBody> blockingInboxCall(
            String body,
            String nextCursor,
            java.util.concurrent.CountDownLatch entered,
            java.util.concurrent.CountDownLatch release,
            java.util.concurrent.atomic.AtomicInteger executes) {
        return new Call<>() {
            private boolean executed;

            @Override
            public Response<ResponseBody> execute() {
                executes.incrementAndGet();
                entered.countDown();
                try {
                    assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                executed = true;
                return inboxResponse(body, nextCursor);
            }

            @Override
            public void enqueue(Callback<ResponseBody> callback) {
                try {
                    callback.onResponse(this, execute());
                } catch (RuntimeException error) {
                    callback.onFailure(this, error);
                }
            }

            @Override public boolean isExecuted() { return executed; }
            @Override public void cancel() { }
            @Override public boolean isCanceled() { return false; }
            @Override public Call<ResponseBody> clone() { return this; }
            @Override public Request request() {
                return new Request.Builder().url("https://example.invalid/").build();
            }
            @Override public Timeout timeout() { return Timeout.NONE; }
        };
    }

    @Test
    public void failedPageCanBeRetriedAtTheSameCursor() throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-retry", inboxJson("conv-a", 20));
        repository.refreshInboxPage().ignoreElement().blockingAwait();
        when(messageApi.getConversations(eq(30), eq("cursor-retry")))
                .thenReturn(asCall(Response.error(503, ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), "{}"))))
                .thenReturn(asCall(inboxResponse(inboxJson("conv-b", 10), null)));

        Result<Boolean> failed = repository.loadNextInboxPage().blockingGet();
        Result<Boolean> retried = repository.loadNextInboxPage().blockingGet();

        assertTrue(failed instanceof Result.Failure<?>);
        assertTrue("retry should be successful: " + retried, retried instanceof Result.Success<?>);
        assertFalse(((Result.Success<Boolean>) retried).getValue());
        assertEquals(java.util.Set.of("conv-a", "conv-b"), dao().rows.keySet());
        verify(messageApi, times(2)).getConversations(eq(30), eq("cursor-retry"));
    }

    @Test
    public void nextPageDuringResetWindowReportsStaleInsteadOfExhausted() throws Exception {
        buildRepository();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger executes =
                new java.util.concurrent.atomic.AtomicInteger();
        when(messageApi.getConversations(eq(30), isNull())).thenReturn(blockingInboxCall(
                inboxJson("conv-a", 20), "cursor-page-2", entered, release, executes));

        Thread refresher = new Thread(
                () -> repository.refreshInboxPage().blockingGet(), "inbox-refresh");
        refresher.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        // The fresh walk's first page is still in flight, so the cleared cursor
        // means mid-reset — the call must not resolve as an exhausted inbox.
        Result<Boolean> midReset = repository.loadNextInboxPage().blockingGet();

        release.countDown();
        refresher.join(5_000);

        assertTrue(midReset instanceof Result.Failure<?>);
        assertEquals(
                new ApiError.Unknown(ConversationRepository.ERROR_INBOX_PAGE_STALE),
                ((Result.Failure<?>) midReset).getError());

        // Once page one lands, paging continues normally at the new cursor.
        stubInboxPage("cursor-page-2", null, inboxJson("conv-b", 10));
        Result<Boolean> next = repository.loadNextInboxPage().blockingGet();
        assertTrue(next instanceof Result.Success<?>);
        assertFalse(((Result.Success<Boolean>) next).getValue());
        verify(messageApi).getConversations(eq(30), eq("cursor-page-2"));
    }

    @Test
    public void supersededRefreshReportsStaleInsteadOfExhausted() throws Exception {
        buildRepository();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger executes =
                new java.util.concurrent.atomic.AtomicInteger();
        when(messageApi.getConversations(eq(30), isNull())).thenReturn(blockingInboxCall(
                inboxJson("conv-a", 20), null, entered, release, executes));

        java.util.concurrent.atomic.AtomicReference<Result<Boolean>> staleResult =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread first = new Thread(
                () -> staleResult.set(repository.refreshInboxPage().blockingGet()),
                "inbox-refresh-stale");
        first.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        // A newer refresh's reset is eager: building the call already bumped
        // the generation and cleared the walk cursor while the previous walk's
        // page one is still in flight — the same interleaving a push-triggered
        // refreshInbox() creates. (The returned Single is left unsubscribed:
        // under the trampoline scheduler a second tracked request cannot run
        // until the first finishes.)
        repository.refreshInboxPage();
        release.countDown();
        first.join(5_000);

        Result<Boolean> stale = staleResult.get();
        assertTrue(stale instanceof Result.Failure<?>);
        assertEquals(
                new ApiError.Unknown(ConversationRepository.ERROR_INBOX_PAGE_STALE),
                ((Result.Failure<?>) stale).getError());
    }

    @Test
    public void supersededPageCannotPersistOrSeedReadWatermark() throws Exception {
        buildRepository();
        java.util.concurrent.atomic.AtomicReference<Single<Result<Boolean>>> latest =
                new java.util.concurrent.atomic.AtomicReference<>();
        racePageBeforeWrite(() -> latest.set(repository.refreshInboxPage()));

        stubInboxPage(null, null, "[{\"id\":\"old-only\",\"type\":\"GROUP\","
                + "\"title\":\"Old\",\"members\":[],\"lastReadSeq\":20}]");
        Result<Boolean> old = repository.refreshInboxPage().blockingGet();

        assertTrue(latest.get() != null);
        assertTrue(old instanceof Result.Failure<?>);
        assertFalse("superseded page must not write its stale rows", dao().rows.containsKey("old-only"));
        assertEquals(0L, repository.peekMyLastReadSeq("old-only"));
        verify(messageRepository, never()).adoptInboxReadSeqFromCache(eq("old-only"), org.mockito.ArgumentMatchers.anyLong());
        verify(messageRepository, never()).onInboxPagePersistCompleted();

        stubInboxPage(null, null, "[{\"id\":\"new-only\",\"type\":\"GROUP\","
                + "\"title\":\"New\",\"members\":[],\"lastReadSeq\":30}]");
        assertTrue(latest.get().blockingGet() instanceof Result.Success<?>);
        assertEquals(java.util.Set.of("new-only"), dao().rows.keySet());
        assertEquals(30L, repository.peekMyLastReadSeq("new-only"));
        verify(messageRepository).onInboxPagePersistCompleted();
    }

    @Test
    public void pageMergePreservesLocalActivityAndReceiptWhileWaitingForWriter() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-a", 20)).blockingAwait();
        racePageBeforeWrite(() -> {
            dao().updateLastMessage("conv-a", 60L, "local-newer", "peer", 60L,
                    false, "TEXT").blockingAwait();
            dao().bumpPeerReadSeq("conv-a", 40L).blockingAwait();
        });
        stubInboxPage(null, null, inboxJson("conv-a", 30));

        assertTrue(repository.refreshInboxPage().blockingGet() instanceof Result.Success<?>);

        ConversationEntity row = dao().rows.get("conv-a");
        assertEquals("page must not overwrite a newer local activity", 60L, row.getLastMessageSeq());
        assertEquals("local-newer", row.getLastMessageContent());
        assertEquals(40L, row.getPeerReadSeq());
    }

    /** Same race at either old async snapshot or new writer acquisition boundary. */
    private void racePageBeforeWrite(Runnable race) {
        AtomicBoolean once = new AtomicBoolean();
        Runnable runOnce = () -> {
            if (once.compareAndSet(false, true)) race.run();
        };
        // Old path: Room's asynchronous read has snapshotted existing rows.
        dao().beforeNextByIdsResult = runOnce;
        // Transactional path: a writer was queued and the race happened before
        // its callback acquired the writer (no lock or DB transaction held yet).
        doAnswer(invocation -> {
            runOnce.run();
            Runnable transaction = invocation.getArgument(0);
            transaction.run();
            return null;
        }).when(appDatabase).runInTransaction(any(Runnable.class));
    }

    @Test
    public void duplicateConversationAcrossPagesIsUpsertedOnceWithoutActivityRegression()
            throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-duplicate", inboxJson("shared", 80, "top", 100));
        repository.refreshInboxPage().ignoreElement().blockingAwait();
        stubInboxPage("cursor-duplicate", null, inboxJson("shared", 70, "older", 50));

        repository.loadNextInboxPage().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("shared", "top", "older"), dao().rows.keySet());
        assertEquals(80L, dao().rows.get("shared").getLastMessageSeq());
    }

    @Test
    public void refreshBetweenPagesKeepsConversationMovedByNewMessageInStableOrder()
            throws Exception {
        buildRepository();
        stubInboxPage(null, "cursor-before-message", inboxJson("top-a", 100, "top-b", 90));
        repository.refreshInboxPage().ignoreElement().blockingAwait();

        // This conversation was below page one, then its new message moved it to the top.
        stubInboxPage(null, "cursor-after-message", inboxJson("moved", 110, "top-a", 100));
        repository.refreshInboxPage().ignoreElement().blockingAwait();
        stubInboxPage("cursor-after-message", null, inboxJson("top-b", 90, "older", 80));
        repository.loadNextInboxPage().ignoreElement().blockingAwait();

        List<ConversationEntity> ordered = dao().inboxFlow().blockingFirst();
        assertEquals(List.of("moved", "top-a", "top-b", "older"), ordered.stream()
                .map(ConversationEntity::getId).toList());
        verify(messageApi, never()).getConversations(eq(30), eq("cursor-before-message"));
    }

    @Test
    public void groupDetailFollowsResponseCursorToLaterInboxPages() throws Exception {
        buildRepository();
        String firstPage = "[{\"id\":\"conv-first\",\"type\":\"GROUP\",\"title\":\"First\",\"members\":[]}]";
        String secondPage = "[{\"id\":\"conv-target\",\"type\":\"GROUP\",\"title\":\"Target\",\"members\":[]}]";
        Headers headers = new Headers.Builder().add("X-Next-Cursor", "cursor-page-2").build();
        when(messageApi.getConversations(eq(100), isNull())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), firstPage), headers)));
        when(messageApi.getConversations(eq(100), eq("cursor-page-2"))).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), secondPage))));

        Result<GroupDetail> result = repository.groupDetail("conv-target").blockingGet();

        assertEquals("Target", ((Result.Success<GroupDetail>) result).getValue().getTitle());
        verify(messageApi, times(1)).getConversations(eq(100), isNull());
        verify(messageApi, times(1)).getConversations(eq(100), eq("cursor-page-2"));
    }

    @Test
    public void groupDetailReadsTheArchivedInboxWhenRoomFlagsTheGroupArchived() throws Exception {
        buildRepository();
        dao().upsert(withPreferences(conversation("conv-target"), false, null, true, false))
                .blockingAwait();
        String archivedPage = "[{\"id\":\"conv-target\",\"type\":\"GROUP\","
                + "\"title\":\"Archived Team\",\"archived\":true,\"members\":["
                + "{\"userId\":\"u-1\",\"displayName\":\"An\",\"role\":\"ADMIN\"}]}]";
        when(messageApi.getArchivedConversations(eq(100), isNull())).thenReturn(
                asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), archivedPage))));
        when(messageApi.getConversations(eq(100), isNull())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), "[]"))));

        Result<GroupDetail> result = repository.groupDetail("conv-target").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        GroupDetail detail = ((Result.Success<GroupDetail>) result).getValue();
        assertEquals("Archived Team", detail.getTitle());
        assertEquals(1, detail.getMembers().size());
        assertEquals("An", detail.getMembers().get(0).getDisplayName());
        verify(messageApi, never()).getConversations(any(), any());
    }

    @Test
    public void groupDetailMapsPerMemberReadWatermarksAndKeepsHiddenNulls() throws Exception {
        buildRepository();
        String page = "[{\"id\":\"conv-target\",\"type\":\"GROUP\",\"title\":\"Receipts\","
                + "\"members\":["
                + "{\"userId\":\"u-1\",\"displayName\":\"An\",\"role\":\"MEMBER\","
                + "\"lastReadSeq\":12,\"lastDeliveredSeq\":15},"
                + "{\"userId\":\"u-2\",\"displayName\":\"Binh\",\"role\":\"MEMBER\","
                + "\"lastReadSeq\":0,\"lastDeliveredSeq\":null},"
                + "{\"userId\":\"u-3\",\"displayName\":\"Chi\",\"role\":\"MEMBER\"}]}]";
        when(messageApi.getConversations(eq(100), isNull())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), page))));

        Result<GroupDetail> result = repository.groupDetail("conv-target").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        GroupDetail detail = ((Result.Success<GroupDetail>) result).getValue();
        assertEquals(3, detail.getMembers().size());
        assertEquals(Long.valueOf(12L), detail.getMembers().get(0).getLastReadSeq());
        assertEquals(Long.valueOf(15L), detail.getMembers().get(0).getLastDeliveredSeq());
        assertEquals(Long.valueOf(0L), detail.getMembers().get(1).getLastReadSeq());
        assertNull(detail.getMembers().get(1).getLastDeliveredSeq());
        assertNull(detail.getMembers().get(2).getLastReadSeq());
        assertNull(detail.getMembers().get(2).getLastDeliveredSeq());
    }

    @Test
    public void groupDetailFallsBackToTheArchivedInboxWhenTheLocalRowIsMissing() throws Exception {
        buildRepository();
        when(messageApi.getConversations(eq(100), isNull())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), "[]"))));
        String archivedPage = "[{\"id\":\"conv-target\",\"type\":\"GROUP\","
                + "\"title\":\"Archived Team\",\"archived\":true,\"members\":[]}]";
        when(messageApi.getArchivedConversations(eq(100), isNull())).thenReturn(
                asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), archivedPage))));

        Result<GroupDetail> result = repository.groupDetail("conv-target").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals("Archived Team", ((Result.Success<GroupDetail>) result).getValue().getTitle());
    }

    @Test
    public void groupDetailFallsBackToTheDefaultInboxWhenTheLocalArchivedFlagIsStale()
            throws Exception {
        buildRepository();
        dao().upsert(withPreferences(conversation("conv-target"), false, null, true, false))
                .blockingAwait();
        when(messageApi.getArchivedConversations(eq(100), isNull())).thenReturn(
                asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), "[]"))));
        when(messageApi.getConversations(eq(100), isNull())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"),
                        "[{\"id\":\"conv-target\",\"type\":\"GROUP\",\"title\":\"Team\","
                                + "\"members\":[]}]"))));

        Result<GroupDetail> result = repository.groupDetail("conv-target").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals("Team", ((Result.Success<GroupDetail>) result).getValue().getTitle());
    }

    @Test
    public void groupDetailMissesEachEmptyVariantWithASingleRequest() throws Exception {
        buildRepository();
        when(messageApi.getConversations(eq(100), isNull())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), "[]"))));
        when(messageApi.getArchivedConversations(eq(100), isNull())).thenReturn(
                asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), "[]"))));

        Result<GroupDetail> result = repository.groupDetail("conv-gone").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        verify(messageApi, times(1)).getConversations(eq(100), isNull());
        verify(messageApi, times(1)).getArchivedConversations(eq(100), isNull());
    }

    @Test
    public void groupAvatarReadStopsAfterConfiguredByteCap() throws Exception {
        buildRepository();
        Uri uri = org.mockito.Mockito.mock(Uri.class);
        int maxBytes = 25 * 1024 * 1024;
        int[] consumed = {0};
        InputStream input = new InputStream() {
            @Override
            public int read() {
                return consumed[0]++ < maxBytes * 2 ? 0 : -1;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                int remaining = maxBytes * 2 - consumed[0];
                if (remaining <= 0) return -1;
                int count = Math.min(length, remaining);
                Arrays.fill(buffer, offset, offset + count, (byte) 0);
                consumed[0] += count;
                return count;
            }
        };
        ContentResolver resolver = org.mockito.Mockito.mock(ContentResolver.class);
        when(context.getContentResolver()).thenReturn(resolver);
        when(resolver.openInputStream(uri)).thenReturn(input);

        Result<Void> result = repository.setGroupAvatar("conv-g", uri).blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertTrue(consumed[0] <= maxBytes + 64 * 1024);
        verify(groupApi, never()).uploadAvatar(any(), any(MultipartBody.Part.class));
    }

    @Test
    public void groupAvatarUploadStripsXmpLocationMetadataBeforeSending() throws Exception {
        buildRepository();
        Uri uri = org.mockito.Mockito.mock(Uri.class);
        when(uri.getLastPathSegment()).thenReturn("team.jpg");
        byte[] prefix = "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);
        byte[] gps = "exif:GPSLatitude=47.6 exif:GPSLongitude=-122.3"
                .getBytes(StandardCharsets.US_ASCII);
        java.io.ByteArrayOutputStream payload = new java.io.ByteArrayOutputStream();
        payload.write(prefix);
        payload.write(gps);
        int segLen = payload.size() + 2;
        java.io.ByteArrayOutputStream jpeg = new java.io.ByteArrayOutputStream();
        jpeg.write(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe1,
                (byte) (segLen >>> 8), (byte) segLen});
        payload.writeTo(jpeg);
        jpeg.write(new byte[] {(byte) 0xff, (byte) 0xda, 0, 2, 1, 2, 3});
        byte[] original = jpeg.toByteArray();

        ContentResolver resolver = org.mockito.Mockito.mock(ContentResolver.class);
        when(context.getContentResolver()).thenReturn(resolver);
        when(resolver.getType(uri)).thenReturn("image/jpeg");
        when(resolver.openInputStream(uri)).thenReturn(new java.io.ByteArrayInputStream(original));
        when(groupApi.uploadAvatar(eq("conv-g"), any(MultipartBody.Part.class)))
                .thenReturn(asCall(Response.success(
                        new com.nexachat.core.network.dto.AvatarResponse("/avatars/g.jpg"))));

        Result<Void> result = repository.setGroupAvatar("conv-g", uri).blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        ArgumentCaptor<MultipartBody.Part> partCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        verify(groupApi).uploadAvatar(eq("conv-g"), partCaptor.capture());
        okio.Buffer uploaded = new okio.Buffer();
        partCaptor.getValue().body().writeTo(uploaded);
        String uploadedAscii = new String(uploaded.readByteArray(), StandardCharsets.US_ASCII);
        assertFalse(uploadedAscii.contains("GPSLatitude"));
        assertFalse(uploadedAscii.contains("http://ns.adobe.com/xap/1.0/"));
    }

    @Test
    public void directRowSeedsPeerPresenceAndExposesItOnTheSummary() throws Exception {
        buildRepository();
        String json = "[{\"id\":\"conv-d\",\"type\":\"DIRECT\","
                + "\"otherUser\":{\"userId\":\"u-peer\",\"displayName\":\"Peer\"},"
                + "\"peerPresence\":{\"online\":true,\"lastSeenAt\":null}}]";
        when(messageApi.getConversations(any(), any())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), json))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        presenceFlow.onNext(Map.of("u-peer", new PeerPresence(true, null)));
        ConversationSummary summary = repository.inboxFlow().blockingFirst().get(0);

        assertEquals("u-peer", summary.getOtherUserId());
        assertEquals(new PeerPresence(true, null), summary.getPeerPresence());
        verify(presenceRepository).seed(eq(Map.of("u-peer", new PeerPresence(true, null))));
    }

    @Test
    public void deletedLastMessageIsFlaggedForTheNeutralInboxSnippet() throws Exception {
        buildRepository();
        String json = "[{\"id\":\"conv-d\",\"type\":\"DIRECT\",\"lastMessageSeq\":7,"
                + "\"lastMessage\":{\"seq\":7,\"type\":\"TEXT\",\"content\":null,"
                + "\"deletedAt\":\"2026-11-03T11:00:00Z\"}}]";
        when(messageApi.getConversations(any(), any())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), json))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        ConversationSummary summary = repository.inboxFlow().blockingFirst().get(0);

        assertEquals(true, summary.getLastMessageDeleted());
        assertEquals(null, summary.getLastMessageContent());
    }

    @Test
    public void refreshInboxExposesLastMessageSenderIdOnSummariesForOwnPrefix() throws Exception {
        buildRepository();
        when(context.getString(eq(com.nexachat.R.string.inbox_preview_you), any()))
                .thenAnswer(invocation -> "You: " + invocation.getArgument(1));
        String createdAt = "2026-11-03T11:00:00Z";
        String json = "[{\"id\":\"conv-own\",\"type\":\"DIRECT\",\"lastMessageSeq\":7,"
                + "\"lastMessage\":{\"seq\":7,\"type\":\"TEXT\",\"content\":\"hello\","
                + "\"senderId\":\"" + MY_ID + "\",\"createdAt\":\"" + createdAt + "\"}}]";
        when(messageApi.getConversations(any(), any())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), json))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        ConversationSummary summary = repository.inboxFlow().blockingFirst().get(0);

        assertEquals(MY_ID, summary.getLastMessageSenderId());
        assertEquals("You: hello",
                com.nexachat.feature.inbox.adapter.ConversationPreviewHelper.previewText(
                        context, summary, MY_ID));
    }

    @Test
    public void authoritativeInboxPullRewindsLastSenderAfterDeleteWithoutStalePrefix() throws Exception {
        buildRepository();
        when(context.getString(eq(com.nexachat.R.string.inbox_preview_you), any()))
                .thenAnswer(invocation -> "You: " + invocation.getArgument(1));
        InboxLastSenderStore store = lastSenderStore();
        // The newest message observed live was seq 11 from peer B.
        store.recordLive("conv-rewind", 11L, "peer-b");
        assertEquals("peer-b", store.senderIdFor("conv-rewind", 11L));
        dao().upsert(directConversation("conv-rewind", 10)).blockingAwait();

        // Message 11 was deleted/expired; the authoritative inbox row is seq 10 from the caller.
        String json = "[{\"id\":\"conv-rewind\",\"type\":\"DIRECT\",\"lastMessageSeq\":10,"
                + "\"lastMessage\":{\"seq\":10,\"type\":\"TEXT\",\"content\":\"from A\","
                + "\"senderId\":\"" + MY_ID + "\",\"createdAt\":\"2026-11-03T11:00:00Z\"}}]";
        when(messageApi.getConversations(any(), any())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), json))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        ConversationSummary summary = repository.inboxFlow().blockingFirst().get(0);

        assertEquals("authoritative row must rewind to seq 10", 10L, summary.getLastMessageSeq());
        assertEquals("sender identity must resolve to the authoritative row",
                MY_ID, summary.getLastMessageSenderId());
        assertNull("deleted seq 11 must not keep a stale identity",
                store.senderIdFor("conv-rewind", 11L));
        assertEquals("You: from A",
                com.nexachat.feature.inbox.adapter.ConversationPreviewHelper.previewText(
                        context, summary, MY_ID));
        assertEquals("a stale sender must never receive an own prefix",
                "from A",
                com.nexachat.feature.inbox.adapter.ConversationPreviewHelper.previewText(
                        context, summary, "peer-b"));
    }

    @Test
    public void directRowWithoutPeerPresenceClearsStalePresenceSeed() throws Exception {
        buildRepository();
        presenceFlow.onNext(Map.of("u-peer", new PeerPresence(true, null)));
        doAnswer(invocation -> {
            String userId = invocation.getArgument(0);
            Map<String, PeerPresence> next = new LinkedHashMap<>(presenceFlow.getValue());
            next.remove(userId);
            presenceFlow.onNext(Collections.unmodifiableMap(next));
            return null;
        }).when(presenceRepository).clear(any());
        when(messageApi.getConversations(any(), any())).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"),
                        "[{\"id\":\"conv-d\",\"type\":\"DIRECT\","
                                + "\"otherUser\":{\"userId\":\"u-peer\"}}]"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertTrue("stale peer presence remained visible", presenceFlow.getValue().isEmpty());
        verify(presenceRepository).clear("u-peer");
    }

    @Test
    public void conversationUpdatedSignalsOnlyMatchingGroupDetailListener() {
        buildRepository();
        TestSubscriber<Boolean> updates = repository.groupUpdates("conv-a").test();
        chatEvents.onNext(new ChatEvent.ConversationUpdated("conv-a"));
        updates.assertValue(Boolean.TRUE);

        chatEvents.onNext(new ChatEvent.ConversationUpdated("conv-b"));
        chatEvents.onNext(new ChatEvent.ConversationUpdated(null));
        updates.assertValueCount(1).assertNoErrors();
        updates.cancel();
    }

    @Test
    public void removalEventsDoNotAccumulateDisposables() {
        buildRepository();
        int baseline = repository.subscriptionCount();

        for (int index = 0; index < 20; index++) {
            chatEvents.onNext(new ChatEvent.ConversationUpdated(
                    "conv-" + index, "MEMBER_REMOVED", List.of("other-member")));
        }

        assertEquals("one-shot removal subscriptions must not be retained",
                baseline, repository.subscriptionCount());
    }

    @Test
    public void wallpaperUpdatedPushPatchesRoomImmediately() {
        buildRepository();
        dao().upsert(conversation("conv-wp", 100)).blockingAwait();

        chatEvents.onNext(new ChatEvent.ConversationUpdated(
                "conv-wp", "WALLPAPER_UPDATED", List.of(), null, null, null,
                "photo:abc123def456", 40));

        assertEquals("photo:abc123def456", dao().rows.get("conv-wp").getWallpaperKey());
        assertEquals(40, dao().rows.get("conv-wp").getWallpaperDim());
    }

    @Test
    public void messageCreatedBurstCollapsesToOneRefresh() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepository();
        stubInbox(List.of());

        for (int index = 0; index < 60; index++) {
            emitMessageCreated("conv-burst", index);
        }
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void sustainedMessageBurstKeepsAtMostOneRefreshInFlight() throws Exception {
        TestScheduler clock = virtualClock();
        when(tokenStore.readTokens()).thenReturn(
                Maybe.just(new Tokens(jwtFor(MY_ID), Long.MAX_VALUE, "refresh"))
                        .delay(1, TimeUnit.SECONDS, clock));
        buildRepository();
        stubInbox(List.of());

        for (int index = 0; index < 60; index++) {
            emitMessageCreated("conv-storm", index);
            clock.advanceTimeBy(500, TimeUnit.MILLISECONDS);
        }
        clock.advanceTimeBy(2, TimeUnit.SECONDS);

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void resyncRequestBurstCoalescesToOneRefresh() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepository();
        stubInbox(List.of());

        for (int index = 0; index < 10; index++) {
            resyncRequests.onNext(new Object());
        }
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void resyncAndPushBurstsShareOneRefresh() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepository();
        stubInbox(List.of());

        for (int index = 0; index < 30; index++) {
            emitMessageCreated("conv-fanin", index);
            resyncRequests.onNext(new Object());
        }
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void singleMessageCreatedStillTriggersOneRefresh() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepository();
        stubInbox(List.of());

        emitMessageCreated("conv-single", 0);
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void singleResyncRequestStillTriggersOneRefresh() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepository();
        stubInbox(List.of());

        resyncRequests.onNext(new Object());
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        verify(messageApi, times(1)).getConversations(eq(30), isNull());
    }

    @Test
    public void unexpectedRefreshErrorDoesNotKillTheRefreshPump() throws Exception {
        TestScheduler clock = virtualClock();
        // RxJavaPlugins is JVM-global, and a previous test using a real io pool
        // can deliver an unrelated late undeliverable error while this handler
        // is installed. Track the injected refresh failure specifically.
        List<Throwable> escapedErrors = new java.util.concurrent.CopyOnWriteArrayList<>();
        RxJavaPlugins.setErrorHandler(escapedErrors::add);
        try {
            buildRepository();
            doThrow(new RuntimeException("room blew up"))
                    .when(messageApi).getConversations(any(), any());

            resyncRequests.onNext(new Object());
            clock.advanceTimeBy(1, TimeUnit.SECONDS);
            verify(messageApi, times(1)).getConversations(eq(30), isNull());

            doReturn(asCall(inboxResponse("[]", null)))
                    .when(messageApi).getConversations(any(), any());
            resyncRequests.onNext(new Object());
            clock.advanceTimeBy(1, TimeUnit.SECONDS);

            verify(messageApi, times(2)).getConversations(eq(30), isNull());
            assertTrue(
                    "refresh failure escaped to RxJavaPlugins: " + escapedErrors,
                    escapedErrors.stream().noneMatch(ConversationRepositoryTest::mentionsRoomBlewUp));
        } finally {
            RxJavaPlugins.setErrorHandler(null);
        }
    }

    private static boolean mentionsRoomBlewUp(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if ("room blew up".equals(current.getMessage())) return true;
            if (current.getCause() == current) break;
        }
        return false;
    }

    @Test
    public void muteWritesThePresetInstantAndLocalFlag() {
        buildRepository();
        dao().upsert(conversation("conv-m")).blockingAwait();
        Instant until = Instant.parse("2026-11-10T01:00:00Z");
        when(settingsApi.mute(eq("conv-m"), eq(MuteRequest.until(until))))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        Result<Void> result = repository.muteConversation("conv-m", until).blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        ConversationEntity row = dao().rows.get("conv-m");
        assertTrue(row.isMuted());
        assertEquals(Long.valueOf(until.toEpochMilli()), row.getMutedUntilEpochMs());
    }

    @Test
    public void muteForeverSendsTheForeverFlagWithoutAnExpiry() {
        buildRepository();
        dao().upsert(conversation("conv-m")).blockingAwait();
        when(settingsApi.mute(eq("conv-m"), eq(MuteRequest.forever())))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        Result<Void> result = repository.muteConversationForever("conv-m").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        ConversationEntity row = dao().rows.get("conv-m");
        assertTrue(row.isMuted());
        assertNull(row.getMutedUntilEpochMs());
    }

    @Test
    public void failedUnmuteLeavesTheLocalMuteStateUntouched() {
        buildRepository();
        ConversationEntity muted = withPreferences(
                conversation("conv-m"), true, 2_000L, false, false);
        dao().upsert(muted).blockingAwait();
        when(settingsApi.unmute("conv-m")).thenReturn(asCall(Response.error(403,
                ResponseBody.create(okhttp3.MediaType.parse("application/json"),
                        "{\"error\":{\"code\":\"NOT_MEMBER\"}}"))));

        Result<Void> result = repository.unmuteConversation("conv-m").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertTrue(dao().rows.get("conv-m").isMuted());
        assertEquals(Long.valueOf(2_000L), dao().rows.get("conv-m").getMutedUntilEpochMs());
    }

    @Test
    public void markUnreadBumpsLocalBadgeAndRewindsWatermark() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        inboxReadWatermarkCache.adopt("conv-u", 5L);
        when(settingsApi.markUnread("conv-u"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        Result<Void> result = repository.markUnread("conv-u").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals(1, dao().rows.get("conv-u").getUnreadCount());
        assertEquals(4L, inboxReadWatermarkCache.peek("conv-u"));
        verify(settingsApi).markUnread("conv-u");
    }

    @Test
    public void markUnreadDoesNotBumpWhenAlreadyUnread() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        dao().incrementUnread("conv-u", 3).blockingAwait();
        inboxReadWatermarkCache.adopt("conv-u", 2L);
        // The server only rewinds an exactly fully-read conversation. This
        // 204 was an idempotent no-op: messages 3, 4 and 5 are still unread.
        when(settingsApi.markUnread("conv-u"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        Result<Void> result = repository.markUnread("conv-u").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals(3, dao().rows.get("conv-u").getUnreadCount());
        assertEquals("mark-unread replay must preserve the existing bookmark",
                2L, inboxReadWatermarkCache.peek("conv-u"));
        verify(settingsApi).markUnread("conv-u");
    }

    @Test
    public void markUnreadDoesNotInventBookmarkForAnAlreadyUnreadRow() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        dao().incrementUnread("conv-u", 5).blockingAwait();
        when(settingsApi.markUnread("conv-u"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        assertTrue(repository.markUnread("conv-u").blockingGet() instanceof Result.Success<?>);

        assertEquals(5, dao().rows.get("conv-u").getUnreadCount());
        assertEquals("mark-unread replay must not invent a read watermark",
                0L, inboxReadWatermarkCache.peek("conv-u"));
    }

    @Test
    public void failedMarkUnreadRollsTheLocalBadgeBack() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        inboxReadWatermarkCache.adopt("conv-u", 5L);
        when(settingsApi.markUnread("conv-u")).thenReturn(asCall(Response.error(403,
                ResponseBody.create(okhttp3.MediaType.parse("application/json"),
                        "{\"error\":{\"code\":\"NOT_MEMBER\"}}"))));

        Result<Void> result = repository.markUnread("conv-u").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(0, dao().rows.get("conv-u").getUnreadCount());
        assertEquals(5L, inboxReadWatermarkCache.peek("conv-u"));
    }

    @Test
    public void markReadUpToLatestClearsTheBadge() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        dao().incrementUnread("conv-u", 3).blockingAwait();
        when(messageApi.markRead(eq("conv-u"), eq(new ReadRequest(5))))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        Result<Void> result = repository.markReadUpToLatest("conv-u").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals(0, dao().rows.get("conv-u").getUnreadCount());
        assertEquals(5L, inboxReadWatermarkCache.peek("conv-u"));
        verify(messageApi).markRead(eq("conv-u"), eq(new ReadRequest(5)));
    }

    @Test
    public void failedMarkUnreadRollbackNeverDrivesBadgeBelowZero() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        // A concurrent markRead clears the badge between the local bump and the
        // API failure; the rollback must not decrement past zero.
        when(settingsApi.markUnread("conv-u")).thenReturn(racingCall(
                Response.error(500,
                        ResponseBody.create(okhttp3.MediaType.parse("application/json"),
                                "{\"error\":{\"code\":\"INTERNAL_ERROR\"}}")),
                () -> dao().clearUnread("conv-u").blockingAwait()));

        Result<Void> result = repository.markUnread("conv-u").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(0, dao().rows.get("conv-u").getUnreadCount());
    }

    @Test
    public void failedMarkReadRollbackKeepsConcurrentArrivals() {
        buildRepository();
        dao().upsert(conversation("conv-u", 5)).blockingAwait();
        dao().incrementUnread("conv-u", 3).blockingAwait();
        // New messages arrive after the local clear, before the rollback runs;
        // the rollback must not overwrite the newer, larger count additively.
        when(messageApi.markRead(eq("conv-u"), eq(new ReadRequest(5))))
                .thenReturn(racingCall(
                        Response.error(500,
                                ResponseBody.create(okhttp3.MediaType.parse("application/json"),
                                        "{\"error\":{\"code\":\"INTERNAL_ERROR\"}}")),
                        () -> dao().incrementUnread("conv-u", 5).blockingAwait()));

        Result<Void> result = repository.markReadUpToLatest("conv-u").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(5, dao().rows.get("conv-u").getUnreadCount());
    }

    @Test
    public void archiveAndUndoNeverOverlapServerCalls() throws Exception {
        java.util.concurrent.ExecutorService ioPool =
                java.util.concurrent.Executors.newCachedThreadPool(
                        runnable -> {
                            Thread thread = new Thread(runnable, "repo-io");
                            thread.setDaemon(true);
                            return thread;
                        });
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.from(ioPool));
        try {
        buildRepository();
        dao().upsert(conversation("conv-order")).blockingAwait();
        java.util.concurrent.atomic.AtomicInteger inFlight =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<String> callOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
        HoldVoidCall heldArchive = new HoldVoidCall();
        when(settingsApi.archive("conv-order")).thenAnswer(invocation -> {
            callOrder.add("archive");
            return trackedVoidCall(heldArchive, inFlight);
        });
        java.util.concurrent.CountDownLatch unarchiveStarted =
                new java.util.concurrent.CountDownLatch(1);
        when(settingsApi.unarchive("conv-order")).thenAnswer(invocation -> {
            callOrder.add("unarchive");
            unarchiveStarted.countDown();
            return asCall(Response.<Void>success(204, null));
        });

        Thread archiveThread = new Thread(
                () -> repository.setConversationArchived("conv-order", true).subscribe(),
                "archive-order");
        archiveThread.start();
        heldArchive.awaitExecuteReached();
        assertEquals(1, inFlight.get());

        assertTrue(repository.setConversationArchived("conv-order", false).blockingGet()
                instanceof Result.Success<?>);
        assertEquals(java.util.List.of("archive"), callOrder);
        assertEquals(1, inFlight.get());

        heldArchive.completeSuccess();
        archiveThread.join(5_000);
        assertTrue(unarchiveStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(java.util.List.of("archive", "unarchive"), callOrder);
        assertFalse(dao().rows.get("conv-order").isArchived());
        assertEquals(0, inFlight.get());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
            ioPool.shutdownNow();
        }
    }

    @Test
    public void archiveUndoArchiveCoalescesFollowUpServerWork() throws Exception {
        java.util.concurrent.ExecutorService ioPool =
                java.util.concurrent.Executors.newCachedThreadPool(
                        runnable -> {
                            Thread thread = new Thread(runnable, "repo-io-coalesce");
                            thread.setDaemon(true);
                            return thread;
                        });
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.from(ioPool));
        try {
        buildRepository();
        dao().upsert(conversation("conv-coalesce")).blockingAwait();
        java.util.List<String> callOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
        HoldVoidCall heldArchive = new HoldVoidCall();
        when(settingsApi.archive("conv-coalesce")).thenAnswer(invocation -> {
            callOrder.add("archive");
            return heldArchive;
        });
        when(settingsApi.unarchive("conv-coalesce")).thenAnswer(invocation -> {
            callOrder.add("unarchive");
            return asCall(Response.<Void>success(204, null));
        });

        Thread archiveThread = new Thread(
                () -> repository.setConversationArchived("conv-coalesce", true).subscribe(),
                "coalesce-flight");
        archiveThread.start();
        heldArchive.awaitExecuteReached();
        repository.setConversationArchived("conv-coalesce", false).ignoreElement().blockingAwait();
        repository.setConversationArchived("conv-coalesce", true).ignoreElement().blockingAwait();

        heldArchive.completeSuccess();
        archiveThread.join(5_000);

        assertEquals(java.util.List.of("archive"), callOrder);
        assertTrue(dao().rows.get("conv-coalesce").isArchived());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
            ioPool.shutdownNow();
        }
    }

    @Test
    public void muteWhileArchiveInFlightQueuesServerMuteCall() throws Exception {
        java.util.concurrent.ExecutorService ioPool =
                java.util.concurrent.Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(runnable, "repo-io-mute");
                    thread.setDaemon(true);
                    return thread;
                });
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.from(ioPool));
        try {
            buildRepository();
            dao().upsert(conversation("conv-mute-order")).blockingAwait();
            java.util.List<String> callOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
            HoldVoidCall heldMute = new HoldVoidCall();
            when(settingsApi.mute(eq("conv-mute-order"), eq(MuteRequest.forever())))
                    .thenAnswer(invocation -> {
                        callOrder.add("mute");
                        return heldMute;
                    });
            java.util.concurrent.CountDownLatch unmuteStarted =
                    new java.util.concurrent.CountDownLatch(1);
            when(settingsApi.unmute("conv-mute-order")).thenAnswer(invocation -> {
                callOrder.add("unmute");
                unmuteStarted.countDown();
                return asCall(Response.<Void>success(204, null));
            });

            Thread muteThread = new Thread(
                    () -> repository.muteConversationForever("conv-mute-order").subscribe(),
                    "mute-flight");
            muteThread.start();
            heldMute.awaitExecuteReached();
            assertTrue(repository.unmuteConversation("conv-mute-order").blockingGet()
                    instanceof Result.Success<?>);
            assertEquals(java.util.List.of("mute"), callOrder);

            heldMute.completeSuccess();
            muteThread.join(5_000);
            assertTrue(unmuteStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(java.util.List.of("mute", "unmute"), callOrder);
            assertFalse(dao().rows.get("conv-mute-order").isMuted());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
            ioPool.shutdownNow();
        }
    }

    @Test
    public void failedLatestArchiveRollsBackToServerConfirmedNotRoomRace() {
        buildRepository();
        dao().upsert(conversation("conv-rollback")).blockingAwait();
        when(settingsApi.archive("conv-rollback")).thenReturn(asCall(Response.<Void>success(204, null)));
        when(settingsApi.unarchive("conv-rollback")).thenReturn(asCall(Response.error(503,
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), "{}"))));

        repository.setConversationArchived("conv-rollback", true).ignoreElement().blockingAwait();
        assertTrue(dao().rows.get("conv-rollback").isArchived());

        Result<Void> undo = repository.setConversationArchived("conv-rollback", false).blockingGet();
        assertTrue(undo instanceof Result.Failure<?>);
        assertTrue(dao().rows.get("conv-rollback").isArchived());
    }

    @Test
    public void syncDuringArchiveLanePreservesOptimisticUndo() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-sync")).blockingAwait();
        HoldVoidCall heldArchive = new HoldVoidCall();
        when(settingsApi.archive("conv-sync")).thenReturn(heldArchive);
        when(settingsApi.unarchive("conv-sync"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        Thread archiveThread = new Thread(
                () -> repository.setConversationArchived("conv-sync", true).subscribe(),
                "sync-lane");
        archiveThread.start();
        heldArchive.awaitExecuteReached();
        repository.setConversationArchived("conv-sync", false).ignoreElement().blockingAwait();
        assertFalse(dao().rows.get("conv-sync").isArchived());

        stubInboxPage(null, null, inboxJson(false, new Object[] {"conv-sync", 1}));
        repository.refreshInbox().ignoreElement().blockingAwait();
        assertFalse("sync must not flip row while lane still in flight",
                dao().rows.get("conv-sync").isArchived());

        heldArchive.completeSuccess();
        archiveThread.join(5_000);
    }

    @Test
    public void staleArchiveResponseDoesNotOverwriteNewerUndo() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-race")).blockingAwait();
        HoldVoidCall heldArchive = new HoldVoidCall();
        when(settingsApi.archive("conv-race")).thenReturn(heldArchive);
        when(settingsApi.unarchive("conv-race"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        java.util.concurrent.CountDownLatch firstCompleted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Result<Void>> firstResult =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread archiveThread = new Thread(
                () -> repository.setConversationArchived("conv-race", true).subscribe(
                        result -> {
                            firstResult.set(result);
                            firstCompleted.countDown();
                        },
                        error -> {
                            throw new AssertionError(error);
                        }),
                "archive-race");
        archiveThread.start();
        heldArchive.awaitExecuteReached();
        assertTrue(dao().rows.get("conv-race").isArchived());

        assertEquals(
                new Result.Success<Void>(null),
                repository.setConversationArchived("conv-race", false).blockingGet());
        assertFalse(dao().rows.get("conv-race").isArchived());

        heldArchive.completeSuccess();
        assertTrue(firstCompleted.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(firstResult.get() instanceof Result.Success<?>);
        assertFalse("stale archive must not resurrect after undo",
                dao().rows.get("conv-race").isArchived());
        archiveThread.join(5_000);
    }

    @Test
    public void failedArchiveRollsBackOnlyWhenStillCurrent() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-fail")).blockingAwait();
        HoldVoidCall heldArchive = new HoldVoidCall();
        when(settingsApi.archive("conv-fail")).thenReturn(heldArchive);
        when(settingsApi.unarchive("conv-fail"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        java.util.concurrent.CountDownLatch firstCompleted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Result<Void>> firstResult =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread archiveThread = new Thread(
                () -> repository.setConversationArchived("conv-fail", true).subscribe(
                        result -> {
                            firstResult.set(result);
                            firstCompleted.countDown();
                        },
                        error -> {
                            throw new AssertionError(error);
                        }),
                "archive-fail");
        archiveThread.start();
        heldArchive.awaitExecuteReached();
        assertTrue(dao().rows.get("conv-fail").isArchived());
        repository.setConversationArchived("conv-fail", false).ignoreElement().blockingAwait();

        heldArchive.completeError(503);
        assertTrue(firstCompleted.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(firstResult.get() instanceof Result.Success<?>);
        assertFalse(dao().rows.get("conv-fail").isArchived());
        archiveThread.join(5_000);
    }

    @Test
    public void archiveAndUnarchiveWriteThroughToRoom() {
        buildRepository();
        dao().upsert(conversation("conv-a")).blockingAwait();
        when(settingsApi.archive("conv-a"))
                .thenReturn(asCall(Response.<Void>success(204, null)));
        when(settingsApi.unarchive("conv-a"))
                .thenReturn(asCall(Response.<Void>success(204, null)));

        repository.setConversationArchived("conv-a", true).ignoreElement().blockingAwait();
        assertTrue(dao().rows.get("conv-a").isArchived());

        repository.setConversationArchived("conv-a", false).ignoreElement().blockingAwait();
        assertFalse(dao().rows.get("conv-a").isArchived());
    }

    @Test
    public void aiOptOutReadsWritesAndClearsTheCallerState() {
        buildRepository();
        dao().upsert(conversation("conv-a")).blockingAwait();
        when(settingsApi.getAiOptOut("conv-a")).thenReturn(asCall(Response.success(
                new ConversationAiOptOutDto("conv-a", true))));
        when(settingsApi.optOutOfAi("conv-a")).thenReturn(asCall(Response.success(
                new ConversationAiOptOutDto("conv-a", true))));
        when(settingsApi.clearAiOptOut("conv-a")).thenReturn(asCall(Response.success(
                new ConversationAiOptOutDto("conv-a", false))));

        Result<Boolean> read = repository.getAiOptOut("conv-a").blockingGet();
        assertEquals(Boolean.TRUE, ((Result.Success<?>) read).getValue());
        assertTrue(dao().rows.get("conv-a").isAiOptOut());

        Result<Boolean> cleared = repository.setAiOptOut("conv-a", false).blockingGet();
        assertEquals(Boolean.FALSE, ((Result.Success<?>) cleared).getValue());
        assertFalse(dao().rows.get("conv-a").isAiOptOut());
    }

    @Test
    public void inboxPayloadWritesTheServerAiOptOutThrough() throws Exception {
        buildRepository();
        dao().upsert(conversation("conv-a")).blockingAwait();
        stubInboxPage(null, null,
                "[{\"id\":\"conv-a\",\"type\":\"GROUP\",\"title\":\"A\","
                        + "\"members\":[],\"aiOptOut\":true}]");

        repository.refreshInbox().ignoreElement().blockingAwait();
        assertTrue(dao().rows.get("conv-a").isAiOptOut());

        stubInboxPage(null, null,
                "[{\"id\":\"conv-a\",\"type\":\"GROUP\",\"title\":\"A\","
                        + "\"members\":[],\"aiOptOut\":false}]");

        repository.refreshInbox().ignoreElement().blockingAwait();
        assertFalse(dao().rows.get("conv-a").isAiOptOut());
    }

    @Test
    public void archivedInboxUsesTheArchivedEndpointAndPersistsTheFlag() {
        buildRepository();
        stubArchivedInbox("[{\"id\":\"conv-arch\",\"type\":\"GROUP\",\"title\":\"Arch\","
                + "\"archived\":true,\"members\":[]}]");

        Result<Boolean> result = repository.refreshInboxPage(true).blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertTrue(dao().rows.get("conv-arch").isArchived());
        verify(messageApi).getArchivedConversations(eq(30), isNull());
        verify(messageApi, never()).getConversations(any(), any());
    }

    @Test
    public void archivedPagingContinuesOnTheArchivedEndpoint() throws Exception {
        buildRepository();
        stubArchivedInboxPage(null, "cursor-arch-2", inboxJsonArchived("conv-a", 10));
        stubArchivedInboxPage("cursor-arch-2", null, inboxJsonArchived("conv-b", 5));

        Result<Boolean> first = repository.refreshInboxPage(true).blockingGet();
        assertTrue(((Result.Success<Boolean>) first).getValue());
        Result<Boolean> second = repository.loadNextInboxPage().blockingGet();

        assertFalse(((Result.Success<Boolean>) second).getValue());
        verify(messageApi).getArchivedConversations(eq(30), eq("cursor-arch-2"));
        verify(messageApi, never()).getConversations(any(), any());
        assertEquals(java.util.Set.of("conv-a", "conv-b"), dao().rows.keySet());
    }

    @Test
    public void completedWalksPruneOnlyTheirOwnInboxVariant() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-inbox"),
                withPreferences(conversation("conv-arch"), false, null, true, false)))
                .blockingAwait();
        stubInbox(List.of());
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInboxPage(false).ignoreElement().blockingAwait();

        assertFalse("default walk must not delete archived rows",
                dao().rows.containsKey("conv-inbox"));
        assertTrue(dao().rows.containsKey("conv-arch"));

        stubArchivedInbox("[]");
        repository.refreshInboxPage(true).ignoreElement().blockingAwait();

        assertTrue(dao().rows.isEmpty());
    }

    @Test
    public void pagedDefaultWalkPrunesOnlyConfirmedDefaultRows() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100),
                conversation("conv-removed", 120),
                withPreferences(conversation("conv-arch", 110), false, null, true, false)))
                .blockingAwait();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));

        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto(
                        "conv-a", List.of(), List.of(), List.of(), List.of(), 100L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a", "conv-arch"), dao().rows.keySet());
        ArgumentCaptor<SyncRequest> captor = ArgumentCaptor.forClass(SyncRequest.class);
        verify(messageApi).syncDeltas(captor.capture());
        List<String> confirmed = new ArrayList<>();
        for (SyncRequest.Watermark watermark : captor.getValue().getWatermarks()) {
            confirmed.add(watermark.getConversationId());
        }
        assertEquals(List.of("conv-removed"), confirmed);
    }

    @Test
    public void pagedArchivedWalkPrunesOnlyConfirmedArchivedRows() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                withPreferences(conversation("conv-arch-a", 100), false, null, true, false),
                withPreferences(conversation("conv-arch-removed", 120), false, null, true, false),
                conversation("conv-inbox", 130)))
                .blockingAwait();
        stubArchivedInboxPage(null, "cursor-arch-2", inboxJsonArchived("conv-arch-a", 100));

        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto(
                        "conv-arch-a", List.of(), List.of(), List.of(), List.of(), 100L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInboxPage(true).ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-arch-a", "conv-inbox"), dao().rows.keySet());
        ArgumentCaptor<SyncRequest> captor = ArgumentCaptor.forClass(SyncRequest.class);
        verify(messageApi).syncDeltas(captor.capture());
        List<String> confirmed = new ArrayList<>();
        for (SyncRequest.Watermark watermark : captor.getValue().getWatermarks()) {
            confirmed.add(watermark.getConversationId());
        }
        assertEquals(List.of("conv-arch-removed"), confirmed);
    }

    @Test
    public void selfRemovalDeletesTheConversationAndItsLocalCache() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();

        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_REMOVED", List.of("other-member"))).ignoreElement().blockingAwait();

        assertFalse(dao().rows.containsKey("conv-a"));
        verify(messageDao).deleteForConversationInTransaction("conv-a");
        verify(reactionDao).deleteForConversationInTransaction("conv-a");
        verify(pinDao).deleteForConversationInTransaction("conv-a");
        verify(outboxDao).deleteForConversationInTransaction("conv-a", MY_ID);
    }

    @Test
    public void selfRemovalEmitsANoticeWithTheGroupTitle() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();

        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_REMOVED", List.of("other-member"), null, "NexaChat Team"))
                .ignoreElement().blockingAwait();

        notices.assertValueCount(1);
        assertEquals("conv-a", notices.values().get(0).conversationId());
        assertEquals("NexaChat Team", notices.values().get(0).title());
    }

    @Test
    public void selfLeaveDoesNotEmitARemovalNotice() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();

        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_LEFT", List.of("other-member"), null, "NexaChat Team"))
                .ignoreElement().blockingAwait();

        notices.assertNoValues();
        assertFalse(dao().rows.containsKey("conv-a"));
    }

    @Test
    public void anotherMemberBeingRemovedDoesNotEmitANotice() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();

        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_REMOVED", List.of(MY_ID), null, "NexaChat Team"))
                .ignoreElement().blockingAwait();

        notices.assertNoValues();
        assertTrue(dao().rows.containsKey("conv-a"));
    }

    @Test
    public void selfRemovalNoticeIsHeldUntilASubscriberAttaches() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();

        // Nobody listens yet — the notice must be held, not dropped.
        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_REMOVED", List.of("other-member"), null, "NexaChat Team"))
                .ignoreElement().blockingAwait();

        TestSubscriber<ConversationRepository.SelfRemovalNotice> late =
                repository.selfRemovals().test();
        late.assertValueCount(1);
        assertEquals("conv-a", late.values().get(0).conversationId());
        assertEquals("NexaChat Team", late.values().get(0).title());
    }

    @Test
    public void pendingSelfRemovalNoticeIsConsumedOnce() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();
        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_REMOVED", List.of("other-member"))).ignoreElement().blockingAwait();

        repository.selfRemovals().test().assertValueCount(1);

        // Already consumed — a later attach must not replay it.
        repository.selfRemovals().test().assertNoValues();
    }

    @Test
    public void pendingSelfRemovalNoticeKeepsOnlyTheLatest() {
        buildRepository();
        dao().upsertAll(List.of(conversation("conv-a", 200), conversation("conv-b", 201)))
                .blockingAwait();
        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_REMOVED", List.of("other-member"))).ignoreElement().blockingAwait();
        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-b", "MEMBER_REMOVED", List.of("other-member"), null, "Team B"))
                .ignoreElement().blockingAwait();

        TestSubscriber<ConversationRepository.SelfRemovalNotice> late =
                repository.selfRemovals().test();

        late.assertValueCount(1);
        assertEquals("conv-b", late.values().get(0).conversationId());
        assertEquals("Team B", late.values().get(0).title());
    }

    @Test
    public void firstPageDeltaConfirmedPruneEmitsTheRemovalNotice() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100),
                conversation("conv-removed", 110),
                conversation("conv-page2", 10))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));
        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto(
                        "conv-a", List.of(), List.of(), List.of(), List.of(), 100L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInbox().ignoreElement().blockingAwait();

        notices.assertValueCount(1);
        assertEquals("conv-removed", notices.values().get(0).conversationId());
        assertEquals("conv-removed", notices.values().get(0).title());
    }

    @Test
    public void completedWalkConfirmedPruneEmitsTheRemovalNotice() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100),
                conversation("conv-removed", 80))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));
        stubInboxPage("cursor-page-2", null, inboxJson("conv-b", 50));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInboxPage().ignoreElement().blockingAwait();
        repository.loadNextInboxPage().ignoreElement().blockingAwait();

        notices.assertValueCount(1);
        assertEquals("conv-removed", notices.values().get(0).conversationId());
    }

    @Test
    public void singlePageDeltaConfirmedRemovalEmitsTheNotice() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 20), conversation("conv-gone", 25))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInbox(List.of(inboxDto("conv-a", 20)));
        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto(
                        "conv-a", List.of(), List.of(), List.of(), List.of(), 20L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInbox().ignoreElement().blockingAwait();

        notices.assertValueCount(1);
        assertEquals("conv-gone", notices.values().get(0).conversationId());
        assertEquals("conv-gone", notices.values().get(0).title());
    }

    @Test
    public void singlePageOmissionKeepsARowTheDeltaEndpointStillLists() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 20), conversation("conv-arch", 25))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        // The stale page omits conv-arch — e.g. the request was evaluated while
        // the conversation sat in the archived variant and a local undo landed
        // before the reconcile ran — but the delta endpoint still lists it
        // because an archive keeps the caller's membership. A page omission
        // alone must never delete a row: it survives, no removal, no notice.
        stubInbox(List.of(inboxDto("conv-a", 20)));
        SyncResponse deltaResponse = new SyncResponse(List.of(
                new SyncResponse.ConversationDeltaDto(
                        "conv-arch", List.of(), List.of(), List.of(), List.of(), 25L, false)),
                "2026-11-08T10:00:00Z");
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(deltaResponse)));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a", "conv-arch"), dao().rows.keySet());
        notices.assertNoValues();
    }

    @Test
    public void singlePagePruneDeletesOnlyAfterDeltaConfirmedMembershipLoss() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 20), conversation("conv-gone", 25))).blockingAwait();
        stubInbox(List.of(inboxDto("conv-a", 20)));
        // While the delta endpoint still lists the omitted row it survives;
        // the identical page deletes it once the server confirms the loss.
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(new SyncResponse(List.of(
                        new SyncResponse.ConversationDeltaDto("conv-gone",
                                List.of(), List.of(), List.of(), List.of(), 25L, false)),
                        "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        assertTrue(dao().rows.containsKey("conv-gone"));

        stubInbox(List.of(inboxDto("conv-a", 20)));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));
        repository.refreshInbox().ignoreElement().blockingAwait();

        assertEquals(java.util.Set.of("conv-a"), dao().rows.keySet());
    }

    @Test
    public void confirmedPruneOfADirectRowDoesNotAnnounceARemoval() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100), directConversation("conv-direct", 110)))
                .blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertFalse(dao().rows.containsKey("conv-direct"));
        notices.assertNoValues();
    }

    @Test
    public void confirmedPruneAfterAVoluntaryLeaveDoesNotAnnounceARemoval() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100), conversation("conv-left", 110))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        when(groupApi.leaveGroup("conv-left")).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), "{}"))));

        repository.leaveGroup("conv-left").ignoreElement().blockingAwait();
        assertFalse(dao().rows.containsKey("conv-left"));

        // A stale row image that still carries the left conversation — the
        // reconcile may have snapshotted local rows before the leave landed —
        // is pruned silently because the exit was voluntary.
        dao().upsert(conversation("conv-left", 110)).blockingAwait();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertFalse(dao().rows.containsKey("conv-left"));
        notices.assertNoValues();
    }

    @Test
    public void reconcilePrunesDeferWhileASyncDrainIsActiveAndRunAfterItEnds() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepositoryWithDrainProbe();
        dao().upsertAll(List.of(
                conversation("conv-a", 20), conversation("conv-gone", 25))).blockingAwait();
        // A fresh body per pull: the drain-end re-trigger re-fetches page one,
        // and a single-use mock response body would feed the second pull an
        // empty (authoritative) page instead of the fixture's rows.
        String page = inboxAdapter.toJson(List.of(inboxDto("conv-a", 20)));
        when(messageApi.getConversations(any(), any())).thenAnswer(invocation ->
                asCall(Response.success(ResponseBody.create(
                        okhttp3.MediaType.parse("application/json"), page))));
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenReturn(asCall(Response.success(
                new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        probe.beginDrain();                      // the reconnect drain holds the cache window
        resyncRequests.onNext(new Object());      // the same reconnect's debounced inbox refresh
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        assertTrue("the prune defers while the drain holds the cache window",
                dao().rows.containsKey("conv-gone"));
        assertTrue("the deferred prune is recorded on the drain probe",
                probe.suppressedPrunes.get() > 0);
        assertTrue(probe.isDrainActive());
        verify(messageApi, never()).syncDeltas(any(SyncRequest.class));
        verify(messageApi, times(1)).getConversations(eq(30), isNull());

        probe.endDrain(false, 0L);               // drain end fires the once-per-drain re-trigger
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals("the deferred reconcile converges after the drain",
                java.util.Set.of("conv-a"), dao().rows.keySet());
        verify(messageApi, times(2)).getConversations(eq(30), isNull());
    }

    @Test
    public void pruneDefersWhenADrainOpensWhileTheConfirmCallIsInFlight() throws Exception {
        buildRepositoryWithDrainProbe();
        dao().upsertAll(List.of(
                conversation("conv-a", 20), conversation("conv-gone", 25))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInbox(List.of(inboxDto("conv-a", 20)));
        // The drain opens while the delta confirm is already on the wire: the
        // confirm answers "lost", but the prune transaction still defers to
        // the window, and the removal notice defers with it.
        AtomicBoolean drainOpened = new AtomicBoolean();
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenAnswer(invocation -> {
            if (drainOpened.compareAndSet(false, true)) probe.beginDrain();
            return asCall(Response.success(new SyncResponse(List.of(), "2026-11-08T10:00:00Z")));
        });

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertTrue("the confirm approved the prune, but the drain window defers it",
                dao().rows.containsKey("conv-gone"));
        assertTrue("the deferred prune is recorded on the drain probe",
                probe.suppressedPrunes.get() > 0);
        notices.assertNoValues();
    }

    @Test
    public void drainEndWithoutDeferredPrunesAddsNoRefreshTrigger() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepositoryWithDrainProbe();
        stubInbox(List.of());

        probe.beginDrain();
        probe.endDrain(false, 0L);
        clock.advanceTimeBy(1, TimeUnit.SECONDS);

        verify(messageApi, never()).getConversations(any(), any());
    }

    @Test
    public void removalPushAfterAReconcileNoticeDoesNotRepeat() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100), conversation("conv-gone", 110))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-gone", "MEMBER_REMOVED", List.of("other-member"))).ignoreElement().blockingAwait();

        notices.assertValueCount(1);
        assertEquals("conv-gone", notices.values().get(0).conversationId());
    }

    @Test
    public void rejoinedGroupAnnouncesARenewedRemoval() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 100), conversation("conv-g", 110))).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();
        notices.assertValueCount(1);

        // Re-added: an inbox page lists the group again, so the old removal
        // mark no longer suppresses a new confirmed removal.
        dao().upsert(conversation("conv-g", 130)).blockingAwait();
        stubInbox(List.of(inboxDto("conv-a", 100), inboxDto("conv-g", 130)));
        repository.refreshInboxPage().ignoreElement().blockingAwait();

        stubInbox(List.of(inboxDto("conv-a", 100)));
        repository.refreshInbox().ignoreElement().blockingAwait();

        notices.assertValueCount(2);
        assertEquals("conv-g", notices.values().get(1).conversationId());
    }

    @Test
    public void pagedWalkConfirmsEverySuspectBeyondTheServerBound() throws Exception {
        buildRepository();
        List<ConversationEntity> rows = new ArrayList<>();
        rows.add(conversation("conv-a", 100));
        java.util.Set<String> suspectIds = new java.util.HashSet<>();
        for (int i = 0; i < 250; i++) {
            String id = "conv-" + (1000 + i);
            suspectIds.add(id);
            rows.add(conversation(id, 110));
        }
        dao().upsertAll(rows).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));

        // Two groups ranked beyond the first hundred suspects stay
        // accessible; a single request would never let the server see them.
        java.util.Set<String> accessible = java.util.Set.of("conv-1150", "conv-1249");
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenAnswer(invocation ->
                asCall(Response.success(
                        deltaResponseFor(invocation.getArgument(0), accessible))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        ArgumentCaptor<SyncRequest> captor = ArgumentCaptor.forClass(SyncRequest.class);
        verify(messageApi, times(5)).syncDeltas(captor.capture());
        List<Integer> requestSizes = new ArrayList<>();
        java.util.Set<String> asked = new java.util.HashSet<>();
        for (SyncRequest request : captor.getAllValues()) {
            requestSizes.add(request.getWatermarks().size());
            for (SyncRequest.Watermark watermark : request.getWatermarks()) {
                asked.add(watermark.getConversationId());
            }
        }
        assertEquals(List.of(50, 50, 50, 50, 50), requestSizes);
        assertEquals(suspectIds, asked);
        assertEquals(
                java.util.Set.of("conv-a", "conv-1150", "conv-1249"), dao().rows.keySet());
        notices.assertValueCount(248);
    }

    @Test
    public void pagedWalkKeepsEverySuspectWhenAConfirmationChunkFails() throws Exception {
        buildRepository();
        List<ConversationEntity> rows = new ArrayList<>();
        rows.add(conversation("conv-a", 100));
        for (int i = 0; i < 250; i++) {
            rows.add(conversation("conv-" + (2000 + i), 110));
        }
        dao().upsertAll(rows).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));

        // The first chunk already reads as a full loss; the second fails, so
        // the whole confirmation is unverifiable and nothing may be pruned.
        java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                return asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z")));
            }
            return asCall(Response.error(500, ResponseBody.create(
                    okhttp3.MediaType.parse("application/json"), "{}")));
        });

        Result<Void> result = repository.refreshInbox().blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        verify(messageApi, times(2)).syncDeltas(any(SyncRequest.class));
        assertEquals(251, dao().rows.size());
        notices.assertNoValues();
    }

    @Test
    public void pagedWalkConfirmsSuspectsInWholeBoundSizedChunks() throws Exception {
        buildRepository();
        List<ConversationEntity> rows = new ArrayList<>();
        rows.add(conversation("conv-a", 100));
        java.util.Set<String> suspectIds = new java.util.HashSet<>();
        for (int i = 0; i < 200; i++) {
            String id = "conv-" + (3000 + i);
            suspectIds.add(id);
            rows.add(conversation(id, 110));
        }
        dao().upsertAll(rows).blockingAwait();
        TestSubscriber<ConversationRepository.SelfRemovalNotice> notices =
                repository.selfRemovals().test();
        stubInboxPage(null, "cursor-page-2", inboxJson("conv-a", 100));

        java.util.Set<String> accessible = new java.util.HashSet<>();
        for (int i = 100; i < 200; i++) {
            accessible.add("conv-" + (3000 + i));
        }
        when(messageApi.syncDeltas(any(SyncRequest.class))).thenAnswer(invocation ->
                asCall(Response.success(
                        deltaResponseFor(invocation.getArgument(0), accessible))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        ArgumentCaptor<SyncRequest> captor = ArgumentCaptor.forClass(SyncRequest.class);
        verify(messageApi, times(4)).syncDeltas(captor.capture());
        java.util.Set<String> asked = new java.util.HashSet<>();
        for (SyncRequest request : captor.getAllValues()) {
            assertEquals(SERVER_WATERMARK_BOUND, request.getWatermarks().size());
            for (SyncRequest.Watermark watermark : request.getWatermarks()) {
                asked.add(watermark.getConversationId());
            }
        }
        assertEquals(suspectIds, asked);
        assertEquals(101, dao().rows.size());
        notices.assertValueCount(100);
    }

    @Test
    public void singlePagePruneOfDirectRowsConfirmsViaTheDeltaEndpoint() throws Exception {
        buildRepository();
        dao().upsertAll(List.of(
                conversation("conv-a", 20), directConversation("conv-direct", 25)))
                .blockingAwait();
        stubInbox(List.of(inboxDto("conv-a", 20)));
        when(messageApi.syncDeltas(any(SyncRequest.class)))
                .thenReturn(asCall(Response.success(
                        new SyncResponse(List.of(), "2026-11-08T10:00:00Z"))));

        repository.refreshInbox().ignoreElement().blockingAwait();

        assertFalse(dao().rows.containsKey("conv-direct"));
        ArgumentCaptor<SyncRequest> captor = ArgumentCaptor.forClass(SyncRequest.class);
        verify(messageApi).syncDeltas(captor.capture());
        List<String> confirmed = new ArrayList<>();
        for (SyncRequest.Watermark watermark : captor.getValue().getWatermarks()) {
            confirmed.add(watermark.getConversationId());
        }
        assertEquals(List.of("conv-direct"), confirmed);
    }

    @Test
    public void anotherMemberLeavingKeepsTheConversation() {
        buildRepository();
        dao().upsert(conversation("conv-a", 200)).blockingAwait();

        repository.handleConversationUpdate(new ChatEvent.ConversationUpdated(
                "conv-a", "MEMBER_LEFT", List.of(MY_ID, "other-member"))).ignoreElement().blockingAwait();

        assertTrue(dao().rows.containsKey("conv-a"));
        verify(messageDao, never()).deleteForConversation(any());
    }

    @Test
    public void pinConversationAppliesOptimisticallyThenPersistsOnSuccess() {
        buildRepository();
        dao().upsert(conversation("conv-pin", 100)).blockingAwait();
        when(messageApi.pinConversation("conv-pin")).thenReturn(asCall(Response.success(null)));

        Result<?> result = repository.pinConversation("conv-pin").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        ConversationEntity row = dao().rows.get("conv-pin");
        assertTrue(row.isPinned());
        assertTrue(row.getPinnedAt() != null && row.getPinnedAt() > 0);
        verify(messageApi, times(1)).pinConversation("conv-pin");
    }

    @Test
    public void pinConversationRevertsOnCapError() {
        buildRepository();
        dao().upsert(conversation("conv-pin", 100)).blockingAwait();
        ResponseBody errorBody = ResponseBody.create(
                okhttp3.MediaType.parse("application/json"),
                "{\"code\":\"CONVERSATION_PIN_LIMIT\",\"message\":\"Pin limit reached\"}");
        when(messageApi.pinConversation("conv-pin")).thenReturn(asCall(Response.error(409, errorBody)));

        Result<?> result = repository.pinConversation("conv-pin").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        ConversationEntity row = dao().rows.get("conv-pin");
        assertFalse(row.isPinned());
        assertEquals(null, row.getPinnedAt());
    }

    @Test
    public void unpinConversationAppliesOptimisticallyThenPersistsOnSuccess() {
        buildRepository();
        ConversationEntity pinned = conversation("conv-pin", 100).withPinned(true, 123456L);
        dao().upsert(pinned).blockingAwait();
        when(messageApi.unpinConversation("conv-pin")).thenReturn(asCall(Response.success(null)));

        Result<?> result = repository.unpinConversation("conv-pin").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        ConversationEntity row = dao().rows.get("conv-pin");
        assertFalse(row.isPinned());
        assertEquals(null, row.getPinnedAt());
        verify(messageApi, times(1)).unpinConversation("conv-pin");
    }

    @Test
    public void unpinConversationRevertsOnNetworkError() throws Exception {
        buildRepository();
        ConversationEntity pinned = conversation("conv-pin", 100).withPinned(true, 123456L);
        dao().upsert(pinned).blockingAwait();
        Call<Void> failingCall = org.mockito.Mockito.mock(Call.class);
        when(failingCall.execute()).thenThrow(new java.io.IOException("Network down"));
        when(messageApi.unpinConversation("conv-pin")).thenReturn(failingCall);

        Result<?> result = repository.unpinConversation("conv-pin").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        ConversationEntity row = dao().rows.get("conv-pin");
        assertTrue(row.isPinned());
        assertEquals(Long.valueOf(123456L), row.getPinnedAt());
    }

    @Test
    public void inboxFlowSortsPinnedConversationsFirstWithTies() {
        buildRepository();
        ConversationEntity c1 = conversation("c1", 100).withPinned(true, 2000L);
        ConversationEntity c2 = conversation("c2", 50).withPinned(true, 3000L);
        ConversationEntity c3 = conversation("c3", 200).withPinned(true, 2000L);
        ConversationEntity u1 = conversation("u1", 500);
        ConversationEntity u2 = conversation("u2", 600);

        dao().upsertAll(List.of(u1, c1, u2, c2, c3)).blockingAwait();

        List<ConversationSummary> summaries = repository.inboxFlow().blockingFirst();
        List<String> ids = summaries.stream().map(ConversationSummary::getId).toList();

        assertEquals(List.of("c2", "c3", "c1", "u2", "u1"), ids);
    }

    @Test
    public void leaveGroupDeletesOnlyTheLeftConversation() throws Exception {
        Map<String, MessageEntity> messages = new LinkedHashMap<>();
        Map<String, SyncCursorEntity> cursors = new LinkedHashMap<>();
        messages.put("m-left", new MessageEntity(
                "m-left", "group-left", 4L, "peer", "Peer", "TEXT", "left",
                null, null, null, null, 4L, null, null, null));
        messages.put("m-kept", new MessageEntity(
                "m-kept", "group-kept", 9L, "peer", "Peer", "TEXT", "kept",
                null, null, null, null, 9L, null, null, null));
        cursors.put(MY_ID + ":group-left", new SyncCursorEntity(
                MY_ID, "group-left", 1, 4, null, null, null, false));
        cursors.put(MY_ID + ":group-kept", new SyncCursorEntity(
                MY_ID, "group-kept", 1, 9, null, null, null, false));
        doAnswer(invocation -> {
            String id = invocation.getArgument(0);
            messages.values().removeIf(row -> id.equals(row.getConversationId()));
            return null;
        }).when(messageDao).deleteForConversationInTransaction(any());
        SyncCursorDao cursorDao = org.mockito.Mockito.mock(SyncCursorDao.class);
        when(appDatabase.syncCursorDao()).thenReturn(cursorDao);
        doAnswer(invocation -> {
            cursors.remove(invocation.getArgument(0) + ":" + invocation.getArgument(1));
            return null;
        }).when(cursorDao).delete(any(), any());
        dao().upsert(conversation("group-left", 4)).blockingAwait();
        dao().upsert(withPreferences(conversation("group-kept", 9), false, null, true, false))
                .blockingAwait();
        when(groupApi.leaveGroup("group-left")).thenReturn(asCall(Response.success(
                ResponseBody.create(okhttp3.MediaType.parse("application/json"), "{}"))));
        when(messageApi.getConversations(any(), any())).thenReturn(asCall(Response.error(
                500, ResponseBody.create(okhttp3.MediaType.parse("text/plain"), "inbox down"))));

        buildRepository();
        Result<Void> result = repository.leaveGroup("group-left").blockingGet();

        assertTrue(dao().rows.containsKey("group-kept"));
        assertTrue(dao().rows.get("group-kept").isArchived());
        assertTrue(messages.containsKey("m-kept"));
        assertTrue(cursors.containsKey(MY_ID + ":group-kept"));
        assertFalse(dao().rows.containsKey("group-left"));
        assertFalse(messages.containsKey("m-left"));
        assertFalse(cursors.containsKey(MY_ID + ":group-left"));
        verify(messageApi, never()).getConversations(any(), any());
        verify(messageApi, never()).getArchivedConversations(any(), any());
        assertTrue(result instanceof Result.Success<?>);
    }

    @Test
    public void realtimeEditDeleteReadAndSettingsEventsSyncImmediately() throws Exception {
        TestScheduler clock = virtualClock();
        buildRepository();
        dao().upsert(conversation("conv-1", 10)).blockingAwait();

        chatEvents.onNext(new ChatEvent.ConversationUpdated(
                "conv-1", "UPDATED", List.of(), Boolean.TRUE, "Group", 86400, null, null));
        chatEvents.onNext(new ChatEvent.ConversationUpdated(
                "conv-1", "WALLPAPER_UPDATED", List.of(), null, null, null, "sunset", 30));
        clock.advanceTimeBy(50, TimeUnit.MILLISECONDS);
        assertEquals(86400, dao().rows.get("conv-1").getDisappearingSeconds());
        assertEquals("sunset", dao().rows.get("conv-1").getWallpaperKey());
        assertEquals(30, dao().rows.get("conv-1").getWallpaperDim());

        stubInboxPage(null, null,
                "[{\"id\":\"conv-1\",\"type\":\"DIRECT\",\"lastMessageSeq\":10,"
                        + "\"peerReadSeq\":10,\"peerDeliveredSeq\":10,\"members\":[]}]");
        chatEvents.onNext(new ChatEvent.MessageUpdated(
                new MessageDto("m-10", 10L, "conv-1", "u-other", "TEXT", "edited", "2026-11-03T09:12:04Z"),
                "conv-1", null));
        clock.advanceTimeBy(450, TimeUnit.MILLISECONDS);
        assertEquals(10L, dao().rows.get("conv-1").getPeerReadSeq());
        assertEquals(10L, dao().rows.get("conv-1").getPeerDeliveredSeq());

        chatEvents.onNext(new ChatEvent.MessageDeleted("conv-1", "m-10", "2026-11-03T09:13:04Z"));
        chatEvents.onNext(new ChatEvent.MessageRead("conv-1", MY_ID, 10L));
        clock.advanceTimeBy(450, TimeUnit.MILLISECONDS);
        verify(messageApi, times(2)).getConversations(eq(30), isNull());
    }

    private FakeConversationDao dao() {
        return (FakeConversationDao) conversationDao;
    }

    private InboxLastSenderStore lastSenderStore() throws Exception {
        return (InboxLastSenderStore) field("lastSenderStore").get(repository);
    }

    /**
     * Runs debounce timers and refresh subscriptions on virtual time; must be
     * installed before {@link #buildRepository()} so the trigger pipeline is
     * assembled against the clock.
     */
    private TestScheduler virtualClock() {
        TestScheduler clock = new TestScheduler();
        RxJavaPlugins.setIoSchedulerHandler(ignored -> clock);
        RxJavaPlugins.setComputationSchedulerHandler(ignored -> clock);
        return clock;
    }

    private void emitMessageCreated(String conversationId, long seq) {
        chatEvents.onNext(new ChatEvent.MessageCreated(
                new MessageDto("m-" + seq, seq, conversationId, "u-other",
                        "TEXT", "m-" + seq, "2026-11-03T09:12:04Z"),
                conversationId, null));
    }

    private ConversationEntity conversation(String id) {
        return conversation(id, 0);
    }

    private ConversationEntity conversation(String id, long seq) {
        return new ConversationEntity(
                id, "GROUP", id, seq, null, null, seq == 0 ? null : seq, 0,
                null, null, null, 0L, null, null, false);
    }

    private ConversationEntity directConversation(String id, long seq) {
        return new ConversationEntity(
                id, "DIRECT", null, seq, null, null, seq == 0 ? null : seq, 0,
                "Peer " + id, null, null, 0L, null, "peer-" + id, false);
    }

    private ConversationEntity withPeerReadAndRole(
            ConversationEntity row,
            long peerReadSeq,
            String role) {
        return new ConversationEntity(
                row.getId(), row.getType(), row.getTitle(), row.getLastMessageSeq(),
                row.getLastMessageContent(), row.getLastMessageSenderName(), row.getLastMessageAt(),
                row.getUnreadCount(), row.getOtherUserName(), row.getOtherUserAvatar(),
                row.getAvatarUrl(), peerReadSeq, role, row.getOtherUserId(), row.getLastMessageDeleted(),
                row.getPeerDeliveredSeq(), row.isMuted(), row.getMutedUntilEpochMs(),
                row.isArchived(), row.isAiOptOut(), row.isPinned(), row.getPinnedAt(),
                row.getLabelIdsCsv());
    }

    private ConversationEntity withPreferences(
            ConversationEntity row,
            boolean muted,
            Long mutedUntilEpochMs,
            boolean archived,
            boolean aiOptOut) {
        return new ConversationEntity(
                row.getId(), row.getType(), row.getTitle(), row.getLastMessageSeq(),
                row.getLastMessageContent(), row.getLastMessageSenderName(), row.getLastMessageAt(),
                row.getUnreadCount(), row.getOtherUserName(), row.getOtherUserAvatar(),
                row.getAvatarUrl(), row.getPeerReadSeq(), row.getMyRole(), row.getOtherUserId(),
                row.getLastMessageDeleted(), row.getPeerDeliveredSeq(), muted,
                mutedUntilEpochMs, archived, aiOptOut, row.isPinned(), row.getPinnedAt(),
                row.getLabelIdsCsv());
    }

    private ConversationInboxDto inboxDto(String id) {
        return inboxDto(id, "GROUP", "T", List.of(member(MY_ID, "MEMBER")));
    }

    private ConversationInboxDto inboxDto(String id, long seq) {
        String createdAt = Instant.ofEpochSecond(seq).toString();
        InboxLastMessageDto lastMessage = new InboxLastMessageDto(
                seq, "TEXT", null, "message-" + seq, "sender", "Sender", "Sender",
                createdAt, null);
        return new ConversationInboxDto(
                id, "GROUP", id, seq, lastMessage, null, null, null, 0, 0L,
                null, null, null, null, List.of(member(MY_ID, "MEMBER")), null);
    }

    private ConversationInboxDto inboxDto(
            String id,
            String type,
            String title,
            List<ConversationMemberDto> members) {
        return new ConversationInboxDto(id, type, title, members);
    }

    private ConversationMemberDto member(String userId, String role) {
        return new ConversationMemberDto(userId, "n-" + userId, role);
    }

    private String jwtFor(String userId) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\"}").getBytes(StandardCharsets.UTF_8));
        return "header." + payload + ".signature";
    }

    private final class FakeConversationDao implements ConversationDao {
        private final Map<String, ConversationEntity> rows = new LinkedHashMap<>();
        private Runnable beforeNextByIdsResult;
        private final BehaviorProcessor<List<ConversationEntity>> inbox =
                BehaviorProcessor.createDefault(Collections.emptyList());

        @Override
        public Completable upsert(ConversationEntity conversation) {
            return Completable.fromAction(() -> {
                rows.put(conversation.getId(), conversation);
                publish();
            });
        }

        @Override
        public Completable upsertAll(List<ConversationEntity> conversations) {
            return Completable.fromAction(() -> upsertAllInTransaction(conversations));
        }

        @Override
        public void upsertAllInTransaction(List<ConversationEntity> conversations) {
            for (ConversationEntity row : conversations) rows.put(row.getId(), row);
            publish();
        }

        @Override
        public Flowable<Integer> observeUnreadMessages() {
            return inbox.map(rows -> rows.stream().filter(row -> !row.isArchived())
                    .mapToInt(row -> Math.max(0, row.getUnreadCount())).sum());
        }

        @Override
        public Flowable<List<ConversationEntity>> inboxFlow() {
            return inbox;
        }

        @Override
        public Flowable<List<ConversationEntity>> observeById(String conversationId) {
            return inbox.map(ignored -> {
                        ConversationEntity row = rows.get(conversationId);
                        return row == null ? Collections.<ConversationEntity>emptyList() : List.of(row);
                    })
                    .distinctUntilChanged();
        }

        @Override
        public Maybe<ConversationEntity> byId(String conversationId) {
            return Maybe.defer(() -> {
                ConversationEntity row = rows.get(conversationId);
                return row == null ? Maybe.empty() : Maybe.just(row);
            });
        }

        @Override
        public ConversationEntity byIdSync(String conversationId) {
            return rows.get(conversationId);
        }

        @Override
        public Single<List<ConversationEntity>> byIds(List<String> ids) {
            return Single.fromCallable(() -> {
                List<ConversationEntity> found = byIdsSync(ids);
                Runnable race = beforeNextByIdsResult;
                beforeNextByIdsResult = null;
                if (race != null) race.run();
                return found;
            });
        }

        @Override
        public List<ConversationEntity> byIdsSync(List<String> ids) {
            List<ConversationEntity> found = new ArrayList<>();
            for (String id : ids) {
                ConversationEntity row = rows.get(id);
                if (row != null) found.add(row);
            }
            return found;
        }

        @Override
        public Completable bumpPeerReadSeq(String conversationId, long seq) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) rows.put(conversationId, withPeerReadAndRole(
                        row, Math.max(row.getPeerReadSeq(), seq), row.getMyRole()));
                publish();
            });
        }

        @Override
        public Completable clearUnread(String conversationId) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) rows.put(conversationId, withUnread(row, 0));
                publish();
            });
        }

        @Override
        public Completable clearUnreadIfReadUpTo(String conversationId, long seq) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null && row.getUnreadCount() > 0 && row.getLastMessageSeq() <= seq) {
                    rows.put(conversationId, withUnread(row, 0));
                }
                publish();
            });
        }

        @Override
        public Completable updateLastMessage(
                String conversationId, long seq, String content, String senderName, long at,
                boolean encrypted, String type) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null && seq > row.getLastMessageSeq()) {
                    rows.put(conversationId, withLastMessage(row, seq, content, senderName, at,
                            false, type));
                }
                publish();
            });
        }

        @Override
        public Completable updateE2eeEnabled(String conversationId, boolean enabled) {
            return Completable.complete();
        }

        @Override
        public Completable updateLastMessageContent(String conversationId, long seq, String content) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null && row.getLastMessageSeq() == seq) {
                    rows.put(conversationId, withLastMessage(row, seq, content,
                            row.getLastMessageSenderName(), row.getLastMessageAt(), false,
                            row.getLastMessageType()));
                }
                publish();
            });
        }

        @Override
        public Completable markLastMessageDeleted(String conversationId) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) rows.put(conversationId, withLastMessage(row,
                        row.getLastMessageSeq(), null, row.getLastMessageSenderName(),
                        row.getLastMessageAt(), true, row.getLastMessageType()));
                publish();
            });
        }

        @Override
        public Completable incrementUnread(String conversationId, int delta) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                // Mirrors raw SQL: no clamp — callers must guard the badge.
                if (row != null) rows.put(conversationId, withUnread(row,
                        row.getUnreadCount() + delta));
                publish();
            });
        }

        @Override
        public Completable decrementUnread(String conversationId) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null && row.getUnreadCount() > 0) {
                    rows.put(conversationId, withUnread(row, row.getUnreadCount() - 1));
                }
                publish();
            });
        }

        @Override
        public Completable restoreUnreadAtLeast(String conversationId, int previousUnread) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, withUnread(row,
                            Math.max(row.getUnreadCount(), previousUnread)));
                }
                publish();
            });
        }

        @Override
        public Completable updateMute(
                String conversationId, boolean muted, Long mutedUntilEpochMs) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, withPreferences(
                            row, muted, mutedUntilEpochMs, row.isArchived(), row.isAiOptOut()));
                }
                publish();
            });
        }

        @Override
        public Completable updateArchived(String conversationId, boolean archived) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, withPreferences(
                            row, row.isMuted(), row.getMutedUntilEpochMs(), archived, row.isAiOptOut()));
                }
                publish();
            });
        }

        @Override
        public Completable updateAiOptOut(String conversationId, boolean aiOptOut) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, withPreferences(
                            row, row.isMuted(), row.getMutedUntilEpochMs(), row.isArchived(), aiOptOut));
                }
                publish();
            });
        }

        @Override
        public Completable updateWallpaper(
                String conversationId, String wallpaperKey, int wallpaperDim) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, row.withWallpaper(wallpaperKey, wallpaperDim));
                }
                publish();
            });
        }

        @Override
        public Completable updateDisappearingSeconds(String conversationId, int seconds) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, row.withDisappearingSeconds(seconds));
                }
                publish();
            });
        }

        @Override
        public Completable updateStreak(String conversationId, int count, boolean atRisk) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, row.withStreak(count, atRisk));
                }
                publish();
            });
        }

        @Override
        public Completable clearInbox() {
            return Completable.fromAction(() -> {
                rows.values().removeIf(row -> !row.isArchived());
                publish();
            });
        }

        @Override
        public Completable clearArchived() {
            return Completable.fromAction(() -> {
                rows.values().removeIf(ConversationEntity::isArchived);
                publish();
            });
        }

        @Override
        public Completable deleteInboxExcept(List<String> ids) {
            return Completable.fromAction(() -> {
                rows.values().removeIf(row -> !row.isArchived() && !ids.contains(row.getId()));
                publish();
            });
        }

        @Override
        public Completable deleteArchivedExcept(List<String> ids) {
            return Completable.fromAction(() -> {
                rows.values().removeIf(row -> row.isArchived() && !ids.contains(row.getId()));
                publish();
            });
        }

        @Override
        public Completable clear() {
            return Completable.fromAction(() -> {
                rows.clear();
                publish();
            });
        }

        @Override
        public Completable deleteById(String conversationId) {
            return Completable.fromAction(() -> {
                rows.remove(conversationId);
                publish();
            });
        }

        @Override
        public void deleteByIdInTransaction(String conversationId) {
            rows.remove(conversationId);
            publish();
        }

        @Override
        public Completable deleteAllExcept(List<String> ids) {
            return Completable.fromAction(() -> {
                rows.keySet().retainAll(ids);
                publish();
            });
        }

        @Override
        public Completable bumpPeerDeliveredSeq(String conversationId, long seq) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null && seq > row.getPeerDeliveredSeq()) {
                    rows.put(conversationId, row.withPeerDeliveredSeq(seq));
                    publish();
                }
            });
        }

        @Override
        public Completable updatePin(String conversationId, boolean pinned, Long pinnedAt) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) {
                    rows.put(conversationId, row.withPinned(pinned, pinnedAt));
                    publish();
                }
            });
        }

        @Override
        public Completable updateLabelIds(String conversationId, String labelIdsCsv) {
            return Completable.fromAction(() -> {
                ConversationEntity row = rows.get(conversationId);
                if (row != null) rows.put(conversationId, row.withLabelIdsCsv(labelIdsCsv));
                publish();
            });
        }

        @Override
        public Completable removeLabelIdFromAll(String labelId) {
            return Completable.fromAction(() -> {
                for (Map.Entry<String, ConversationEntity> entry : rows.entrySet()) {
                    ConversationEntity row = entry.getValue();
                    List<String> labels = row.getLabelIds().stream()
                            .filter(id -> !labelId.equals(id)).toList();
                    if (labels.size() != row.getLabelIds().size()) {
                        entry.setValue(row.withLabelIdsCsv(String.join(",", labels)));
                    }
                }
                publish();
            });
        }

        @Override
        public Single<List<ConversationWatermark>> getAllWatermarks() {
            return Single.fromCallable(() -> {
                List<ConversationWatermark> list = new ArrayList<>();
                for (ConversationEntity row : rows.values()) {
                    list.add(new ConversationWatermark(row.getId(), row.getLastMessageSeq()));
                }
                return list;
            });
        }

        @Override
        public void updateLastMessageInTransaction(
                String conversationId, long seq, String content, String senderName, long at,
                boolean encrypted, String type) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null && seq > row.getLastMessageSeq()) {
                rows.put(conversationId, withLastMessage(row, seq, content, senderName, at,
                        false, type));
            }
            publish();
        }

        @Override
        public void updateLastMessageContentInTransaction(String conversationId, long seq, String content) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null && row.getLastMessageSeq() == seq) {
                rows.put(conversationId, withLastMessage(row, seq, content,
                        row.getLastMessageSenderName(), row.getLastMessageAt(), false,
                        row.getLastMessageType()));
            }
            publish();
        }

        @Override
        public void markLastMessageDeletedInTransaction(String conversationId) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null) rows.put(conversationId, withLastMessage(row,
                    row.getLastMessageSeq(), null, row.getLastMessageSenderName(),
                    row.getLastMessageAt(), true, row.getLastMessageType()));
            publish();
        }

        @Override
        public void incrementUnreadInTransaction(String conversationId, int delta) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null) rows.put(conversationId, withUnread(row, row.getUnreadCount() + delta));
            publish();
        }

        @Override
        public void updateMuteInTransaction(String conversationId, boolean muted, Long mutedUntilEpochMs) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null) {
                rows.put(conversationId, withPreferences(
                        row, muted, mutedUntilEpochMs, row.isArchived(), row.isAiOptOut()));
            }
            publish();
        }

        @Override
        public void updateArchivedInTransaction(String conversationId, boolean archived) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null) {
                rows.put(conversationId, withPreferences(
                        row, row.isMuted(), row.getMutedUntilEpochMs(), archived, row.isAiOptOut()));
            }
            publish();
        }

        @Override
        public void updatePinInTransaction(String conversationId, boolean pinned, Long pinnedAt) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null) rows.put(conversationId, row.withPinned(pinned, pinnedAt));
            publish();
        }

        @Override
        public void updateDisappearingSecondsInTransaction(String conversationId, int seconds) {
            ConversationEntity row = rows.get(conversationId);
            if (row != null) rows.put(conversationId, row.withDisappearingSeconds(seconds));
            publish();
        }

        private void publish() {
            List<ConversationEntity> ordered = new ArrayList<>(rows.values());
            ordered.sort((a, b) -> {
                int pinCompare = Boolean.compare(b.isPinned(), a.isPinned());
                if (pinCompare != 0) return pinCompare;
                long aPinnedAt = a.getPinnedAt() != null ? a.getPinnedAt() : 0L;
                long bPinnedAt = b.getPinnedAt() != null ? b.getPinnedAt() : 0L;
                int pinnedAtCompare = Long.compare(bPinnedAt, aPinnedAt);
                if (pinnedAtCompare != 0) return pinnedAtCompare;
                long aMsgAt = a.getLastMessageAt() != null ? a.getLastMessageAt() : 0L;
                long bMsgAt = b.getLastMessageAt() != null ? b.getLastMessageAt() : 0L;
                int msgCompare = Long.compare(bMsgAt, aMsgAt);
                if (msgCompare != 0) return msgCompare;
                return a.getId().compareTo(b.getId());
            });
            inbox.onNext(Collections.unmodifiableList(ordered));
        }

        private ConversationEntity withUnread(ConversationEntity row, int unread) {
            return new ConversationEntity(
                    row.getId(), row.getType(), row.getTitle(), row.getLastMessageSeq(),
                    row.getLastMessageContent(), row.getLastMessageSenderName(), row.getLastMessageAt(),
                    unread, row.getOtherUserName(), row.getOtherUserAvatar(), row.getAvatarUrl(),
                    row.getPeerReadSeq(), row.getMyRole(), row.getOtherUserId(),
                    row.getLastMessageDeleted(), row.getPeerDeliveredSeq(), row.isMuted(),
                    row.getMutedUntilEpochMs(), row.isArchived(), row.isAiOptOut(),
                    row.isPinned(), row.getPinnedAt(), row.getLabelIdsCsv());
        }

        private ConversationEntity withLastMessage(
                ConversationEntity row, long seq, String content, String sender, Long at,
                boolean deleted, String lastMessageType) {
            return new ConversationEntity(
                    row.getId(), row.getType(), row.getTitle(), seq, content, sender, at,
                    row.getUnreadCount(), row.getOtherUserName(), row.getOtherUserAvatar(), row.getAvatarUrl(),
                    row.getPeerReadSeq(), row.getMyRole(), row.getOtherUserId(), deleted,
                    row.getPeerDeliveredSeq(), row.isMuted(), row.getMutedUntilEpochMs(),
                    row.isArchived(), row.isAiOptOut(), row.isPinned(), row.getPinnedAt(),
                    row.getLabelIdsCsv(), row.isE2eeEnabled(), row.isLastMessageEncrypted(),
                    lastMessageType);
        }
    }

    private static Call<Void> trackedVoidCall(
            HoldVoidCall delegate, java.util.concurrent.atomic.AtomicInteger inFlight) {
        return new Call<Void>() {
            @Override
            public Response<Void> execute() throws java.io.IOException {
                assertEquals(1, inFlight.incrementAndGet());
                try {
                    return delegate.execute();
                } finally {
                    inFlight.decrementAndGet();
                }
            }

            @Override
            public void enqueue(Callback<Void> callback) {
                delegate.enqueue(callback);
            }

            @Override
            public boolean isExecuted() {
                return delegate.isExecuted();
            }

            @Override
            public void cancel() {
                delegate.cancel();
            }

            @Override
            public boolean isCanceled() {
                return delegate.isCanceled();
            }

            @Override
            public Call<Void> clone() {
                return trackedVoidCall(delegate, inFlight);
            }

            @Override
            public Request request() {
                return delegate.request();
            }

            @Override
            public Timeout timeout() {
                return delegate.timeout();
            }
        };
    }

    private static final class HoldVoidCall implements Call<Void> {
        private final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.CountDownLatch reachedExecute =
                new java.util.concurrent.CountDownLatch(1);
        private volatile Response<Void> response = Response.success(204, null);
        private boolean executed;

        public void awaitExecuteReached() throws InterruptedException {
            assertTrue(reachedExecute.await(5, java.util.concurrent.TimeUnit.SECONDS));
        }

        public void completeSuccess() {
            response = Response.success(204, null);
            release.countDown();
        }

        public void completeError(int code) {
            response = Response.error(code, ResponseBody.create(
                    okhttp3.MediaType.parse("application/json"), "{}"));
            release.countDown();
        }

        @Override
        public Response<Void> execute() throws java.io.IOException {
            reachedExecute.countDown();
            try {
                if (!release.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new java.io.IOException("timed out waiting for held archive call");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(interrupted);
            }
            executed = true;
            return response;
        }

        @Override
        public void enqueue(Callback<Void> callback) {
            try {
                callback.onResponse(this, execute());
            } catch (java.io.IOException failure) {
                callback.onFailure(this, failure);
            }
        }

        @Override public boolean isExecuted() { return executed; }
        @Override public void cancel() { release.countDown(); }
        @Override public boolean isCanceled() { return false; }
        @Override public Call<Void> clone() { return this; }
        @Override
        public Request request() {
            return new Request.Builder().url("https://example.invalid/").build();
        }
        @Override public Timeout timeout() { return Timeout.NONE; }
    }

    private static final class ImmediateCall<T> implements Call<T> {
        private final Response<T> response;
        private boolean executed;
        private boolean canceled;

        private ImmediateCall(Response<T> response) {
            this.response = response;
        }

        @Override
        public Response<T> execute() {
            executed = true;
            return response;
        }

        @Override
        public void enqueue(Callback<T> callback) {
            executed = true;
            callback.onResponse(this, response);
        }

        @Override
        public boolean isExecuted() { return executed; }
        @Override
        public void cancel() { canceled = true; }
        @Override
        public boolean isCanceled() { return canceled; }
        @Override
        public Call<T> clone() { return new ImmediateCall<>(response); }
        @Override
        public Request request() { return new Request.Builder().url("https://example.invalid/").build(); }
        @Override
        public Timeout timeout() { return Timeout.NONE; }
    }
}
