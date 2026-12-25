package com.nexachat.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.Mockito;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.InMemoryKeysetTrustDao;
import com.nexachat.core.database.dao.KeysetTrustDao;
import com.nexachat.core.database.entity.KeysetTrustEntity;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.database.entity.OutboxEntity;
import com.nexachat.core.database.support.OutboxState;
import com.nexachat.core.database.dao.PinDao;
import com.nexachat.core.database.entity.PinnedMessageEntity;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.api.E2eeApi;
import com.nexachat.core.network.client.NetworkMonitor;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.EditMessageRequest;
import com.nexachat.core.network.dto.E2eeDeviceDtos.ConversationE2eeDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.network.dto.PinRequest;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.nexachat.core.network.dto.ReplyRefDto;
import com.nexachat.core.network.dto.SendMessageRequest;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.core.storage.SessionSnapshot;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import io.reactivex.rxjava3.subjects.SingleSubject;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.core.common.Unit;
import com.nexachat.data.model.AttachmentUploadEvent;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.model.MessageSearchResult;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.support.MessageJump;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.data.support.TimeAndJwt;
import com.nexachat.data.sync.OfflineOutboxScheduler;
import com.nexachat.data.sync.SyncEngine;
/** RxJava repository coverage. DAO mocks implement the Room Rx contracts in memory. */
public class MessageRepositoryTest {
    private static final String CONVERSATION_ID = "c-1";
    private static final String STAGED_METADATA = "{\"mime\":\"video/mp4\",\"durationMs\":4000}";
    private final Map<String, MessageEntity> messages = new LinkedHashMap<>();
    private final Map<String, OutboxEntity> outbox = new LinkedHashMap<>();
    private final Map<String, ConversationEntity> conversations = new LinkedHashMap<>();
    private final Map<ReactionKey, MessageReactionEntity> reactions = new LinkedHashMap<>();
    private final Map<PinKey, PinnedMessageEntity> pins = new LinkedHashMap<>();
    private final List<String> unreadBumps = new ArrayList<>();
    private MessageDao messageDao;
    private OutboxDao outboxDao;
    private ConversationDao conversationDao;
    private ReactionDao reactionDao;
    private PinDao pinDao;
    private MessageApi messageApi;
    private RealtimeSession session;
    private TokenStore tokenStore;
    private SessionEvents sessionEvents;
    private io.reactivex.rxjava3.processors.BehaviorProcessor<Integer> messageChanges;
    private io.reactivex.rxjava3.processors.BehaviorProcessor<List<OutboxEntity>> outboxChanges;
    private io.reactivex.rxjava3.processors.BehaviorProcessor<Integer> reactionChanges;
    private io.reactivex.rxjava3.processors.BehaviorProcessor<Integer> pinChanges;
    private io.reactivex.rxjava3.processors.BehaviorProcessor<Set<String>> hiddenMessageIds;
    private io.reactivex.rxjava3.processors.PublishProcessor<ChatEvent> events;
    private io.reactivex.rxjava3.processors.PublishProcessor<Object> resyncRequests;
    private io.reactivex.rxjava3.processors.PublishProcessor<SessionEvents.Event> logoutEvents;
    private io.reactivex.rxjava3.processors.BehaviorProcessor<Boolean> isOpen;
    private TestScheduler timer;
    private MessageRepository repository;

    @Before public void setUp() throws Exception {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        messageChanges = io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(0);
        outboxChanges = io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(List.of());
        reactionChanges = io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(0);
        pinChanges = io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(0);
        hiddenMessageIds = io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(Set.of());
        events = io.reactivex.rxjava3.processors.PublishProcessor.create();
        resyncRequests = io.reactivex.rxjava3.processors.PublishProcessor.create();
        logoutEvents = io.reactivex.rxjava3.processors.PublishProcessor.create();
        isOpen = io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(true);
        timer = new TestScheduler();

        messageDao = mock(MessageDao.class);
        outboxDao = mock(OutboxDao.class);
        conversationDao = mock(ConversationDao.class);
        reactionDao = mock(ReactionDao.class);
        pinDao = mock(PinDao.class);
        messageApi = mock(MessageApi.class);
        session = mock(RealtimeSession.class);
        tokenStore = mock(TokenStore.class);
        sessionEvents = mock(SessionEvents.class);

        when(messageDao.upsert(any())).thenAnswer(call -> {
            MessageEntity row = call.getArgument(0);
            messages.putIfAbsent(row.getId(), row);
            messageChanges.onNext(messageChanges.getValue() + 1);
            return Completable.complete();
        });
        when(messageDao.upsertAll(any())).thenAnswer(call -> {
            for (MessageEntity row : (List<MessageEntity>) call.getArgument(0)) messages.putIfAbsent(row.getId(), row);
            messageChanges.onNext(messageChanges.getValue() + 1);
            return Completable.complete();
        });
        when(messageDao.update(any())).thenAnswer(call -> {
            MessageEntity row = call.getArgument(0);
            if (messages.containsKey(row.getId())) messages.put(row.getId(), row);
            messageChanges.onNext(messageChanges.getValue() + 1);
            return Completable.complete();
        });
        when(messageDao.byId(anyString())).thenAnswer(call -> Maybe.fromCallable(() -> messages.get(call.getArgument(0))));
        when(messageDao.clearReplySnippets(anyString())).thenAnswer(call -> {
            String target = call.getArgument(0);
            for (MessageEntity row : new ArrayList<>(messages.values())) {
                if (target.equals(row.getReplyToId())) {
                    messages.put(row.getId(), copy(row, row.getContent(), row.getAttachmentsJson(),
                            row.getEditedAtEpochMs(), row.getDeletedAtEpochMs(), null));
                }
            }
            messageChanges.onNext(messageChanges.getValue() + 1);
            return Completable.complete();
        });
        when(messageDao.messagesForConversation(anyString())).thenAnswer(call -> messageChanges
                .map(ignored -> messages.values().stream()
                        .filter(row -> call.getArgument(0).equals(row.getConversationId()))
                        .sorted(java.util.Comparator.comparingLong(MessageEntity::getSeq)).toList()));
        when(messageDao.observeByIds(anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0);
            return messageChanges.map(ignored -> messages.values().stream()
                    .filter(row -> ids.contains(row.getId()))
                    .sorted(java.util.Comparator.comparingLong(MessageEntity::getSeq)).toList());
        });
        when(messageDao.maxSeq(anyString())).thenAnswer(call -> Single.fromCallable(() -> messages.values().stream()
                .filter(row -> call.getArgument(0).equals(row.getConversationId()))
                .mapToLong(MessageEntity::getSeq).max().orElse(0L)));
        when(messageDao.minSeq(anyString())).thenAnswer(call -> Single.fromCallable(() -> messages.values().stream()
                .filter(row -> call.getArgument(0).equals(row.getConversationId()))
                .mapToLong(MessageEntity::getSeq).min().orElse(0L)));
        when(messageDao.exists(anyString())).thenAnswer(call -> Single.fromCallable(() -> messages.containsKey(call.getArgument(0))));
        when(messageDao.deleteAll()).thenAnswer(call -> {
            messages.clear(); messageChanges.onNext(messageChanges.getValue() + 1); return Completable.complete();
        });
        when(messageDao.deleteBelowSeq(anyString(), anyLong())).thenAnswer(call -> {
            String cid = call.getArgument(0);
            long floor = call.getArgument(1);
            messages.values().removeIf(row -> cid.equals(row.getConversationId()) && row.getSeq() < floor);
            messageChanges.onNext(messageChanges.getValue() + 1);
            return Completable.complete();
        });

        when(outboxDao.insert(any())).thenAnswer(call -> {
            OutboxEntity row = call.getArgument(0); outbox.put(row.getClientMessageId(), row); syncOutbox();
            return Completable.complete();
        });
        when(outboxDao.updateState(anyString(), anyString(), anyString())).thenAnswer(call -> {
            String id = call.getArgument(0); String owner = call.getArgument(1);
            OutboxEntity row = outbox.get(id);
            if (row != null && !owner.equals(row.getOwnerUserId())) row = null;
            if (row != null) outbox.put(id, new OutboxEntity(row.getClientMessageId(), row.getConversationId(),
                    row.getType(), row.getContent(), row.getReplyToId(), call.getArgument(2),
                    row.getCreatedAt(), row.getAttachmentsJson(), row.getMentionsJson(),
                    row.isMentionAll(), row.getOwnerUserId()));
            syncOutbox(); return Completable.complete();
        });
        when(outboxDao.pendingOrdered(anyString())).thenAnswer(call -> outboxChanges.map(ignored ->
                outbox.values().stream().filter(row -> call.getArgument(0).equals(row.getOwnerUserId()))
                        .sorted(java.util.Comparator.comparingLong(OutboxEntity::getCreatedAt)).toList()));
        when(outboxDao.pendingList(anyString())).thenAnswer(call -> Single.fromCallable(() -> outbox.values().stream()
                .filter(row -> call.getArgument(0).equals(row.getOwnerUserId()))
                .filter(row -> OutboxState.SENDING.equals(row.getState()))
                .sorted(java.util.Comparator.comparingLong(OutboxEntity::getCreatedAt)).toList()));
        when(outboxDao.byId(anyString(), anyString())).thenAnswer(call -> Maybe.fromCallable(() -> {
            OutboxEntity row = outbox.get(call.getArgument(0));
            return row != null && call.getArgument(1).equals(row.getOwnerUserId()) ? row : null;
        }));
        when(outboxDao.delete(anyString(), anyString())).thenAnswer(call -> {
            OutboxEntity row = outbox.get(call.getArgument(0));
            if (row != null && call.getArgument(1).equals(row.getOwnerUserId())) {
                outbox.remove(call.getArgument(0));
            }
            syncOutbox(); return Completable.complete();
        });
        when(outboxDao.clear()).thenAnswer(call -> {
            outbox.clear(); syncOutbox(); return Completable.complete();
        });
        when(outboxDao.deleteForConversation(anyString(), anyString())).thenAnswer(call -> {
            String conversationId = call.getArgument(0);
            String owner = call.getArgument(1);
            outbox.values().removeIf(row -> conversationId.equals(row.getConversationId())
                    && owner.equals(row.getOwnerUserId()));
            syncOutbox();
            return Completable.complete();
        });

        when(conversationDao.upsert(any())).thenAnswer(call -> {
            ConversationEntity row = call.getArgument(0); conversations.put(row.getId(), row); return Completable.complete();
        });
        when(conversationDao.byId(anyString())).thenAnswer(call -> Maybe.fromCallable(() -> conversations.get(call.getArgument(0))));
        when(conversationDao.bumpPeerReadSeq(anyString(), anyLong())).thenAnswer(call -> {
            String id = call.getArgument(0); ConversationEntity row = conversations.get(id);
            if (row != null) conversations.put(id, conversationCopy(row, row.getLastMessageContent(),
                    Math.max(row.getPeerReadSeq(), (Long) call.getArgument(1)), row.getUnreadCount(), row.getLastMessageDeleted()));
            return Completable.complete();
        });
        when(conversationDao.clearUnread(anyString())).thenAnswer(call -> {
            ConversationEntity row = conversations.get(call.getArgument(0));
            if (row != null) conversations.put(row.getId(), conversationCopy(row, row.getLastMessageContent(),
                    row.getPeerReadSeq(), 0, row.getLastMessageDeleted()));
            return Completable.complete();
        });
        when(conversationDao.clearUnreadIfReadUpTo(anyString(), anyLong())).thenAnswer(call -> {
            ConversationEntity row = conversations.get(call.getArgument(0));
            long seq = call.getArgument(1);
            if (row != null && row.getUnreadCount() > 0 && row.getLastMessageSeq() <= seq) {
                conversations.put(row.getId(), conversationCopy(row, row.getLastMessageContent(),
                        row.getPeerReadSeq(), 0, row.getLastMessageDeleted()));
            }
            return Completable.complete();
        });
        when(conversationDao.updateLastMessage(anyString(), anyLong(), any(), any(), anyLong(), anyBoolean(),
                any())).thenAnswer(call -> {
            String id = call.getArgument(0); ConversationEntity row = conversations.get(id); long seq = call.getArgument(1);
            if (row != null && seq > row.getLastMessageSeq()) {
                conversations.put(id, conversationLast(row, seq, call.getArgument(2), call.getArgument(3), call.getArgument(4), false));
            }
            return Completable.complete();
        });
        when(conversationDao.updateLastMessageContent(anyString(), anyLong(), any())).thenAnswer(call -> {
            String id = call.getArgument(0); ConversationEntity row = conversations.get(id); long seq = call.getArgument(1);
            if (row != null && seq == row.getLastMessageSeq()) {
                conversations.put(id, conversationLast(row, seq, call.getArgument(2), row.getLastMessageSenderName(),
                        row.getLastMessageAt(), false));
            }
            return Completable.complete();
        });
        when(conversationDao.markLastMessageDeleted(anyString())).thenAnswer(call -> {
            String id = call.getArgument(0); ConversationEntity row = conversations.get(id);
            if (row != null) conversations.put(id, conversationLast(row, row.getLastMessageSeq(), null,
                    row.getLastMessageSenderName(), row.getLastMessageAt(), true));
            return Completable.complete();
        });
        when(conversationDao.incrementUnread(anyString(), anyInt())).thenAnswer(call -> {
            String id = call.getArgument(0); int delta = call.getArgument(1); unreadBumps.add(id + ":" + delta);
            ConversationEntity row = conversations.get(id);
            if (row != null) conversations.put(id, conversationCopy(row, row.getLastMessageContent(),
                    row.getPeerReadSeq(), row.getUnreadCount() + delta, row.getLastMessageDeleted()));
            return Completable.complete();
        });
        when(conversationDao.clear()).thenAnswer(call -> { conversations.clear(); return Completable.complete(); });

        when(reactionDao.upsertAll(any())).thenAnswer(call -> {
            for (MessageReactionEntity row : (List<MessageReactionEntity>) call.getArgument(0)) {
                reactions.put(new ReactionKey(row.getMessageId(), row.getEmoji()), row);
            }
            reactionChanges.onNext(reactionChanges.getValue() + 1); return Completable.complete();
        });
        when(reactionDao.reactionsForConversation(anyString())).thenAnswer(call -> reactionChanges.map(ignored ->
                reactions.values().stream().filter(row -> call.getArgument(0).equals(row.getConversationId())).toList()));
        when(reactionDao.forMessage(anyString())).thenAnswer(call -> Single.fromCallable(() -> reactions.values().stream()
                .filter(row -> call.getArgument(0).equals(row.getMessageId())).toList()));
        when(reactionDao.deleteForMessage(anyString())).thenAnswer(call -> {
            reactions.keySet().removeIf(key -> key.messageId.equals(call.getArgument(0)));
            reactionChanges.onNext(reactionChanges.getValue() + 1); return Completable.complete();
        });
        when(reactionDao.deleteForMessages(any())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0);
            reactions.keySet().removeIf(key -> ids.contains(key.messageId));
            reactionChanges.onNext(reactionChanges.getValue() + 1); return Completable.complete();
        });
        when(reactionDao.replaceForMessage(anyString(), any())).thenAnswer(call -> {
            String id = call.getArgument(0); reactions.keySet().removeIf(key -> key.messageId.equals(id));
            for (MessageReactionEntity row : (List<MessageReactionEntity>) call.getArgument(1)) {
                reactions.put(new ReactionKey(row.getMessageId(), row.getEmoji()), row);
            }
            reactionChanges.onNext(reactionChanges.getValue() + 1); return Completable.complete();
        });
        when(reactionDao.replaceForMessages(any(), any())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0); reactions.keySet().removeIf(key -> ids.contains(key.messageId));
            for (MessageReactionEntity row : (List<MessageReactionEntity>) call.getArgument(1)) {
                reactions.put(new ReactionKey(row.getMessageId(), row.getEmoji()), row);
            }
            reactionChanges.onNext(reactionChanges.getValue() + 1); return Completable.complete();
        });
        when(reactionDao.clear()).thenAnswer(call -> {
            reactions.clear(); reactionChanges.onNext(reactionChanges.getValue() + 1); return Completable.complete();
        });

        when(pinDao.upsert(any())).thenAnswer(call -> {
            PinnedMessageEntity row = call.getArgument(0); pins.put(new PinKey(row.getConversationId(), row.getMessageId()), row);
            pinChanges.onNext(pinChanges.getValue() + 1); return Completable.complete();
        });
        when(pinDao.upsertAll(any())).thenAnswer(call -> {
            for (PinnedMessageEntity row : (List<PinnedMessageEntity>) call.getArgument(0)) {
                pins.put(new PinKey(row.getConversationId(), row.getMessageId()), row);
            }
            pinChanges.onNext(pinChanges.getValue() + 1); return Completable.complete();
        });
        when(pinDao.pinnedFor(anyString())).thenAnswer(call -> pinChanges.map(ignored -> pins.values().stream()
                .filter(row -> call.getArgument(0).equals(row.getConversationId()))
                .sorted(java.util.Comparator.comparingLong(PinnedMessageEntity::getPinnedAt).reversed()).toList()));
        when(pinDao.find(anyString(), anyString())).thenAnswer(call -> Maybe.fromCallable(() ->
                pins.get(new PinKey(call.getArgument(0), call.getArgument(1)))));
        when(pinDao.delete(anyString(), anyString())).thenAnswer(call -> {
            pins.remove(new PinKey(call.getArgument(0), call.getArgument(1)));
            pinChanges.onNext(pinChanges.getValue() + 1); return Completable.complete();
        });
        when(pinDao.deleteForConversation(anyString())).thenAnswer(call -> {
            String id = call.getArgument(0); pins.keySet().removeIf(key -> key.conversationId.equals(id));
            pinChanges.onNext(pinChanges.getValue() + 1); return Completable.complete();
        });
        when(pinDao.replaceForConversation(anyString(), any())).thenAnswer(call -> {
            String id = call.getArgument(0); pins.keySet().removeIf(key -> key.conversationId.equals(id));
            for (PinnedMessageEntity row : (List<PinnedMessageEntity>) call.getArgument(1)) {
                pins.put(new PinKey(row.getConversationId(), row.getMessageId()), row);
            }
            pinChanges.onNext(pinChanges.getValue() + 1); return Completable.complete();
        });
        when(pinDao.clear()).thenAnswer(call -> {
            pins.clear(); pinChanges.onNext(pinChanges.getValue() + 1); return Completable.complete();
        });

        when(session.getEvents()).thenReturn(events);
        when(session.getIsOpen()).thenReturn(isOpen);
        when(session.getResyncRequests()).thenReturn(resyncRequests);
        when(session.sendMessage(anyString(), any())).thenReturn(true);
        when(session.sendTyping(anyString())).thenReturn(true);
        doNothing().when(session).ensureConnected();
        doNothing().when(session).watchConversation(anyString());
        doNothing().when(session).unwatchConversation(anyString());
        when(sessionEvents.getEvents()).thenReturn(logoutEvents);
        when(tokenStore.readTokens()).thenReturn(Maybe.just(new Tokens(jwtFor("me-1"), Long.MAX_VALUE, "refresh")));
        when(tokenStore.observeLocallyHiddenMessageIds()).thenReturn(hiddenMessageIds);
        when(tokenStore.hideMessageForMe(anyString())).thenAnswer(call -> Completable.fromAction(() -> {
            Set<String> next = new java.util.HashSet<>(hiddenMessageIds.getValue());
            next.add(call.getArgument(0));
            hiddenMessageIds.onNext(next);
        }));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(new MessagePageDto())));
        when(messageApi.markRead(anyString(), any())).thenReturn(responseCall(Response.success(204, null)));

        repository = new MessageRepository(messageApi, messageDao, conversationDao, outboxDao,
                reactionDao, pinDao, session, tokenStore, sessionEvents, new Moshi.Builder().build(), timer);
    }

    @After public void tearDown() {
        if (repository != null) repository.dispose();
        RxJavaPlugins.reset();
    }

    @Test public void sendEnqueuesSendingAndDispatchesOverStomp() {
        await(repository.send(CONVERSATION_ID, "hello"));
        OutboxEntity row = outbox.values().iterator().next();
        assertEquals(OutboxState.SENDING, row.getState());
        assertEquals("hello", row.getContent());
        verify(session, times(1)).sendMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID),
                org.mockito.ArgumentMatchers.argThat(request -> row.getClientMessageId().equals(request.getClientMessageId())));
    }

    @Test public void mentionMetadataPersistsInOutboxAndSurvivesRetry() {
        List<MessageMention> mentions = List.of(new MessageMention("u-lan", 3, 4));
        List<SendMessageRequest> captured = new ArrayList<>();
        when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
            captured.add(call.getArgument(1));
            return true;
        });
        await(repository.send(CONVERSATION_ID, "Hi @Lan", null, MessageDto.TYPE_TEXT,
                List.of(), mentions, true));

        OutboxEntity queued = outbox.values().iterator().next();
        assertEquals(mentions, com.nexachat.data.support.MessageMentionCodec.decode(queued.getMentionsJson()));
        assertTrue(queued.isMentionAll());
        assertEquals(mentions, captured.get(0).getMentions());
        assertTrue(captured.get(0).isMentionAll());
        TestSubscriber<List<ChatMessage>> subscriber = repository.messagesFlow(CONVERSATION_ID).test();
        ChatMessage pending = subscriber.values().get(0).get(0);
        assertEquals(mentions, pending.getMentions());
        assertTrue(pending.isMentionAll());
        subscriber.cancel();

        await(outboxDao.updateState(queued.getClientMessageId(), queued.getOwnerUserId(), OutboxState.FAILED));
        await(repository.retry(queued.getClientMessageId()));
        assertEquals(2, captured.size());
        assertEquals(mentions, captured.get(1).getMentions());
        assertTrue(captured.get(1).isMentionAll());
    }

    @Test public void realtimeValidationFailureIdentifiesOnlyTheRejectedOutboxRow() {
        TestSubscriber<ApiError> errors = repository.getInteractionEvents().test();
        TestSubscriber<MessageRepository.SendValidationFailure> failures =
                repository.getSendValidationFailures().test();
        await(repository.send(CONVERSATION_ID, "bad @mention"));
        String clientId = outbox.keySet().iterator().next();
        events.onNext(new ChatEvent.SendRejected("VALIDATION_FAILED", "unknown-id"));
        failures.assertNoValues();
        events.onNext(new ChatEvent.SendRejected("VALIDATION_FAILED", clientId));
        assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
        failures.assertValue(new MessageRepository.SendValidationFailure(CONVERSATION_ID, clientId));
        errors.assertNoValues();
    }

    @Test public void restValidationFailureIdentifiesOnlyTheRejectedOutboxRow() {
        TestSubscriber<ApiError> errors = repository.getInteractionEvents().test();
        TestSubscriber<MessageRepository.SendValidationFailure> failures =
                repository.getSendValidationFailures().test();
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(responseCall(
                Response.error(400, body("{\"error\":{\"code\":\"VALIDATION_FAILED\"}}"))));
        await(repository.send(CONVERSATION_ID, "Plain text"));
        String clientId = outbox.keySet().iterator().next();
        assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
        failures.assertValue(new MessageRepository.SendValidationFailure(CONVERSATION_ID, clientId));
        errors.assertNoValues();
    }

    @Test public void restMentionPermissionFailureStillSurfaces() {
        TestSubscriber<ApiError> errors = repository.getInteractionEvents().test();
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(responseCall(
                Response.error(400, body("{\"error\":{\"code\":\"NOT_ADMIN\"}}"))));
        await(repository.send(CONVERSATION_ID, "@all"));
        errors.assertValue(error -> error instanceof ApiError.Unknown unknown
                && "NOT_ADMIN".equals(unknown.getCode()));
    }

    @Test public void sendToRemovedConversationSurfacesClearErrorAndDoesNotQueue() {
        TestSubscriber<ApiError> errors = repository.getInteractionEvents().test();
        events.onNext(new ChatEvent.ConversationUpdated(
                CONVERSATION_ID, "MEMBER_REMOVED", List.of("other-user")));

        TestObserver<Void> result = repository.send(CONVERSATION_ID, "hello").test();
        result.awaitDone(5, TimeUnit.SECONDS).assertError(IllegalStateException.class);

        assertTrue(outbox.isEmpty());
        errors.assertValue(error -> error instanceof ApiError.Unknown unknown
                && "NOT_MEMBER".equals(unknown.getCode()));
        verify(session, times(0)).sendMessage(anyString(), any());
    }

    @Test public void newSendsFollowPersistedOutboxAfterClockSetback() {
        long persisted = System.currentTimeMillis() + 60_000L;
        await(outboxDao.insert(new OutboxEntity("cm-persisted", CONVERSATION_ID, "TEXT", "earlier", null,
                OutboxState.FAILED, persisted, "", "[]", false, "me-1")));
        await(repository.send(CONVERSATION_ID, "later"));
        assertTrue(outbox.get("cm-persisted").getCreatedAt() < outbox.values().stream()
                .filter(row -> "later".equals(row.getContent())).findFirst().orElseThrow().getCreatedAt());
    }

    @Test public void closeBeforeDelayedOpenActivationKeepsConversationInactive() {
        io.reactivex.rxjava3.subjects.SingleSubject<Long> cleanup =
                io.reactivex.rxjava3.subjects.SingleSubject.create();
        when(tokenStore.consumeHistoryJumpFloor(CONVERSATION_ID)).thenReturn(cleanup);

        TestObserver<Void> open = repository.openConversation(CONVERSATION_ID).test();
        repository.closeConversation(CONVERSATION_ID);
        cleanup.onSuccess(0L);
        open.awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();

        verify(session, never()).watchConversation(CONVERSATION_ID);
        verify(messageDao, never()).maxSeq(CONVERSATION_ID);
        verify(messageApi, never()).markRead(eq(CONVERSATION_ID), any());
        events.onNext(new ChatEvent.MessageCreated(
                dto("m-race", null, "peer-1", 1L), CONVERSATION_ID, null));
        assertEquals(List.of(CONVERSATION_ID + ":1"), unreadBumps);
    }

    @Test public void duplicateMessageCreatedFromRestAndStompKeepsSingleRow() {
        MessageDto fromRest = dto("m-shared", null, "peer-1", 3L);
        await(messageDao.upsert(stored("m-shared", 3L)));
        assertEquals(1, messages.size());

        events.onNext(new ChatEvent.MessageCreated(fromRest, CONVERSATION_ID, null));
        events.onNext(new ChatEvent.MessageCreated(fromRest, CONVERSATION_ID, null));

        assertEquals(1, messages.size());
        assertEquals("m-shared", messages.keySet().iterator().next());
        verify(messageDao, times(3)).upsert(any(MessageEntity.class));
    }

    @Test public void messageCreatedWithClientIdCompletesSentDedup() {
        await(repository.send(CONVERSATION_ID, "hello"));
        String clientId = outbox.keySet().iterator().next();
        events.onNext(new ChatEvent.MessageCreated(dto("m-1", clientId, "me-1", 1L), CONVERSATION_ID, null));
        assertTrue(outbox.isEmpty());
        assertEquals(List.of("m-1"), new ArrayList<>(messages.keySet()));
        events.onNext(new ChatEvent.MessageCreated(dto("m-1", clientId, "me-1", 1L), CONVERSATION_ID, null));
        assertEquals(1, messages.size());
    }

    @Test public void sendRearmsConnectionLoopWhenSocketLooksDead() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(responseCall(Response.error(500, body(""))));
        await(repository.send(CONVERSATION_ID, "wake the loop"));
        verify(session).ensureConnected();
    }

    @Test public void sendWhileWebSocketDownFallsBackToRest() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
            SendMessageRequest request = call.getArgument(1);
            return responseCall(Response.success(dto("m-2", request.getClientMessageId(), "me-1", 2L)));
        });
        await(repository.send(CONVERSATION_ID, "offline hi"));
        assertTrue(outbox.isEmpty());
        assertEquals("m-2", messages.keySet().iterator().next());
        verify(messageApi, times(1)).sendMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID), any());
    }

    @Test public void sendWithoutConnectivityStaysSending() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(failedCall(new IOException("offline")));
        await(repository.send(CONVERSATION_ID, "queued"));
        assertEquals(OutboxState.SENDING, outbox.values().iterator().next().getState());
    }

    @Test public void workerKeepsOutboxOnServerFailureForWorkManagerRetry() {
        await(outboxDao.insert(outbox("cm-503", "queued", OutboxState.SENDING, 10L)));
        when(messageApi.sendMessage(anyString(), any()))
                .thenReturn(responseCall(Response.error(503, body(""))));

        TestObserver<Void> observer = repository.flushOutboxForWorker().test();
        observer.awaitDone(5, TimeUnit.SECONDS).assertError(IOException.class);

        assertEquals(OutboxState.SENDING, outbox.get("cm-503").getState());
    }

    @Test public void retryReusesTheSameClientIdAfterUncertainNetworkFailure() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        List<String> submittedIds = new ArrayList<>();
        Map<String, MessageDto> acceptedByClientId = new LinkedHashMap<>();
        when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
            SendMessageRequest request = call.getArgument(1);
            String clientId = request.getClientMessageId();
            submittedIds.add(clientId);
            if (submittedIds.size() == 1) return failedCall(new IOException("offline"));
            MessageDto existing = acceptedByClientId.get(clientId);
            if (existing == null) {
                existing = dto("server-1", clientId, "me-1", 1L);
                acceptedByClientId.put(clientId, existing);
            }
            return responseCall(Response.success(existing));
        });

        await(repository.send(CONVERSATION_ID, "retry me"));
        String clientId = outbox.keySet().iterator().next();
        await(repository.flushOutboxForWorker());

        assertEquals(List.of(clientId, clientId), submittedIds);
        assertEquals("the API was sent once before the retry and once by the worker", 1,
                acceptedByClientId.size());
        assertTrue(outbox.isEmpty());
        assertEquals(List.of("server-1"), new ArrayList<>(messages.keySet()));
    }

    @Test public void anotherAccountCannotRenderRetryOrFlushThisOwnersRow() {
        await(outboxDao.insert(outbox("cm-a", "account A", OutboxState.SENDING, 10L)));
        when(tokenStore.readTokens()).thenReturn(
                Maybe.just(new Tokens(jwtFor("user-b"), Long.MAX_VALUE, "refresh-b")));

        TestSubscriber<List<ChatMessage>> messagesSubscriber = repository.messagesFlow(CONVERSATION_ID).test();
        await(repository.flushOutbox());
        await(repository.retry("cm-a"));

        messagesSubscriber.assertValue(List::isEmpty);
        assertEquals("account A's queued row is retained", "me-1",
                outbox.get("cm-a").getOwnerUserId());
        verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
        verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
        messagesSubscriber.cancel();
    }

    @Test public void emptyJwtSubjectCannotReadOrDispatchSealedMigratedOutboxRow() {
        await(outboxDao.insert(new OutboxEntity("cm-sealed", CONVERSATION_ID, MessageDto.TYPE_TEXT,
                "sealed legacy", null, OutboxState.SENDING, 10L, "", "[]", false, "", true)));
        when(tokenStore.readTokens()).thenReturn(
                Maybe.just(new Tokens(jwtFor(""), Long.MAX_VALUE, "refresh-empty-sub")));

        repository.currentUserId().test().assertNoValues().assertComplete();
        TestSubscriber<List<ChatMessage>> messagesSubscriber = repository.messagesFlow(CONVERSATION_ID).test();
        await(repository.flushOutbox());

        messagesSubscriber.assertNoValues();
        assertTrue("sealed legacy row remains retained", outbox.containsKey("cm-sealed"));
        verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
        verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
        messagesSubscriber.cancel();
    }

    @Test public void sameAccountRestoresAndDispatchesItsPersistedPendingRow() {
        await(outboxDao.insert(outbox("cm-a", "restored", OutboxState.SENDING, 10L)));
        TestSubscriber<List<ChatMessage>> messagesSubscriber = repository.messagesFlow(CONVERSATION_ID).test();

        messagesSubscriber.assertValue(rows -> rows.size() == 1
                && "restored".equals(rows.get(0).getContent()));
        await(repository.flushOutbox());

        verify(session).sendMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID),
                org.mockito.ArgumentMatchers.argThat(request -> "cm-a".equals(request.getClientMessageId())));
        messagesSubscriber.cancel();
    }

    @Test public void restReachabilityReplaysSuccessAndClearsOnValidatedNetworkLoss() {
        NetworkMonitor networkMonitor = mock(NetworkMonitor.class);
        io.reactivex.rxjava3.processors.BehaviorProcessor<Boolean> online =
                io.reactivex.rxjava3.processors.BehaviorProcessor.createDefault(true);
        when(networkMonitor.getIsOnline()).thenReturn(online);
        MessageRepository monitoredRepository = new MessageRepository(messageApi, messageDao,
                conversationDao, outboxDao, reactionDao, pinDao, session, tokenStore,
                sessionEvents, new Moshi.Builder().build(), timer, null, null, null, null,
                new SessionOperationTracker(), networkMonitor);
        try {
            await(monitoredRepository.refreshHistory(CONVERSATION_ID, null));
            TestSubscriber<Boolean> reachability = monitoredRepository.getRestReachability().test();
            reachability.assertValue(true);

            online.onNext(false);

            reachability.assertValues(true, false);
            reachability.cancel();
        } finally {
            monitoredRepository.dispose();
        }
    }

    @Test public void permanentServerRejectionMarksOutboxFailed() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(responseCall(Response.error(403, body(""))));
        await(repository.send(CONVERSATION_ID, "rejected"));
        assertEquals(OutboxState.FAILED, outbox.values().iterator().next().getState());
    }

    @Test public void notificationReplyReportsAcceptedRealtimeAndOfflineQueuedSends() {
        assertTrue(await(repository.sendNotificationReply(CONVERSATION_ID, "accepted")));
        assertEquals(OutboxState.SENDING, outbox.values().iterator().next().getState());

        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(failedCall(new IOException("offline")));
        assertTrue(await(repository.sendNotificationReply(CONVERSATION_ID, "queued")));
        assertEquals(2, outbox.values().stream()
                .filter(row -> OutboxState.SENDING.equals(row.getState())).count());
    }

    @Test public void notificationReplyReportsTerminalRejectionAsNotSent() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        when(messageApi.sendMessage(anyString(), any())).thenReturn(responseCall(Response.error(403, body(""))));
        assertFalse(await(repository.sendNotificationReply(CONVERSATION_ID, "rejected")));
        assertEquals(OutboxState.FAILED, outbox.values().iterator().next().getState());
    }

    @Test public void notificationReplyReportsE2eePauseAsNotSent() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            assertFalse(await(repo.sendNotificationReply(CONVERSATION_ID, "paused reply")));
            assertEquals(OutboxState.FAILED_PAUSED, outbox.values().iterator().next().getState());
            verify(session, never()).sendMessage(anyString(), any());
            verify(messageApi, never()).sendMessage(anyString(), any());
        } finally {
            repo.dispose();
        }
    }

    @Test public void workerCannotResendWhileForegroundRestRejectionIsInFlight() throws Exception {
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> scheduler);
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        CountDownLatch foregroundStarted = new CountDownLatch(1);
        CountDownLatch releaseRejection = new CountDownLatch(1);
        CountDownLatch workerWaitingForSnapshot = new CountDownLatch(1);
        SingleSubject<List<OutboxEntity>> workerSnapshot = SingleSubject.create();
        when(outboxDao.pendingList(anyString())).thenReturn(
                workerSnapshot.doOnSubscribe(ignored -> workerWaitingForSnapshot.countDown()));
        List<String> attemptedIds = new java.util.concurrent.CopyOnWriteArrayList<>();
        when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
            SendMessageRequest request = call.getArgument(1);
            String clientId = request.getClientMessageId();
            attemptedIds.add(clientId);
            if (attemptedIds.size() == 1) {
                return responseCall(Response.error(400, body("{\"error\":{\"code\":\"VALIDATION_FAILED\"}}")),
                        () -> {
                            foregroundStarted.countDown();
                            try {
                                assertTrue("Timed out holding the first response",
                                        releaseRejection.await(8, TimeUnit.SECONDS));
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new AssertionError(interrupted);
                            }
                        });
            }
            return responseCall(Response.success(dto("retry-ok", clientId, "me-1", 1L)));
        });

        TestObserver<Void> foreground = repository.send(CONVERSATION_ID, "terminal rejection").test();
        TestObserver<Void> worker;
        try {
            assertTrue("Foreground REST send did not start", foregroundStarted.await(8, TimeUnit.SECONDS));
            worker = repository.flushOutboxForWorker().test();
            assertTrue("Worker did not ask for its queue snapshot", workerWaitingForSnapshot.await(8, TimeUnit.SECONDS));
            workerSnapshot.onSuccess(List.copyOf(outbox.values()));
            worker.assertNotComplete();
            assertEquals("Worker sent a second request while the first response was held", 1, attemptedIds.size());
        } finally {
            releaseRejection.countDown();
            foreground.awaitDone(8, TimeUnit.SECONDS);
        }
        foreground.assertComplete();
        worker.awaitDone(8, TimeUnit.SECONDS).assertComplete();
        assertEquals("Worker must leave a rejected row for an explicit Retry", 1, attemptedIds.size());
        String clientId = attemptedIds.getFirst();
        assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
        when(outboxDao.pendingList(anyString())).thenReturn(
                Single.fromCallable(() -> List.copyOf(outbox.values())));
        repository.retry(clientId).test().awaitDone(8, TimeUnit.SECONDS).assertComplete();
        assertEquals(List.of(clientId, clientId), attemptedIds);
        assertTrue(outbox.isEmpty());
    }

    @Test public void workerWaitsForRealtimeValidationBeforeSendingOverRest() {
        when(messageApi.sendMessage(anyString(), any()))
                .thenReturn(responseCall(Response.error(400, body("{\"error\":{\"code\":\"VALIDATION_FAILED\"}}"))));
        await(repository.send(CONVERSATION_ID, "invalid"));
        String clientId = outbox.keySet().iterator().next();
        TestObserver<Void> worker = repository.flushOutboxForWorker().test();
        verify(messageApi, times(0)).sendMessage(anyString(), any());
        worker.assertNotComplete();

        events.onNext(new ChatEvent.SendRejected("VALIDATION_FAILED", clientId));

        worker.assertComplete();
        assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
        verify(messageApi, times(0)).sendMessage(anyString(), any());
    }

    @Test public void workerFallsBackToRestWhenRealtimeSendDisconnects() {
        await(repository.send(CONVERSATION_ID, "lost connection"));
        String clientId = outbox.keySet().iterator().next();
        when(messageApi.sendMessage(anyString(), any()))
                .thenReturn(responseCall(Response.success(dto("fallback", clientId, "me-1", 1L))));
        TestObserver<Void> worker = repository.flushOutboxForWorker().test();
        verify(messageApi, times(0)).sendMessage(anyString(), any());
        worker.assertNotComplete();

        isOpen.onNext(false);

        worker.assertComplete();
        assertTrue(outbox.isEmpty());
        verify(messageApi, times(1)).sendMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID),
                org.mockito.ArgumentMatchers.argThat(request -> clientId.equals(request.getClientMessageId())));
    }

    @Test public void workerFallsBackToRestAfterRealtimeAcknowledgementTimeout() {
        await(repository.send(CONVERSATION_ID, "missing receipt"));
        String clientId = outbox.keySet().iterator().next();
        when(messageApi.sendMessage(anyString(), any()))
                .thenReturn(responseCall(Response.success(dto("fallback", clientId, "me-1", 1L))));
        TestObserver<Void> worker = repository.flushOutboxForWorker().test();
        verify(messageApi, times(0)).sendMessage(anyString(), any());
        worker.assertNotComplete();

        timer.advanceTimeBy(15, TimeUnit.SECONDS);

        worker.assertComplete();
        assertTrue(outbox.isEmpty());
        verify(messageApi, times(1)).sendMessage(anyString(), any());
    }

    @Test public void workerCannotReplayAStaleSendingSnapshotAfterRejection() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        String clientId = "rejected-client-id";
        OutboxEntity staleRow = outbox(clientId, "terminal rejection", OutboxState.SENDING, 10L);
        await(outboxDao.insert(staleRow));
        SingleSubject<List<OutboxEntity>> delayedSnapshot = SingleSubject.create();
        when(outboxDao.pendingList(anyString())).thenReturn(delayedSnapshot);
        TestObserver<Void> worker = repository.flushOutboxForWorker().test();
        assertTrue(delayedSnapshot.hasObservers());

        await(outboxDao.updateState(clientId, "me-1", OutboxState.FAILED));
        when(messageApi.sendMessage(anyString(), any()))
                .thenReturn(responseCall(Response.success(dto("unexpected-delivery", clientId, "me-1", 1L))));
        delayedSnapshot.onSuccess(List.of(staleRow));

        worker.awaitDone(5, TimeUnit.SECONDS).assertComplete();
        verify(messageApi, times(0)).sendMessage(anyString(), any());
        assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
    }

    @Test public void restRateLimitRetriesAfterWindow() {
        isOpen.onNext(false);
        when(session.sendMessage(anyString(), any())).thenReturn(false);
        AtomicInteger calls = new AtomicInteger();
        when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
            if (calls.incrementAndGet() == 1) return responseCall(Response.error(429, body("")));
            SendMessageRequest request = call.getArgument(1);
            return responseCall(Response.success(dto("m-rate-limited", request.getClientMessageId(), "me-1", 1L)));
        });
        await(repository.send(CONVERSATION_ID, "queued after rate limit"));
        assertEquals(OutboxState.SENDING, outbox.values().iterator().next().getState());
        timer.advanceTimeBy(9_999, TimeUnit.MILLISECONDS);
        timer.triggerActions();
        assertEquals("retry ran before the 10s server window", 1, calls.get());
        timer.advanceTimeBy(1, TimeUnit.MILLISECONDS);
        timer.triggerActions();
        assertTrue(outbox.isEmpty());
        assertEquals(2, calls.get());
        assertEquals(List.of("m-rate-limited"), new ArrayList<>(messages.keySet()));
    }

    @Test public void errorQueueEventMarksMatchingRowFailed() {
        await(repository.send(CONVERSATION_ID, "hello"));
        String clientId = outbox.keySet().iterator().next();
        events.onNext(new ChatEvent.SendRejected("NOT_MEMBER", clientId));
        assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
    }

    @Test public void e2eeNotEnabledRestFailureDoesNotDowngradeToPlaintext() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        when(e2ee.e2eeState(CONVERSATION_ID)).thenReturn(Single.just(
                new com.nexachat.core.network.dto.E2eeDeviceDtos.ConversationE2eeDto(
                        false, List.of())));
        when(conversationDao.updateE2eeEnabled(anyString(), anyBoolean()))
                .thenReturn(Completable.complete());
        MessageRepository repo = new MessageRepository(messageApi, messageDao,
                conversationDao, outboxDao, reactionDao, pinDao, session, tokenStore,
                sessionEvents, new Moshi.Builder().build(), timer, null, null, null, null,
                new SessionOperationTracker(), null, null, null, e2ee, null);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            isOpen.onNext(false);
            when(session.sendMessage(anyString(), any())).thenReturn(false);
            java.util.concurrent.atomic.AtomicInteger restCalls =
                    new java.util.concurrent.atomic.AtomicInteger();
            when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
                restCalls.incrementAndGet();
                return responseCall(Response.error(409,
                        body("{\"error\":{\"code\":\"E2EE_NOT_ENABLED\"}}")));
            });
            await(repo.send(CONVERSATION_ID, "stay encrypted"));
            String clientId = outbox.keySet().iterator().next();
            assertEquals(OutboxState.FAILED, outbox.get(clientId).getState());
            assertEquals(1, restCalls.get());
            verify(e2ee).e2eeState(CONVERSATION_ID);
            verify(messageApi, times(1)).sendMessage(anyString(), any());
            errors.assertValue(error -> error instanceof ApiError.Unknown unknown
                    && "E2EE_NOT_ENABLED".equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void stompStaleDevicesRejectionFallsBackToRestResend() {
        // The default repository shares the same events subject and would race
        // this test's instance for the SendRejected handling.
        repository.dispose();
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.just(new com.nexachat.core.crypto.E2eeCrypto.EncryptedMessage(
                        "e2ee1:ct",
                        List.of(new com.nexachat.core.crypto.E2eeCrypto.Envelope("d1", "w1")))));
        MessageRepository repo = new MessageRepository(messageApi, messageDao,
                conversationDao, outboxDao, reactionDao, pinDao, session, tokenStore,
                sessionEvents, new Moshi.Builder().build(), timer, null, null, null, null,
                new SessionOperationTracker(), null, null, null, e2ee, null);
        try {
            java.util.concurrent.atomic.AtomicInteger restCalls =
                    new java.util.concurrent.atomic.AtomicInteger();
            when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
                restCalls.incrementAndGet();
                SendMessageRequest request = call.getArgument(1);
                return responseCall(Response.success(
                        dto("m-9", request.getClientMessageId(), "me-1", 9L)));
            });
            await(repo.send(CONVERSATION_ID, "secret text"));
            String clientId = outbox.keySet().iterator().next();
            events.onNext(new ChatEvent.SendRejected("E2EE_STALE_DEVICES", clientId));
            verify(e2ee).invalidateDevices(CONVERSATION_ID);
            assertEquals(1, restCalls.get());
            assertNull(outbox.get(clientId));
        } finally {
            repo.dispose();
        }
    }

    @Test public void restSendToChangedKeysetPausesRowWithoutAnyNetworkSend() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "paused plaintext"));
            OutboxEntity row = outbox.values().iterator().next();
            assertEquals(OutboxState.FAILED_PAUSED, row.getState());
            assertEquals("paused plaintext", row.getContent());
            verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            errors.assertValueCount(1);
            errors.assertValueAt(0, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_KEYSET_CHANGED.equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void sameKeysetChangePausesEveryQueuedRowWithOneNotice() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "first"));
            await(repo.send(CONVERSATION_ID, "second"));
            assertEquals(2, outbox.size());
            for (OutboxEntity row : outbox.values()) {
                assertEquals(OutboxState.FAILED_PAUSED, row.getState());
            }
            errors.assertValueCount(1);
        } finally {
            repo.dispose();
        }
    }

    @Test public void keysetChangeAfterReverificationNotifiesAgain() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        InMemoryKeysetTrustDao trustDao = changedTrustDao(1_000L);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(trustDao);
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "first"));
            await(repo.send(CONVERSATION_ID, "same change stays silent"));
            // Re-verification rewrites the record; the next roster change is a
            // new episode with its own stamp and must notify again.
            await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{7}));
            trustDao.put(changedTrustRow(2_000L));
            await(repo.send(CONVERSATION_ID, "after reverify"));
            await(repo.send(CONVERSATION_ID, "still the new change"));
            errors.assertValueCount(2);
            errors.assertValueAt(1, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_KEYSET_CHANGED.equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void staleDeviceRestRetryOntoChangedKeysetPausesWithoutLoop() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        java.util.concurrent.atomic.AtomicInteger encryptCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        // The roster refresh between the two encrypts is where a phantom
        // device surfaces: the second call stands in for the CHANGED verdict.
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> encryptCalls.incrementAndGet() == 1
                        ? Single.just(new com.nexachat.core.crypto.E2eeCrypto.EncryptedMessage(
                                "e2ee1:ct", List.of(
                                new com.nexachat.core.crypto.E2eeCrypto.Envelope("d1", "w1"))))
                        : Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                                MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            isOpen.onNext(false);
            when(session.sendMessage(anyString(), any())).thenReturn(false);
            java.util.concurrent.atomic.AtomicInteger restCalls =
                    new java.util.concurrent.atomic.AtomicInteger();
            when(messageApi.sendMessage(anyString(), any())).thenAnswer(call -> {
                restCalls.incrementAndGet();
                return responseCall(Response.error(409,
                        body("{\"error\":{\"code\":\"E2EE_STALE_DEVICES\"}}")));
            });
            await(repo.send(CONVERSATION_ID, "paused after refresh"));
            String clientId = outbox.keySet().iterator().next();
            assertEquals(OutboxState.FAILED_PAUSED, outbox.get(clientId).getState());
            assertEquals(1, restCalls.get());
            assertEquals(2, encryptCalls.get());
            verify(e2ee).invalidateDevices(CONVERSATION_ID);
            errors.assertValueCount(1);
            // A later flush finds only FAILED rows and sends nothing further.
            await(repo.flushOutbox());
            assertEquals(1, restCalls.get());
            assertEquals(2, encryptCalls.get());
        } finally {
            repo.dispose();
        }
    }

    @Test public void socketStaleRejectionRetriedOntoChangedKeysetPauses() {
        // The default repository shares the same events subject and would race
        // this test's instance for the SendRejected handling.
        repository.dispose();
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        java.util.concurrent.atomic.AtomicInteger encryptCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> encryptCalls.incrementAndGet() == 1
                        ? Single.just(new com.nexachat.core.crypto.E2eeCrypto.EncryptedMessage(
                                "e2ee1:ct", List.of(
                                new com.nexachat.core.crypto.E2eeCrypto.Envelope("d1", "w1"))))
                        : Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                                MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "secret text"));
            String clientId = outbox.keySet().iterator().next();
            // The socket accepted the first send; the fresh roster behind the
            // stale rejection carries the phantom, so the retry stops early.
            events.onNext(new ChatEvent.SendRejected("E2EE_STALE_DEVICES", clientId));
            assertEquals(OutboxState.FAILED_PAUSED, outbox.get(clientId).getState());
            verify(session, times(1)).sendMessage(
                    org.mockito.ArgumentMatchers.eq(CONVERSATION_ID), any());
            verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            verify(e2ee).invalidateDevices(CONVERSATION_ID);
            assertEquals(2, encryptCalls.get());
            errors.assertValueCount(1);
            errors.assertValueAt(0, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_KEYSET_CHANGED.equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void verifiedConversationRefusesPlaintextWhileFlagIsOff() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        // The conversation row reports E2EE off, e.g. after the server-side
        // flag flipped: the verified keyset must not be downgraded.
        when(conv.isE2eeEnabled()).thenReturn(false);
        conversations.put(CONVERSATION_ID, conv);
        InMemoryKeysetTrustDao trustDao = new InMemoryKeysetTrustDao();
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(trustDao);
        await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{7}));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "must never leave as plaintext"));
            OutboxEntity row = outbox.values().iterator().next();
            assertEquals(OutboxState.FAILED_PAUSED, row.getState());
            assertEquals("must never leave as plaintext", row.getContent());
            verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            verify(e2ee, org.mockito.Mockito.never()).encryptFor(
                    anyString(), anyString(), anyString(), anyString());
            errors.assertValueCount(1);
            errors.assertValueAt(0, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED.equals(unknown.getCode()));
            // A changed-but-still-recorded keyset blocks plaintext the same way.
            trustDao.put(changedTrustRow(2_000L));
            await(repo.send(CONVERSATION_ID, "still blocked"));
            errors.assertValueCount(2);
            errors.assertValueAt(1, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED.equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void unverifiedConversationStillSendsPlaintextWhenFlagOff() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(false);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            List<SendMessageRequest> captured = new ArrayList<>();
            when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
                captured.add(call.getArgument(1));
                return true;
            });
            await(repo.send(CONVERSATION_ID, "plain hello"));
            assertEquals(1, captured.size());
            assertEquals("plain hello", captured.get(0).getContent());
            assertNull(captured.get(0).getEncryption());
            verify(e2ee, org.mockito.Mockito.never()).encryptFor(
                    anyString(), anyString(), anyString(), anyString());
            errors.assertNoValues();
        } finally {
            repo.dispose();
        }
    }

    @Test public void workerFlushPausesChangedRowInsteadOfRetrying() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_CHANGED)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(outboxDao.insert(outbox("cm-worker", "queued while offline",
                    OutboxState.SENDING, 1L)));
            // The worker flush completing normally — not erroring — is what
            // lets WorkManager report success instead of rescheduling forever.
            await(repo.flushOutboxForWorker());
            assertEquals(OutboxState.FAILED_PAUSED, outbox.get("cm-worker").getState());
            verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            errors.assertValueCount(1);
        } finally {
            repo.dispose();
        }
    }

    @Test public void pausedRowResendsAfterReverification() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
        java.util.concurrent.atomic.AtomicInteger encryptCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> encryptCalls.incrementAndGet() == 1
                        ? Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                                MessageRepository.ERROR_E2EE_KEYSET_CHANGED))
                        : Single.just(new com.nexachat.core.crypto.E2eeCrypto.EncryptedMessage(
                                "e2ee1:ct", List.of(
                                new com.nexachat.core.crypto.E2eeCrypto.Envelope("d1", "w1")))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            List<SendMessageRequest> captured = new ArrayList<>();
            when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
                captured.add(call.getArgument(1));
                return true;
            });
            await(repo.send(CONVERSATION_ID, "resend me"));
            String clientId = outbox.keySet().iterator().next();
            assertEquals(OutboxState.FAILED_PAUSED, outbox.get(clientId).getState());
            assertTrue(captured.isEmpty());
            await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{7}));
            await(repo.retry(clientId));
            assertEquals(1, captured.size());
            assertEquals("e2ee1:ct", captured.get(0).getContent());
            assertEquals("E2EE_V1", captured.get(0).getEncryption());
            errors.assertValueCount(1);
        } finally {
            repo.dispose();
        }
    }

    @Test public void terminalE2eeRefusalsPauseQueuedRowsWithOneNoticeEach() {
        for (String code : List.of(
                MessageRepository.ERROR_E2EE_KEYSET_CHANGED,
                MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED,
                MessageRepository.ERROR_E2EE_KEYSET_INVALID)) {
            outbox.clear();
            com.nexachat.core.crypto.E2eeSession e2ee =
                    mock(com.nexachat.core.crypto.E2eeSession.class);
            ConversationEntity conv = mock(ConversationEntity.class);
            when(conv.isE2eeEnabled()).thenReturn(true);
            conversations.put(CONVERSATION_ID, conv);
            com.nexachat.core.crypto.KeysetTrustStore trustStore =
                    new com.nexachat.core.crypto.KeysetTrustStore(changedTrustDao(1_000L));
            when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                    .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(code)));
            MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
            try {
                TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
                await(repo.send(CONVERSATION_ID, code + " first"));
                await(repo.send(CONVERSATION_ID, code + " second"));
                assertEquals("rows for " + code, 2, outbox.size());
                for (OutboxEntity row : outbox.values()) {
                    assertEquals(code, OutboxState.FAILED_PAUSED, row.getState());
                }
                verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
                verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
                errors.assertValueCount(1);
                errors.assertValueAt(0, error -> error instanceof ApiError.Unknown unknown
                        && code.equals(unknown.getCode()));
            } finally {
                repo.dispose();
            }
            org.mockito.Mockito.clearInvocations(session, messageApi);
        }
    }

    @Test public void unusableKeysetRosterPausesQueuedRowsWithOneNotice() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        // No trust record: the unusable roster leaves nothing to stamp the
        // episode with, yet every queued row still shares one notice.
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "first"));
            await(repo.send(CONVERSATION_ID, "second"));
            assertEquals(2, outbox.size());
            for (OutboxEntity row : outbox.values()) {
                assertEquals(OutboxState.FAILED_PAUSED, row.getState());
            }
            verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            verify(messageApi, org.mockito.Mockito.never()).sendMessage(anyString(), any());
            errors.assertValueCount(1);
            errors.assertValueAt(0, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_KEYSET_INVALID.equals(unknown.getCode()));
            // The rows stay FAILED: a later flush finds nothing to retry.
            await(repo.flushOutbox());
            verify(session, org.mockito.Mockito.never()).sendMessage(anyString(), any());
        } finally {
            repo.dispose();
        }
    }

    @Test public void unusableKeysetNoticeReArmsAfterARosterHeals() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        java.util.concurrent.atomic.AtomicInteger encryptCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        // Break, heal (one encrypted send goes out), break again: the second
        // broken stretch is a new episode and must notify again.
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> encryptCalls.incrementAndGet() == 2
                        ? Single.just(new com.nexachat.core.crypto.E2eeCrypto.EncryptedMessage(
                                "e2ee1:ct", List.of(
                                new com.nexachat.core.crypto.E2eeCrypto.Envelope("d1", "w1"))))
                        : Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                                MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            List<SendMessageRequest> captured = new ArrayList<>();
            when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
                captured.add(call.getArgument(1));
                return true;
            });
            await(repo.send(CONVERSATION_ID, "blocked once"));
            await(repo.send(CONVERSATION_ID, "healed"));
            assertEquals(1, captured.size());
            assertEquals("e2ee1:ct", captured.get(0).getContent());
            await(repo.send(CONVERSATION_ID, "blocked again"));
            assertEquals(3, outbox.size());
            assertEquals(2, outbox.values().stream()
                    .filter(row -> OutboxState.FAILED_PAUSED.equals(row.getState())).count());
            errors.assertValueCount(2);
            errors.assertValueAt(1, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_KEYSET_INVALID.equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void downgradeBlockedRowsShareOneNoticePerEpisode() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        // Flag flipped off remotely while the keyset is still verified.
        when(conv.isE2eeEnabled()).thenReturn(false);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{7}));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            TestSubscriber<ApiError> errors = repo.getInteractionEvents().test();
            await(repo.send(CONVERSATION_ID, "first"));
            await(repo.send(CONVERSATION_ID, "second"));
            assertEquals(2, outbox.size());
            for (OutboxEntity row : outbox.values()) {
                assertEquals(OutboxState.FAILED_PAUSED, row.getState());
            }
            verify(e2ee, org.mockito.Mockito.never()).encryptFor(
                    anyString(), anyString(), anyString(), anyString());
            errors.assertValueCount(1);
            errors.assertValueAt(0, error -> error instanceof ApiError.Unknown unknown
                    && MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED.equals(unknown.getCode()));
        } finally {
            repo.dispose();
        }
    }

    @Test public void pausedRowsCarryThePauseStampIntoTheMessageList() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "paused"));
            // An ordinary rejection stamps nothing: only rows the send pause
            // itself failed carry the flag the bubble relabels.
            await(outboxDao.insert(outbox("cm-ordinary", "ordinary failure",
                    OutboxState.FAILED, 1L)));
            TestSubscriber<List<ChatMessage>> subscriber =
                    repo.messagesFlow(CONVERSATION_ID).test();
            List<ChatMessage> emitted =
                    subscriber.values().get(subscriber.values().size() - 1);
            ChatMessage paused = emitted.stream()
                    .filter(m -> "paused".equals(m.getContent()))
                    .findFirst().orElseThrow();
            ChatMessage ordinary = emitted.stream()
                    .filter(m -> "ordinary failure".equals(m.getContent()))
                    .findFirst().orElseThrow();
            assertEquals(DeliveryStatus.FAILED, paused.getStatus());
            assertTrue(paused.isPausedRefusal());
            assertEquals(DeliveryStatus.FAILED, ordinary.getStatus());
            assertFalse(ordinary.isPausedRefusal());
            subscriber.cancel();
        } finally {
            repo.dispose();
        }
    }

    @Test public void keysetPauseCodeReportsTheOpenInvalidEpisode() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        java.util.concurrent.atomic.AtomicInteger encryptCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        // Broken, healed, broken again: the marker reports INVALID while an
        // episode stands and clears on the successful encrypted send.
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> encryptCalls.incrementAndGet() == 2
                        ? Single.just(new com.nexachat.core.crypto.E2eeCrypto.EncryptedMessage(
                                "e2ee1:ct", List.of(
                                new com.nexachat.core.crypto.E2eeCrypto.Envelope("d1", "w1"))))
                        : Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                                MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            when(session.sendMessage(anyString(), any())).thenReturn(true);
            await(repo.send(CONVERSATION_ID, "blocked"));
            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            await(repo.send(CONVERSATION_ID, "healed"));
            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            // An unrelated conversation never inherits the marker.
            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", "conv-other").blockingGet());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseClearsWhenFreshKeysetCheckSucceeds() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // The roster heals between the refusal and the next marker read: the
        // fresh check reaches a first-use verdict, so the episode is over.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.just(new byte[]{1, 2, 3}));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));
            assertEquals(OutboxState.FAILED_PAUSED,
                    outbox.values().iterator().next().getState());

            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            verify(e2ee).invalidateDevices(CONVERSATION_ID);
            verify(e2ee).currentTranscript(CONVERSATION_ID);
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseClearsWhenRosterHealsBackToVerified() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        byte[] verified = new byte[]{4, 5, 6};
        await(trustStore.markVerified("me-1", CONVERSATION_ID, verified));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.just(verified));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            assertEquals(com.nexachat.core.crypto.KeysetTrustStore.TrustState.VERIFIED,
                    trustStore.state("me-1", CONVERSATION_ID).blockingGet()
                            .orElseThrow(AssertionError::new).state());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhileRosterRemainsUnusable() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // The roster is still a direct shape, just unparseable: a send would
        // refuse the same way, so the marker must stay.
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.just(new com.nexachat.core.network.dto.E2eeDeviceDtos
                        .ConversationE2eeDto(true, List.of(member("u-1"), member("u-2")))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenFreshCheckCannotRun() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // An inconclusive check — the roster fetch itself failed — can never
        // lift the pause.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        "E2EE_NETWORK")));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseProbeTurnsRotationIntoChangedVerdict() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{4, 5, 6}));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // The roster parses again but no longer matches the verified keyset:
        // the episode ends because the record itself now carries CHANGED.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.just(new byte[]{9}));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            assertEquals(com.nexachat.core.crypto.KeysetTrustStore.TrustState.CHANGED,
                    trustStore.state("me-1", CONVERSATION_ID).blockingGet()
                            .orElseThrow(AssertionError::new).state());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseRetiresWhenRosterHealsIntoUntrackedGroup() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // The roster healed into a group: still no direct transcript, but no
        // trust record tracks the pair — the send path would proceed, so the
        // episode is over.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.just(new com.nexachat.core.network.dto.E2eeDeviceDtos
                        .ConversationE2eeDto(true, List.of(member("u-1"), member("u-2"),
                                member("u-3")))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            // Untracked stays untracked: the shape check records nothing.
            assertTrue(trustStore.state("me-1", CONVERSATION_ID).blockingGet().isEmpty());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseRetiresWhenHealedGroupRecordsChanged() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{4, 5, 6}));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // A verified direct roster reshaped into a group: the send path
        // records CHANGED through the untracked-shape verdict, which is a
        // definite verdict, so the INVALID episode ends.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.just(new com.nexachat.core.network.dto.E2eeDeviceDtos
                        .ConversationE2eeDto(true, List.of(member("u-1"), member("u-2"),
                                member("u-3")))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.empty(),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            assertEquals(com.nexachat.core.crypto.KeysetTrustStore.TrustState.CHANGED,
                    trustStore.state("me-1", CONVERSATION_ID).blockingGet()
                            .orElseThrow(AssertionError::new).state());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenHealedShapeStillHasMalformedRows() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // A group roster that still carries a malformed row is not a usable
        // shape: the episode stays closed.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.just(new com.nexachat.core.network.dto.E2eeDeviceDtos
                        .ConversationE2eeDto(true, List.of(member("u-1"), member("u-2"),
                                new com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto(
                                        "u-3", "dev-u-3", null)))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenHealedGroupCarriesACorruptKey() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{4, 5, 6}));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // A group-shaped roster whose third member advertises undecodable
        // key material is not fully formed: the send path would refuse it
        // with stale devices before any verdict, so the episode stays
        // closed and no verdict is written.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.just(new com.nexachat.core.network.dto.E2eeDeviceDtos
                        .ConversationE2eeDto(true, List.of(member("u-1"), member("u-2"),
                                new com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto(
                                        "u-3", "dev-u-3", "not-base64!!")))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            // Failing closed means no verdict either: an unusable roster
            // must not flip the verified record to CHANGED.
            assertEquals(com.nexachat.core.crypto.KeysetTrustStore.TrustState.VERIFIED,
                    trustStore.state("me-1", CONVERSATION_ID).blockingGet()
                            .orElseThrow(AssertionError::new).state());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenHealedGroupCarriesAShortKey() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        await(trustStore.markVerified("me-1", CONVERSATION_ID, new byte[]{4, 5, 6}));
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // Decodable but wrong-length key material fails the same way: the
        // encrypt path's acceptance rule applies to shape probes too.
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.just(new com.nexachat.core.network.dto.E2eeDeviceDtos
                        .ConversationE2eeDto(true, List.of(member("u-1"), member("u-2"),
                                new com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto(
                                        "u-3", "dev-u-3", Base64.getUrlEncoder()
                                                .withoutPadding()
                                                .encodeToString(new byte[5]))))));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
            assertEquals(com.nexachat.core.crypto.KeysetTrustStore.TrustState.VERIFIED,
                    trustStore.state("me-1", CONVERSATION_ID).blockingGet()
                            .orElseThrow(AssertionError::new).state());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenShapeProbeCannotRun() {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        when(e2ee.encryptFor(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // The follow-up roster read itself failed — inconclusive, so the
        // marker keeps the pause closed.
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        "E2EE_NETWORK")));
        MessageRepository repo = repositoryWithTrust(e2ee, trustStore);
        try {
            await(repo.send(CONVERSATION_ID, "blocked"));

            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenSessionIsAbsent() throws Exception {
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        com.nexachat.core.crypto.KeysetTrustStore trustStore =
                new com.nexachat.core.crypto.KeysetTrustStore(new InMemoryKeysetTrustDao());
        MessageRepository repo = repositoryWithTrust(null, trustStore);
        try {
            seedInvalidPauseMarker(repo);
            // No session means the probe cannot run at all: the episode stays.
            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
        } finally {
            repo.dispose();
        }
    }

    @Test public void invalidPauseStaysWhenTrustStoreIsAbsent() throws Exception {
        com.nexachat.core.crypto.E2eeSession e2ee =
                mock(com.nexachat.core.crypto.E2eeSession.class);
        ConversationEntity conv = mock(ConversationEntity.class);
        when(conv.isE2eeEnabled()).thenReturn(true);
        conversations.put(CONVERSATION_ID, conv);
        when(e2ee.currentTranscript(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID)));
        // The follow-up roster read fails too — inconclusive — so without a
        // trust store nothing can lift the marker.
        when(e2ee.e2eeState(CONVERSATION_ID))
                .thenReturn(Single.error(new com.nexachat.core.crypto.E2eeSession.E2eeException(
                        "E2EE_NETWORK")));
        MessageRepository repo = repositoryWithTrust(e2ee, null);
        try {
            seedInvalidPauseMarker(repo);
            assertEquals(Optional.of(MessageRepository.ERROR_E2EE_KEYSET_INVALID),
                    repo.keysetPauseCode("me-1", CONVERSATION_ID).blockingGet());
        } finally {
            repo.dispose();
        }
    }

    /**
     * Plants the INVALID episode marker straight into the dedup map: the send
     * path only stamps one while a trust store exists, so probes over the
     * absent-collaborator branches can only be exercised by seeding it.
     */
    @SuppressWarnings("unchecked")
    private static void seedInvalidPauseMarker(MessageRepository repo) throws Exception {
        java.lang.reflect.Field field =
                MessageRepository.class.getDeclaredField("keysetPauseNotified");
        field.setAccessible(true);
        ((java.util.concurrent.ConcurrentMap<String, String>) field.get(repo))
                .put("me-1:" + CONVERSATION_ID,
                        MessageRepository.ERROR_E2EE_KEYSET_INVALID + ":-1");
    }

    private static com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto member(
            String userId) {
        // A well-formed row needs key material the encrypt path accepts:
        // base64url decoding to a full-size X25519 public key.
        return new com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto(
                userId, "dev-" + userId, Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(new byte[com.nexachat.core.crypto.E2eeCrypto.KEY_BYTES]));
    }

    private MessageRepository repositoryWithTrust(com.nexachat.core.crypto.E2eeSession e2ee,
            com.nexachat.core.crypto.KeysetTrustStore trustStore) {
        return new MessageRepository(messageApi, messageDao, conversationDao, outboxDao,
                reactionDao, pinDao, session, tokenStore, sessionEvents,
                new Moshi.Builder().build(), timer, null, null, null, null,
                new SessionOperationTracker(), null, null, null, e2ee, trustStore);
    }

    private static InMemoryKeysetTrustDao changedTrustDao(long stampMs) {
        InMemoryKeysetTrustDao dao = new InMemoryKeysetTrustDao();
        dao.put(changedTrustRow(stampMs));
        return dao;
    }

    private static KeysetTrustEntity changedTrustRow(long stampMs) {
        return new KeysetTrustEntity("me-1", CONVERSATION_ID, KeysetTrustDao.STATE_CHANGED,
                "AA", new byte[]{1}, "BB", stampMs);
    }

    @Test public void errorQueueRateLimitSchedulesAutomaticRetry() {
        await(repository.send(CONVERSATION_ID, "hello"));
        String clientId = outbox.keySet().iterator().next();
        events.onNext(new ChatEvent.SendRejected("RATE_LIMITED", clientId));
        assertEquals(OutboxState.SENDING, outbox.get(clientId).getState());
        timer.advanceTimeBy(10_000, TimeUnit.MILLISECONDS);
        timer.triggerActions();
        verify(session, times(2)).sendMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID), any());
        assertEquals(OutboxState.SENDING, outbox.get(clientId).getState());
    }

    @Test public void retryRequeuesFailedRowAndDispatchesAgain() {
        await(repository.send(CONVERSATION_ID, "hello"));
        String clientId = outbox.keySet().iterator().next();
        await(outboxDao.updateState(clientId, outbox.get(clientId).getOwnerUserId(), OutboxState.FAILED));
        await(repository.retry(clientId));
        assertEquals(OutboxState.SENDING, outbox.values().iterator().next().getState());
        verify(session, times(2)).sendMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID), any());
    }

    @Test public void manualRetryJoinsTailOfSendingQueue() {
        await(outboxDao.insert(outbox("cm-failed", "retry me", OutboxState.FAILED, 1L)));
        await(outboxDao.insert(outbox("cm-waiting", "older pending", OutboxState.SENDING, 2L)));
        List<String> sent = new ArrayList<>();
        when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
            sent.add(((SendMessageRequest) call.getArgument(1)).getContent()); return true;
        });
        await(repository.retry("cm-failed"));
        assertEquals(List.of("older pending", "retry me"), sent);
        assertTrue(outbox.get("cm-failed").getCreatedAt() > outbox.get("cm-waiting").getCreatedAt());
    }

    @Test public void stagedUploadPersistsSizeRejectionAndDoesNotRetryTheSameFile() throws IOException {
        assertStagedUploadRejection(ChatMessage.AttachmentRejection.FILE_TOO_LARGE, 413);
    }

    @Test public void stagedUploadPersistsFormatRejectionAndDoesNotRetryTheSameFile() throws IOException {
        assertStagedUploadRejection(ChatMessage.AttachmentRejection.MIME_NOT_ALLOWED, 415);
    }

    private void assertStagedUploadRejection(ChatMessage.AttachmentRejection rejection, int status)
            throws IOException {
        useStagedAttachmentRepository(new ApiError.Unknown(rejection.name(), status));
        await(outboxDao.insert(stagedUpload(OutboxState.WAITING_UPLOAD, STAGED_METADATA)));
        await(repository.flushOutboxForWorker());

        OutboxEntity saved = outbox.get("staged");
        assertEquals(OutboxState.FAILED_UPLOAD, saved.getState());
        assertEquals("reply-1", saved.getReplyToId());
        assertEquals("clip.mp4", saved.getContent());
        assertEquals(1L, saved.getCreatedAt());
        Map<?, ?> metadata = (Map<?, ?>) new Moshi.Builder().build().adapter(Object.class)
                .fromJson(saved.getAttachmentsJson());
        assertEquals("video/mp4", metadata.get("mime"));
        assertEquals(4000L, ((Number) metadata.get("durationMs")).longValue());
        assertEquals(rejection.name(), metadata.get("uploadRejection"));

        ChatMessage restored = repository.messagesFlow(CONVERSATION_ID).blockingFirst().get(0);
        assertEquals(DeliveryStatus.FAILED, restored.getStatus());
        assertEquals(rejection, restored.getAttachmentRejection());

        await(repository.retry("staged"));
        verify(outboxDao, never()).requeueUpload(anyString(), anyString(), anyString(), anyLong(),
                anyString(), anyString(), anyLong());
        assertEquals(OutboxState.FAILED_UPLOAD, outbox.get("staged").getState());
    }

    @Test public void transientStagedFailureStaysQueuedForWorkerRetry() {
        useStagedAttachmentRepository(new ApiError.Network("offline"));
        await(outboxDao.insert(stagedUpload(OutboxState.WAITING_UPLOAD, STAGED_METADATA)));
        repository.flushOutboxForWorker().test().assertError(IOException.class);

        OutboxEntity saved = outbox.get("staged");
        assertEquals(OutboxState.WAITING_UPLOAD, saved.getState());
        assertEquals(STAGED_METADATA, saved.getAttachmentsJson());
        verify(outboxDao, never()).failUpload(anyString(), anyString(), nullable(String.class));
    }

    @Test public void restoredLegacyOrUnknownUploadRejectionCanStillRetry() {
        useStagedAttachmentRepository(new ApiError.Network("offline"));
        for (String metadata : List.of(STAGED_METADATA,
                "{\"mime\":\"video/mp4\",\"uploadRejection\":\"OTHER\"}", "{")) {
            await(outboxDao.insert(stagedUpload(OutboxState.FAILED_UPLOAD, metadata)));
            ChatMessage restored = repository.messagesFlow(CONVERSATION_ID).blockingFirst().get(0);
            assertEquals(DeliveryStatus.FAILED, restored.getStatus());
            assertNull(restored.getAttachmentRejection());

            await(repository.retry("staged"));
            verify(outboxDao).requeueUpload(eq("staged"), eq("me-1"), eq(OutboxState.FAILED_UPLOAD),
                    eq(1L), eq(metadata), eq(OutboxState.WAITING_UPLOAD), anyLong());
        }
    }

    @Test public void discardRejectedAttachmentRemovesTheMatchingRowBeforeItsStagedCopy() throws IOException {
        AttachmentRepository attachments = useStagedAttachmentRepository(new ApiError.Network("offline"));
        String metadata = "{\"mime\":\"video/mp4\",\"uploadRejection\":\"FILE_TOO_LARGE\"}";
        await(outboxDao.insert(stagedUpload(OutboxState.FAILED_UPLOAD, metadata)));
        await(outboxDao.insert(outbox("other", "keep this", OutboxState.SENDING, 2L)));
        ChatMessage confirmed = repository.messagesFlow(CONVERSATION_ID).blockingFirst().get(0);
        when(outboxDao.deleteRejectedUpload("staged", "me-1", CONVERSATION_ID, 1L, metadata))
                .thenAnswer(call -> {
                    outbox.remove("staged");
                    syncOutbox();
                    return 1;
                });

        await(repository.discardRejectedAttachment(confirmed));

        var removalOrder = inOrder(outboxDao, attachments);
        removalOrder.verify(outboxDao).deleteRejectedUpload("staged", "me-1", CONVERSATION_ID, 1L, metadata);
        removalOrder.verify(attachments).discardStagedUpload("me-1", "staged");
        assertEquals(List.of("other"), List.copyOf(outbox.keySet()));
    }

    @Test public void discardRejectedAttachmentLeavesTheFileWhenTheRowChanged() throws IOException {
        AttachmentRepository attachments = useStagedAttachmentRepository(new ApiError.Network("offline"));
        String metadata = "{\"mime\":\"video/mp4\",\"uploadRejection\":\"MIME_NOT_ALLOWED\"}";
        await(outboxDao.insert(stagedUpload(OutboxState.FAILED_UPLOAD, metadata)));
        ChatMessage confirmed = repository.messagesFlow(CONVERSATION_ID).blockingFirst().get(0);
        await(outboxDao.insert(stagedUpload(OutboxState.FAILED_UPLOAD, STAGED_METADATA)));

        await(repository.discardRejectedAttachment(confirmed));
        verify(outboxDao, never()).deleteRejectedUpload(anyString(), anyString(), anyString(), anyLong(), anyString());

        await(outboxDao.insert(stagedUpload(OutboxState.FAILED_UPLOAD, metadata)));
        when(outboxDao.deleteRejectedUpload("staged", "me-1", CONVERSATION_ID, 1L, metadata)).thenReturn(0);
        await(repository.discardRejectedAttachment(confirmed));

        verify(attachments, never()).discardStagedUpload(anyString(), anyString());
        assertEquals(OutboxState.FAILED_UPLOAD, outbox.get("staged").getState());
    }

    private AttachmentRepository useStagedAttachmentRepository(ApiError uploadError) {
        repository.dispose();
        AttachmentRepository attachments = mock(AttachmentRepository.class);
        when(attachments.uploadStaged(eq("me-1"), eq("staged"), eq("clip.mp4"),
                eq("video/mp4"), eq(4_000L), any()))
                .thenReturn(Flowable.just(new AttachmentUploadEvent.Failed(uploadError)));
        E2eeApi eligibility = mock(E2eeApi.class);
        when(eligibility.getE2ee(eq(CONVERSATION_ID), any()))
                .thenReturn(responseCall(Response.success(new ConversationE2eeDto())));
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.runIfSessionCurrent(eq(7L), any())).thenAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return true;
        });
        when(tokenStore.readSessionSnapshot()).thenReturn(Single.just(
                new SessionSnapshot(7L, SessionSnapshot.Lifecycle.ACTIVE)));
        when(tokenStore.readTokensForSession(7L)).thenReturn(
                Maybe.just(new Tokens(jwtFor("me-1"), Long.MAX_VALUE, "refresh")));
        when(outboxDao.hasEarlierUpload(anyString(), anyString(), anyLong())).thenReturn(Single.just(false));
        when(outboxDao.pendingList(anyString())).thenAnswer(call -> Single.fromCallable(() ->
                outbox.values().stream().filter(row -> call.getArgument(0).equals(row.getOwnerUserId()))
                        .filter(row -> OutboxState.WAITING_UPLOAD.equals(row.getState())).toList()));
        doAnswer(call -> {
            String id = call.getArgument(0);
            OutboxEntity row = outbox.get(id);
            if (row != null && call.getArgument(1).equals(row.getOwnerUserId())
                    && OutboxState.WAITING_UPLOAD.equals(row.getState())) {
                String metadata = call.getArgument(2);
                outbox.put(id, stagedUpload(OutboxState.FAILED_UPLOAD,
                        metadata == null ? row.getAttachmentsJson() : metadata));
                syncOutbox();
            }
            return null;
        }).when(outboxDao).failUpload(anyString(), anyString(), nullable(String.class));
        repository = new MessageRepository(messageApi, messageDao, conversationDao, outboxDao,
                reactionDao, pinDao, session, tokenStore, sessionEvents, null, new Moshi.Builder().build(),
                null, null, null, mock(OfflineOutboxScheduler.class), new SessionOperationTracker(),
                null, null, null, null, attachments, eligibility, refresher);
        return attachments;
    }

    private static OutboxEntity stagedUpload(String state, String metadata) {
        return new OutboxEntity("staged", CONVERSATION_ID, "VIDEO", "clip.mp4", "reply-1", state,
                1L, metadata, "[]", false, "me-1");
    }

    @Test public void incomingPeerMessageBumpsUnreadWhenChatIsClosed() {
        await(conversationDao.upsert(conversation(0, null)));
        events.onNext(new ChatEvent.MessageCreated(dto("m-7", null, "u-other", 7L), CONVERSATION_ID, null));
        assertEquals(CONVERSATION_ID + ":1", unreadBumps.get(0));
        assertEquals(1, conversations.get(CONVERSATION_ID).getUnreadCount());
        assertEquals(7L, conversations.get(CONVERSATION_ID).getLastMessageSeq());
    }

    @Test public void peerReadWatermarkAdvancesButOwnEchoDoesNot() {
        await(conversationDao.upsert(conversation(0, null)));
        events.onNext(new ChatEvent.MessageRead(CONVERSATION_ID, "me-1", 99L));
        assertEquals(0L, conversations.get(CONVERSATION_ID).getPeerReadSeq());
        events.onNext(new ChatEvent.MessageRead(CONVERSATION_ID, "u-other", 42L));
        assertEquals(42L, conversations.get(CONVERSATION_ID).getPeerReadSeq());
        events.onNext(new ChatEvent.MessageRead(CONVERSATION_ID, "u-other", 10L));
        assertEquals(42L, conversations.get(CONVERSATION_ID).getPeerReadSeq());
    }

    @Test public void messagesFlowMergesSentAndPendingRows() {
        await(messageDao.upsert(stored("m-1", 1L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.messagesFlow(CONVERSATION_ID).test();
        assertEquals(1, subscriber.values().get(0).size());
        await(repository.send(CONVERSATION_ID, "queued"));
        List<ChatMessage> merged = subscriber.values().get(subscriber.values().size() - 1);
        assertEquals(2, merged.size());
        assertEquals(DeliveryStatus.SENT, merged.get(0).getStatus());
        assertEquals(DeliveryStatus.SENDING, merged.get(1).getStatus());
        assertTrue(merged.get(1).getMine());
        subscriber.cancel();
    }

    @Test public void currentUserIdDecodesJwtSubject() {
        assertEquals("me-1", awaitMaybe(repository.currentUserId()));
        assertTrue(await(repository.isMine("me-1")));
        assertTrue(!await(repository.isMine("u-other")));
    }

    @Test public void flushOutboxDispatchesSendingRowsOldestFirst() {
        await(outboxDao.insert(outbox("cm-a", "first", OutboxState.SENDING, 1L)));
        await(outboxDao.insert(outbox("cm-b", "second", OutboxState.SENDING, 2L)));
        await(outboxDao.insert(outbox("cm-c", "failed", OutboxState.FAILED, 3L)));
        List<String> sent = new ArrayList<>();
        when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
            sent.add(((SendMessageRequest) call.getArgument(1)).getContent()); return true;
        });
        await(repository.flushOutbox());
        assertEquals(List.of("first", "second"), sent);
    }

    @Test public void sendWithAttachmentsPersistsAndDispatchesAttachmentIds() {
        AttachmentDto attachment = new AttachmentDto("att-1", "pic.png", "image/png");
        List<SendMessageRequest> captured = new ArrayList<>();
        when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
            captured.add(call.getArgument(1)); return true;
        });
        await(repository.send(CONVERSATION_ID, "pic.png", null, "IMAGE", List.of(attachment)));
        OutboxEntity row = outbox.values().iterator().next();
        assertEquals("IMAGE", row.getType());
        assertTrue(!row.getAttachmentsJson().isBlank());
        assertEquals(List.of("att-1"), captured.get(0).getAttachmentIds());
        TestSubscriber<List<ChatMessage>> subscriber = repository.messagesFlow(CONVERSATION_ID).test();
        ChatMessage pending = subscriber.values().get(0).get(0);
        assertEquals(DeliveryStatus.SENDING, pending.getStatus());
        assertEquals(List.of(attachment), pending.getAttachments());
        subscriber.cancel();
    }

    @Test public void textSendsCarryNoAttachmentIds() {
        List<SendMessageRequest> captured = new ArrayList<>();
        when(session.sendMessage(anyString(), any())).thenAnswer(call -> {
            captured.add(call.getArgument(1)); return true;
        });
        await(repository.send(CONVERSATION_ID, "plain"));
        assertEquals(List.of(), captured.get(0).getAttachmentIds());
        assertEquals("", outbox.values().iterator().next().getAttachmentsJson());
    }

    @Test public void resyncForwardPagesUntilContiguous() {
        for (int seq = 1; seq <= 100; seq++) await(messageDao.upsert(stored("m-" + seq, seq)));
        when(messageApi.getMessages(CONVERSATION_ID, null, 100L, MessageApi.DEFAULT_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(dto("m-101", null, "u-other", 101),
                        dto("m-102", null, "u-other", 102), dto("m-103", null, "u-other", 103)), true))));
        when(messageApi.getMessages(CONVERSATION_ID, null, 103L, MessageApi.DEFAULT_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(dto("m-104", null, "u-other", 104),
                        dto("m-105", null, "u-other", 105)), false))));
        await(repository.resyncForward(CONVERSATION_ID));
        assertEquals(105, messages.size());
        verify(messageApi).getMessages(CONVERSATION_ID, null, 103L, MessageApi.DEFAULT_PAGE_SIZE);
    }

    @Test public void reconnectSyncRunsBeforeOutboxAndActiveConversationResync() {
        SyncEngine syncEngine = mock(SyncEngine.class);
        List<String> order = new ArrayList<>();
        SessionOperationTracker tracker = new SessionOperationTracker();
        useReconnectRepository(syncEngine, tracker);
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[]"))));
        await(repository.openConversation(CONVERSATION_ID));

        order.clear();
        when(syncEngine.sync()).thenReturn(Completable.fromAction(() -> order.add("sync")));
        when(outboxDao.pendingList("me-1")).thenAnswer(call -> {
            order.add("outbox");
            return Single.just(List.of());
        });
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenAnswer(call -> {
                    order.add("forward-resync");
                    return responseCall(Response.success(new MessagePageDto()));
                });

        resyncRequests.onNext(new Object());

        assertEquals(List.of("sync", "outbox", "forward-resync"), order);
        verify(syncEngine, times(1)).sync();
    }

    @Test public void reconnectSyncFailureStillFlushesOutboxAndResyncsActiveConversation() {
        SyncEngine syncEngine = mock(SyncEngine.class);
        List<String> order = new ArrayList<>();
        useReconnectRepository(syncEngine, new SessionOperationTracker());
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[]"))));
        await(repository.openConversation(CONVERSATION_ID));

        when(syncEngine.sync()).thenReturn(Completable.fromAction(() -> order.add("sync"))
                .andThen(Completable.error(new IllegalStateException("sync failed"))));
        when(outboxDao.pendingList("me-1")).thenAnswer(call -> {
            order.add("outbox");
            return Single.just(List.of());
        });
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenAnswer(call -> {
                    order.add("forward-resync");
                    return responseCall(Response.success(new MessagePageDto()));
                });

        resyncRequests.onNext(new Object());

        assertEquals(List.of("sync", "outbox", "forward-resync"), order);
        verify(syncEngine, times(1)).sync();
    }

    @Test public void reconnectBurstsSerializeFullSyncs() {
        SyncEngine syncEngine = mock(SyncEngine.class);
        List<CompletableSubject> syncs = new ArrayList<>();
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maximumRunning = new AtomicInteger();
        useReconnectRepository(syncEngine, new SessionOperationTracker());
        when(syncEngine.sync()).thenAnswer(call -> {
            CompletableSubject subject = CompletableSubject.create();
            syncs.add(subject);
            int active = running.incrementAndGet();
            maximumRunning.accumulateAndGet(active, Math::max);
            return subject.doOnEvent(ignored -> running.decrementAndGet());
        });

        resyncRequests.onNext(new Object());
        resyncRequests.onNext(new Object());
        assertEquals(1, syncs.size());

        syncs.get(0).onComplete();
        assertEquals(2, syncs.size());
        syncs.get(1).onComplete();

        assertEquals(1, maximumRunning.get());
        verify(syncEngine, times(2)).sync();
    }

    @Test public void accountSwitchDuringReconnectSyncCancelsLaterStages() {
        SyncEngine syncEngine = mock(SyncEngine.class);
        SessionOperationTracker tracker = new SessionOperationTracker();
        CompletableSubject pendingSync = CompletableSubject.create();
        useReconnectRepository(syncEngine, tracker);
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[]"))));
        await(repository.openConversation(CONVERSATION_ID));
        org.mockito.Mockito.clearInvocations(outboxDao, messageApi);
        when(syncEngine.sync()).thenReturn(pendingSync);

        resyncRequests.onNext(new Object());
        verify(syncEngine, times(1)).sync();
        tracker.invalidate();
        pendingSync.onComplete();

        verify(outboxDao, times(0)).pendingList(anyString());
        verify(messageApi, times(0)).getMessages(anyString(), nullable(Long.class),
                nullable(Long.class), anyInt());
    }

    @Test public void openConversationEnsuresSocketAndWatchesTopic() {
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[]"))));
        await(repository.openConversation(CONVERSATION_ID));
        verify(session, times(1)).ensureConnected();
        verify(session, times(1)).watchConversation(CONVERSATION_ID);
    }

    @Test public void liveMessageCreatedPersistsAndRendersThroughMessagesFlow() {
        TestSubscriber<List<ChatMessage>> rendered = repository.messagesFlow(CONVERSATION_ID).test();
        events.onNext(new ChatEvent.MessageCreated(dto("m-live", null, "u-other", 1L),
                CONVERSATION_ID, null));
        assertTrue(messages.containsKey("m-live"));
        List<ChatMessage> latest = rendered.values().get(rendered.values().size() - 1);
        assertEquals(1, latest.size());
        assertEquals("m-live", latest.get(0).getId());
        rendered.cancel();
    }

    @Test public void oneFailedLiveEventDoesNotSilenceLiveRouting() {
        // A single transient storage failure must not permanently kill the
        // live-event pump: the next MESSAGE_CREATED still has to reach Room.
        when(messageDao.byId("m-bad")).thenReturn(Maybe.error(new RuntimeException("db hiccup")));
        events.onNext(new ChatEvent.MessageCreated(dto("m-bad", null, "u-other", 1L),
                CONVERSATION_ID, null));

        events.onNext(new ChatEvent.MessageCreated(dto("m-good", null, "u-other", 2L),
                CONVERSATION_ID, null));

        assertTrue("a failed event must not stop routing of later live events",
                messages.containsKey("m-good"));
    }

    @Test public void oneFailedReconnectResyncDoesNotSilenceLaterResyncs() {
        when(outboxDao.pendingList(anyString()))
                .thenReturn(Single.error(new IOException("transient")), Single.just(List.of()));

        resyncRequests.onNext(new Object());
        resyncRequests.onNext(new Object());

        verify(outboxDao, times(2)).pendingList("me-1");
    }

    private void useReconnectRepository(SyncEngine syncEngine, SessionOperationTracker tracker) {
        repository.dispose();
        repository = new MessageRepository(messageApi, messageDao, conversationDao, outboxDao,
                reactionDao, pinDao, session, tokenStore, sessionEvents, syncEngine,
                new Moshi.Builder().build(), timer, tracker);
    }

    @Test public void openingConversationForwardFillsMissedMessages() {
        for (int seq = 1; seq <= 3; seq++) await(messageDao.upsert(stored("m-" + seq, seq)));
        when(messageApi.getMessages(CONVERSATION_ID, null, 3L, MessageApi.DEFAULT_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(
                        dto("m-4", null, "u-other", 4), dto("m-5", null, "u-other", 5)), false))));
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[]"))));
        await(repository.openConversation(CONVERSATION_ID));
        assertEquals(5, messages.size());
        verify(messageApi).getMessages(CONVERSATION_ID, null, 3L, MessageApi.DEFAULT_PAGE_SIZE);
        verify(messageApi).markRead(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID), any());
    }

    @Test public void sessionBoundariesReleaseThePreviousAccountsReadWatermark() {
        repository.adoptInboxReadSeqFromCache(CONVERSATION_ID, 42L);
        repository.adoptInboxReadSeq(CONVERSATION_ID, 7L);
        assertEquals(42L, repository.peekLocalReadSeq(CONVERSATION_ID));

        logoutEvents.onNext(SessionEvents.Event.LoggedOut.INSTANCE);
        assertEquals(0L, repository.peekLocalReadSeq(CONVERSATION_ID));
        repository.adoptInboxReadSeq(CONVERSATION_ID, 12L);
        logoutEvents.onNext(SessionEvents.Event.SessionAvailable.INSTANCE);
        assertEquals(0L, repository.peekLocalReadSeq(CONVERSATION_ID));

        await(conversationDao.upsert(conversation(4, "hi")));
        await(repository.sendRead(CONVERSATION_ID, 4L));
        verify(messageApi).markRead(eqConversation(), any());
        assertEquals(4L, repository.peekLocalReadSeq(CONVERSATION_ID));
    }

    @Test public void sendReadClampsToConversationLastMessageSeq() {
        await(conversationDao.upsert(conversation(4, "hi")));
        await(repository.sendRead(CONVERSATION_ID, 999L));
        verify(messageApi).markRead(eqConversation(), org.mockito.ArgumentMatchers.argThat(
                request -> request.getUpToSeq() == 4L));
        verify(session).sendReadAck(CONVERSATION_ID, 4L);
    }

    @Test public void sendReadClampsToStoredMessageMaxWhenConversationRowIsMissing() {
        for (int seq = 1; seq <= 6; seq++) await(messageDao.upsert(stored("m-" + seq, seq)));
        await(repository.sendRead(CONVERSATION_ID, 500L));
        verify(messageApi).markRead(eqConversation(), org.mockito.ArgumentMatchers.argThat(
                request -> request.getUpToSeq() == 6L));
    }

    @Test public void sendReadUsesConversationWatermarkAheadOfStoredMessages() {
        await(conversationDao.upsert(conversation(10, "hi")));
        await(messageDao.upsert(stored("m-1", 3L)));
        await(repository.sendRead(CONVERSATION_ID, 999L));
        verify(messageApi).markRead(eqConversation(), org.mockito.ArgumentMatchers.argThat(
                request -> request.getUpToSeq() == 10L));
    }

    @Test public void sendReadSkipsWhenClampedValueDoesNotAdvance() {
        await(conversationDao.upsert(conversation(5, "hi")));
        await(repository.sendRead(CONVERSATION_ID, 999L));
        await(repository.sendRead(CONVERSATION_ID, 999L));
        verify(messageApi, times(1)).markRead(eqConversation(), org.mockito.ArgumentMatchers.argThat(
                request -> request.getUpToSeq() == 5L));
    }

    @Test public void sendReadNeverRegressesBelowAcknowledgedSequence() {
        await(conversationDao.upsert(conversation(9, "hi")));
        await(repository.sendRead(CONVERSATION_ID, 9L));
        await(repository.sendRead(CONVERSATION_ID, 4L));
        verify(messageApi, times(1)).markRead(eqConversation(), org.mockito.ArgumentMatchers.argThat(
                request -> request.getUpToSeq() == 9L));
    }

    @Test public void sendReadSkipsWhenConversationHasNoMessages() {
        await(conversationDao.upsert(conversation(0, null)));
        await(repository.sendRead(CONVERSATION_ID, 12L));
        verify(messageApi, org.mockito.Mockito.never()).markRead(anyString(), any());
    }

    @Test public void sendReadIgnoresNonPositiveSequence() {
        await(conversationDao.upsert(conversation(5, "hi")));
        await(repository.sendRead(CONVERSATION_ID, 0L));
        await(repository.sendRead(CONVERSATION_ID, -3L));
        verify(messageApi, org.mockito.Mockito.never()).markRead(anyString(), any());
    }

    @Test public void sendReadFailureDoesNotAdvanceTheLocalWatermark() {
        // C1-01 regression: the acknowledged watermark must only move after the
        // server accepts the receipt, otherwise the retry the next caller event
        // should trigger is silently swallowed as a duplicate.
        await(conversationDao.upsert(conversation(5, "hi")));
        when(messageApi.markRead(eqConversation(), any()))
                .thenReturn(responseCall(Response.error(500, body(""))));
        await(repository.sendRead(CONVERSATION_ID, 5L));
        assertEquals(0L, repository.peekLocalReadSeq(CONVERSATION_ID));
        verify(messageApi, times(1)).markRead(eqConversation(), any());
    }

    @Test public void sendReadRetriesTheSameSequenceAfterAFailedReceipt() {
        // C1-01 regression: a failed POST must leave the watermark untouched so
        // the next caller event sends the same acknowledged sequence again.
        await(conversationDao.upsert(conversation(5, "hi")));
        when(messageApi.markRead(eqConversation(), any())).thenReturn(
                responseCall(Response.error(500, body(""))),
                responseCall(Response.success(204, null)));
        await(repository.sendRead(CONVERSATION_ID, 5L));
        await(repository.sendRead(CONVERSATION_ID, 5L));
        verify(messageApi, times(2)).markRead(eqConversation(),
                org.mockito.ArgumentMatchers.argThat(request -> request.getUpToSeq() == 5L));
        assertEquals(5L, repository.peekLocalReadSeq(CONVERSATION_ID));
    }

    @Test public void sendReadSuccessAdvancesTheLocalWatermarkOnce() {
        await(conversationDao.upsert(conversation(5, "hi")));
        await(repository.sendRead(CONVERSATION_ID, 5L));
        assertEquals(5L, repository.peekLocalReadSeq(CONVERSATION_ID));
        await(repository.sendRead(CONVERSATION_ID, 5L));
        verify(messageApi, times(1)).markRead(eqConversation(),
                org.mockito.ArgumentMatchers.argThat(request -> request.getUpToSeq() == 5L));
    }

    @Test public void sendReadKeepsUnreadForAMessageNewerThanTheReceipt() {
        await(conversationDao.upsert(conversationCopy(conversation(11, "newer"), "newer", 0L, 1, false)));
        await(messageDao.upsert(stored("m-11", 11L)));
        await(repository.sendRead(CONVERSATION_ID, 10L));
        assertEquals(1, conversations.get(CONVERSATION_ID).getUnreadCount());
    }

    @Test public void sendReadClearsUnreadWhenNothingIsNewerThanTheReceipt() {
        await(conversationDao.upsert(conversationCopy(conversation(10, "read"), "read", 0L, 1, false)));
        await(messageDao.upsert(stored("m-10", 10L)));
        await(repository.sendRead(CONVERSATION_ID, 10L));
        assertEquals(0, conversations.get(CONVERSATION_ID).getUnreadCount());
    }

    @Test public void sendReadKeepsUnreadWhenThePreviewIsAheadOfStoredRows() {
        await(conversationDao.upsert(conversationCopy(conversation(11, "preview"), "preview", 0L, 1, false)));
        await(messageDao.upsert(stored("m-10", 10L)));
        await(repository.sendRead(CONVERSATION_ID, 10L));
        assertEquals(1, conversations.get(CONVERSATION_ID).getUnreadCount());
    }

    @Test public void sendReadClearsUnreadWhenTheOnlyNewerRowIsMine() {
        await(conversationDao.upsert(conversationCopy(conversation(11, "mine"), "mine", 0L, 1, false)));
        await(messageDao.upsert(own("m-11", 11L, "mine")));
        await(repository.sendRead(CONVERSATION_ID, 10L));
        assertEquals(0, conversations.get(CONVERSATION_ID).getUnreadCount());
    }

    @Test public void sendReadClearsUnreadWhenTheNewerRowIsDeleted() {
        await(conversationDao.upsert(conversationCopy(conversation(11, "gone"), "gone", 0L, 1, true)));
        await(messageDao.upsert(new MessageEntity("m-11", CONVERSATION_ID, 11L, "u-other", "Lan", "TEXT", "",
                null, null, null, null, 11L, null, null, 11L)));
        await(repository.sendRead(CONVERSATION_ID, 10L));
        assertEquals(0, conversations.get(CONVERSATION_ID).getUnreadCount());
    }

    @Test public void messagesFlowRendersAStoredClientMessageOnce() {
        await(messageDao.upsert(new MessageEntity("m-1", CONVERSATION_ID, 1L, "me-1", "Me", "TEXT", "hello",
                "cm-dup", null, null, null, 1L, null, null, null)));
        await(outboxDao.insert(outbox("cm-dup", "hello", OutboxState.SENDING, 2L)));
        await(outboxDao.insert(outbox("cm-other", "pending", OutboxState.SENDING, 3L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.messagesFlow(CONVERSATION_ID).test();
        List<ChatMessage> rendered = subscriber.values().get(subscriber.values().size() - 1);
        assertEquals(2, rendered.size());
        assertEquals(1L, rendered.stream().filter(message -> "cm-dup".equals(message.getClientMessageId())).count());
        assertEquals("cm-other", rendered.get(1).getClientMessageId());
        assertEquals(DeliveryStatus.SENDING, rendered.get(1).getStatus());
        subscriber.cancel();
    }

    @Test public void reactionUpdatedReplacesStoredSummary() {
        events.onNext(new ChatEvent.ReactionUpdated(CONVERSATION_ID, "m-1", List.of(
                new ReactionSummaryDto("👍", 2, List.of("me-1", "u-2")),
                new ReactionSummaryDto("❤️", 1, List.of("u-3")))));
        MessageReactionEntity like = reactions.get(new ReactionKey("m-1", "👍"));
        assertEquals(2, like.getCount());
        assertEquals(true, like.getReactedByMe());
        MessageReactionEntity heart = reactions.get(new ReactionKey("m-1", "❤️"));
        assertEquals(1, heart.getCount());
        assertEquals(false, heart.getReactedByMe());
        events.onNext(new ChatEvent.ReactionUpdated(CONVERSATION_ID, "m-1",
                List.of(new ReactionSummaryDto("🔥", 1))));
        assertEquals(Set.of("🔥"), reactions.keySet().stream().filter(key -> key.messageId.equals("m-1"))
                .map(key -> key.emoji).collect(java.util.stream.Collectors.toSet()));
    }

    @Test public void pinnedPreviewExpiresOnTheBannerTick() throws Exception {
        long expiresAt = System.currentTimeMillis() + 1500L;
        await(messageDao.upsert(new MessageEntity("m-exp", CONVERSATION_ID, 12L, "u-other", "Lan",
                "TEXT", "secret", null, null, null, null, 12L, null, null, null, "[]", false,
                0L, 0L, false, false, false, expiresAt)));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-exp", 1L)));
        MessageRepository spy = Mockito.spy(repository);
        Mockito.doReturn(Flowable.interval(50, TimeUnit.MILLISECONDS).startWithItem(0L))
                .when(spy).pinExpiryTicks();
        TestSubscriber<List<ChatMessage>> subscriber = spy.pinsFlow(CONVERSATION_ID).test();
        long firstDeadline = System.currentTimeMillis() + 2000L;
        while (subscriber.values().isEmpty() && System.currentTimeMillis() < firstDeadline) {
            Thread.sleep(20L);
        }
        assertEquals("secret", subscriber.values().get(0).get(0).getContent());

        long deadline = System.currentTimeMillis() + 3000L;
        boolean expiredSeen = false;
        while (System.currentTimeMillis() < deadline) {
            List<List<ChatMessage>> values = subscriber.values();
            List<ChatMessage> last = values.get(values.size() - 1);
            if (last.size() == 1 && last.get(0).getContent().isEmpty()
                    && last.get(0).getDeletedAtEpochMs() != null) {
                expiredSeen = true;
                break;
            }
            Thread.sleep(25L);
        }
        subscriber.cancel();
        assertTrue("pinned preview must tombstone when the banner tick re-evaluates expiry",
                expiredSeen);
    }

    @Test public void messagesFlowWithoutExpiringRowsDoesNotScheduleOrRemapOnExpiryTimer() throws Exception {
        await(messageDao.upsert(stored("m-1", 1L)));
        MessageRepository spy = Mockito.spy(repository);
        io.reactivex.rxjava3.processors.PublishProcessor<Long> phantomTicks =
                io.reactivex.rxjava3.processors.PublishProcessor.create();
        Mockito.doReturn(phantomTicks).when(spy).messageExpiryTimer(anyLong());
        TestSubscriber<List<ChatMessage>> subscriber = spy.messagesFlow(CONVERSATION_ID).test();
        assertEquals(1, subscriber.values().size());
        assertEquals("m-1", subscriber.values().get(0).get(0).getId());

        phantomTicks.onNext(0L);
        Thread.sleep(20L);
        assertEquals("no periodic tick may remap a conversation without expiring rows",
                1, subscriber.values().size());
        verify(spy, never()).messageExpiryTimer(anyLong());
        subscriber.cancel();
    }

    @Test public void messagesFlowSchedulesOnlyPendingExpiryDeadlineAndTombstonesAtExpiry() throws Exception {
        long expiresAt = System.currentTimeMillis() + 800L;
        await(messageDao.upsert(new MessageEntity("m-exp", CONVERSATION_ID, 12L, "u-other", "Lan",
                "TEXT", "secret", null, null, null, null, 12L, null, null, null, "[]", false,
                0L, 0L, false, false, false, expiresAt)));
        MessageRepository spy = Mockito.spy(repository);
        io.reactivex.rxjava3.processors.PublishProcessor<Long> ticks =
                io.reactivex.rxjava3.processors.PublishProcessor.create();
        org.mockito.ArgumentCaptor<Long> delays = org.mockito.ArgumentCaptor.forClass(Long.class);
        Mockito.doReturn(ticks).when(spy).messageExpiryTimer(delays.capture());
        TestSubscriber<List<ChatMessage>> subscriber = spy.messagesFlow(CONVERSATION_ID).test();
        assertEquals("secret", subscriber.values().get(0).get(0).getContent());

        verify(spy, times(1)).messageExpiryTimer(anyLong());
        long delay = delays.getValue();
        assertTrue("deadline delay must be positive and within the expiry horizon",
                delay > 0L && delay <= 1500L);
        long waitUntil = System.currentTimeMillis() + 2000L;
        while (System.currentTimeMillis() < expiresAt + 15L && System.currentTimeMillis() < waitUntil) {
            Thread.sleep(10L);
        }
        ticks.onNext(0L);
        long deadline = System.currentTimeMillis() + 2000L;
        boolean tombstoneSeen = false;
        while (System.currentTimeMillis() < deadline) {
            List<List<ChatMessage>> values = subscriber.values();
            List<ChatMessage> last = values.get(values.size() - 1);
            if (last.size() == 1 && last.get(0).getContent().isEmpty()
                    && last.get(0).getDeletedAtEpochMs() != null) {
                tombstoneSeen = true;
                break;
            }
            Thread.sleep(10L);
        }
        assertTrue("expiring message must tombstone when its scheduled deadline fires", tombstoneSeen);
        int countAtTombstone = subscriber.values().size();
        Thread.sleep(100L);
        assertEquals("expiry wakeup must not keep remapping after the deadline",
                countAtTombstone, subscriber.values().size());
        verify(spy, times(1)).messageExpiryTimer(anyLong());
        subscriber.cancel();
    }

    @Test public void messagesFlowAlreadyExpiredRowTombstonesImmediatelyWithoutSchedulingTimer() {
        long expiresAt = System.currentTimeMillis() - 1_000L;
        await(messageDao.upsert(new MessageEntity("m-old-exp", CONVERSATION_ID, 13L, "u-other", "Lan",
                "TEXT", "gone", null, null, null, null, 13L, null, null, null, "[]", false,
                0L, 0L, false, false, false, expiresAt)));
        MessageRepository spy = Mockito.spy(repository);
        Mockito.doReturn(Flowable.error(new AssertionError("no timer expected")))
                .when(spy).messageExpiryTimer(anyLong());
        TestSubscriber<List<ChatMessage>> subscriber = spy.messagesFlow(CONVERSATION_ID).test();
        List<ChatMessage> rows = subscriber.values().get(0);
        assertEquals(1, rows.size());
        assertEquals("", rows.get(0).getContent());
        assertEquals(Long.valueOf(expiresAt), rows.get(0).getDeletedAtEpochMs());
        verify(spy, never()).messageExpiryTimer(anyLong());
        subscriber.cancel();
    }

    @Test public void pinsFlowWithoutExpiringPinsDoesNotSubscribeToPinTicks() {
        await(messageDao.upsert(stored("m-1", 1L)));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        MessageRepository spy = Mockito.spy(repository);
        Mockito.doReturn(Flowable.error(new AssertionError("no pin tick expected")))
                .when(spy).pinExpiryTicks();
        TestSubscriber<List<ChatMessage>> subscriber = spy.pinsFlow(CONVERSATION_ID).test();
        assertEquals(List.of("m-1"),
                subscriber.values().get(0).stream().map(ChatMessage::getId).toList());
        verify(spy, never()).pinExpiryTicks();
        subscriber.cancel();
    }

    @Test public void pinsFlowWithoutPinsSkipsConversationQueryAndOwnerRead() {
        await(messageDao.upsert(stored("m-1", 1L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.pinsFlow(CONVERSATION_ID).test();
        assertTrue(subscriber.values().get(0).isEmpty());
        verify(messageDao, never()).messagesForConversation(CONVERSATION_ID);
        verify(tokenStore, never()).observeLocallyHiddenMessageIds();
        verify(tokenStore, never()).readTokens();
        subscriber.cancel();
    }

    @Test public void pinsFlowResolvesOwnerOncePerPinSetAndStillRemapsMessages() {
        await(messageDao.upsert(stored("m-1", 1L)));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.pinsFlow(CONVERSATION_ID).test();
        assertEquals("m-1", subscriber.values().get(0).get(0).getId());
        verify(tokenStore, times(1)).readTokens();
        await(messageDao.upsert(stored("m-2", 2L)));
        List<ChatMessage> last = subscriber.values().get(subscriber.values().size() - 1);
        assertEquals(List.of("m-1"), last.stream().map(ChatMessage::getId).toList());
        verify(tokenStore, times(1)).readTokens();
        subscriber.cancel();
    }

    @Test public void messagesFlowDeduplicatesUnchangedSnapshotsFromUnrelatedInvalidations() {
        await(messageDao.upsert(stored("m-1", 1L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.messagesFlow(CONVERSATION_ID).test();
        assertEquals(1, subscriber.values().size());
        List<ChatMessage> first = subscriber.values().get(0);

        // Another conversation's insert invalidates the shared messages table;
        // this conversation's rendered snapshot is unchanged and must not re-emit.
        messages.put("other-1", new MessageEntity("other-1", "other-conv", 1L, "u-other", "Lan",
                "TEXT", "unrelated", null, null, null, null, 1L, null, null, null));
        messageChanges.onNext(messageChanges.getValue() + 1);
        assertEquals("unchanged snapshot must be dropped off the main thread",
                1, subscriber.values().size());
        assertEquals(first, subscriber.values().get(0));

        // A real change in this conversation still emits.
        await(messageDao.upsert(stored("m-2", 2L)));
        assertEquals(2, subscriber.values().size());
        assertEquals(List.of("m-1", "m-2"), subscriber.values().get(1).stream()
                .map(ChatMessage::getId).toList());
        subscriber.cancel();
    }

    @Test public void pinsFlowUsesTargetedMessageQueryForPinnedIds() {
        await(messageDao.upsert(stored("m-1", 1L)));
        await(messageDao.upsert(stored("m-2", 2L)));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.pinsFlow(CONVERSATION_ID).test();
        assertEquals(List.of("m-1"),
                subscriber.values().get(0).stream().map(ChatMessage::getId).toList());
        verify(messageDao, never()).messagesForConversation(CONVERSATION_ID);
        verify(messageDao, times(1)).observeByIds(List.of("m-1"));

        // A non-pinned message insert re-runs only the targeted observer and the
        // deduplicated pin list is not re-emitted to the main thread.
        await(messageDao.upsert(stored("m-2", 3L)));
        assertEquals(1, subscriber.values().size());
        verify(messageDao, times(1)).observeByIds(List.of("m-1"));
        subscriber.cancel();
    }

    @Test public void pinUpdatedPinsThenUnpinsInPinsFlow() {        await(messageDao.upsert(stored("m-9", 9L)));
        TestSubscriber<List<ChatMessage>> subscriber = repository.pinsFlow(CONVERSATION_ID).test();
        assertTrue(subscriber.values().get(0).isEmpty());
        events.onNext(new ChatEvent.PinUpdated(CONVERSATION_ID, "m-9", true));
        List<ChatMessage> pinned = subscriber.values().get(subscriber.values().size() - 1);
        assertEquals(List.of("m-9"), pinned.stream().map(ChatMessage::getId).toList());
        assertEquals("m-9", pinned.get(0).getId());
        events.onNext(new ChatEvent.PinUpdated(CONVERSATION_ID, "m-9", false));
        assertTrue(subscriber.values().get(subscriber.values().size() - 1).isEmpty());
        subscriber.cancel();
    }

    @Test public void historyRefreshStoresEmbeddedReactionsAndReplyPreview() {
        MessageDto reply = new MessageDto("m-2", 2L, CONVERSATION_ID, "u-other", "TEXT", "answer",
                new ReplyRefDto("m-1", "Lan", "question"), List.of(new ReactionSummaryDto("👍", 2, false)),
                "2026-11-03T09:12:04Z");
        when(messageApi.getMessages(eqConversation(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(reply), false))));
        await(repository.refreshHistory(CONVERSATION_ID));
        assertEquals("Lan", messages.get("m-2").getReplyToSenderName());
        assertEquals("question", messages.get("m-2").getReplyToSnippet());
        MessageReactionEntity chip = reactions.get(new ReactionKey("m-2", "👍"));
        assertEquals(2, chip.getCount());
        assertEquals(false, chip.getReactedByMe());
    }

    @Test public void historyDistinguishesAbsentFromEmptyReactions() {
        await(messageDao.upsert(stored("m-1", 1L)));
        MessageReactionEntity known = new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true);
        await(reactionDao.upsertAll(List.of(known)));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(dto("m-1", null, "u-other", 1)), false))))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(
                        dto("m-1", null, "u-other", 1).withReactions(List.of())), false))));
        await(repository.refreshHistory(CONVERSATION_ID));
        assertEquals(List.of(known), new ArrayList<>(reactions.values()));
        await(repository.refreshHistory(CONVERSATION_ID));
        assertTrue(reactions.isEmpty());
    }

    @Test public void refreshPinsReplacesConversationPinSet() {
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "stale", 1L)));
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[\"m-1\",\"m-2\"]"))));
        await(repository.refreshPins(CONVERSATION_ID));
        assertEquals(Set.of("m-1", "m-2"), pins.keySet().stream()
                .filter(key -> CONVERSATION_ID.equals(key.conversationId)).map(key -> key.messageId)
                .collect(java.util.stream.Collectors.toSet()));
    }

    @Test public void editOptimisticallyAppliesAuthoritativeServerRow() {
        await(messageDao.upsert(own("m-1", 1L, "old")));
        List<EditMessageRequest> captured = new ArrayList<>();
        when(messageApi.editMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID),
                org.mockito.ArgumentMatchers.eq("m-1"), any())).thenAnswer(call -> {
            captured.add(call.getArgument(2));
            return responseCall(Response.success(dto("m-1", null, "me-1", 1L).withContent(
                    "new", "2026-11-03T10:00:00Z")));
        });
        Result<Unit> result = await(repository.editMessage(CONVERSATION_ID, "m-1", "  new  "));
        assertTrue(result instanceof Result.Success<?>);
        assertEquals("new", captured.get(0).getContent());
        assertEquals("new", messages.get("m-1").getContent());
        assertEquals(TimeAndJwt.isoToEpochMsOrNull("2026-11-03T10:00:00Z"), messages.get("m-1").getEditedAtEpochMs());
    }

    @Test public void editSendsAndStoresRevalidatedMentionMetadata() {
        await(messageDao.upsert(own("m-mention", 1L, "Hi @Lan")));
        List<MessageMention> mentions = List.of(new MessageMention("u-lan", 3, 4));
        List<EditMessageRequest> captured = new ArrayList<>();
        when(messageApi.editMessage(anyString(), anyString(), any())).thenAnswer(call -> {
            EditMessageRequest request = call.getArgument(2);
            captured.add(request);
            return responseCall(Response.success(dto("m-mention", null, "me-1", 1L)
                    .withContent(request.getContent(), "2026-11-03T10:00:00Z")
                    .withMentionMetadata(mentions, true)));
        });
        Result<Unit> result = await(repository.editMessage(CONVERSATION_ID, "m-mention",
                "Hi @Lan", mentions, true));
        assertTrue(result instanceof Result.Success<?>);
        assertEquals(mentions, captured.get(0).getMentions());
        assertEquals(Boolean.TRUE, captured.get(0).getMentionAll());
        assertEquals(mentions, com.nexachat.data.support.MessageMentionCodec.decode(
                messages.get("m-mention").getMentionsJson()));
        assertTrue(messages.get("m-mention").isMentionAll());
    }

    @Test public void failedEditRestoresPriorContentAndTimestamp() {
        await(messageDao.upsert(own("m-1", 1L, "old")));
        when(messageApi.editMessage(anyString(), anyString(), any())).thenReturn(responseCall(Response.error(403, body(""))));
        Result<Unit> result = await(repository.editMessage(CONVERSATION_ID, "m-1", "new"));
        assertTrue(result instanceof Result.Failure<?>);
        assertEquals("old", messages.get("m-1").getContent());
        assertNull(messages.get("m-1").getEditedAtEpochMs());
    }

    @Test public void editResponseCannotRestorePreviewAfterDeleteEvent() {
        await(messageDao.upsert(own("m-1", 1L, "old")));
        await(conversationDao.upsert(conversation(1L, "old")));
        when(messageApi.editMessage(org.mockito.ArgumentMatchers.eq(CONVERSATION_ID),
                org.mockito.ArgumentMatchers.eq("m-1"), any())).thenAnswer(call -> {
            events.onNext(new ChatEvent.MessageDeleted(CONVERSATION_ID, "m-1", "2026-11-03T11:00:00Z"));
            return responseCall(Response.success(dto("m-1", null, "me-1", 1L).withContent(
                    "edited", "2026-11-03T10:00:00Z")));
        });
        await(repository.editMessage(CONVERSATION_ID, "m-1", "edited"));
        assertTrue(messages.get("m-1").getDeletedAtEpochMs() != null);
        assertNull(conversations.get(CONVERSATION_ID).getLastMessageContent());
        assertEquals(true, conversations.get(CONVERSATION_ID).getLastMessageDeleted());
    }

    @Test public void disposeDuringEditRollsBackOptimisticRow() {
        RxJavaPlugins.setIoSchedulerHandler(null);
        try {
            await(messageDao.upsert(own("m-1", 1L, "old")));
            CountDownLatch networkStarted = new CountDownLatch(1);
            CountDownLatch releaseNetwork = new CountDownLatch(1);
            CountDownLatch rollbackApplied = new CountDownLatch(1);
            doAnswer(call -> {
                MessageEntity row = call.getArgument(0);
                if (messages.containsKey(row.getId())) {
                    messages.put(row.getId(), row);
                }
                messageChanges.onNext(messageChanges.getValue() + 1);
                if ("m-1".equals(row.getId()) && "old".equals(row.getContent())
                        && row.getEditedAtEpochMs() == null) {
                    rollbackApplied.countDown();
                }
                return Completable.complete();
            }).when(messageDao).update(any());
            when(messageApi.editMessage(anyString(), anyString(), any()))
                    .thenReturn(blockingCall(networkStarted, releaseNetwork));
            TestObserver<Result<Unit>> observer =
                    repository.editMessage(CONVERSATION_ID, "m-1", "edited").test();
            awaitLatch(networkStarted);
            observer.dispose();
            releaseNetwork.countDown();
            awaitLatch(rollbackApplied);
            assertEquals("old", messages.get("m-1").getContent());
            assertNull(messages.get("m-1").getEditedAtEpochMs());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        }
    }

    @Test public void editIgnoresBlankIdenticalAndNonOwnedContent() {
        await(messageDao.upsert(own("m-1", 1L, "same")));
        await(messageDao.upsert(stored("m-2", 2L)));
        assertTrue(await(repository.editMessage(CONVERSATION_ID, "m-1", "   ")) instanceof Result.Failure<?>);
        assertTrue(await(repository.editMessage(CONVERSATION_ID, "m-1", "same")) instanceof Result.Success<?>);
        assertTrue(await(repository.editMessage(CONVERSATION_ID, "m-2", "mine now")) instanceof Result.Failure<?>);
        verify(messageApi, times(0)).editMessage(anyString(), anyString(), any());
    }

    @Test public void messageUpdatedAppliesOnceAndDuplicateBroadcastIsIdempotent() {
        await(messageDao.upsert(own("m-1", 1L, "old")));
        ChatEvent.MessageUpdated event = new ChatEvent.MessageUpdated(dto("m-1", null, "me-1", 1L)
                .withContent("edited", "2026-11-03T10:00:00Z"), CONVERSATION_ID, null);
        events.onNext(event); events.onNext(event);
        assertEquals("edited", messages.get("m-1").getContent());
        assertEquals(TimeAndJwt.isoToEpochMsOrNull("2026-11-03T10:00:00Z"), messages.get("m-1").getEditedAtEpochMs());
    }

    @Test public void messageDeletedTombstonesAndDropsReactionsAndPin() {
        await(messageDao.upsert(own("m-1", 1L, "bye")));
        await(reactionDao.upsertAll(List.of(new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true))));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        events.onNext(new ChatEvent.MessageDeleted(CONVERSATION_ID, "m-1", "2026-11-03T11:00:00Z"));
        MessageEntity row = messages.get("m-1");
        assertEquals("", row.getContent()); assertNull(row.getAttachmentsJson());
        assertEquals(TimeAndJwt.isoToEpochMsOrNull("2026-11-03T11:00:00Z"), row.getDeletedAtEpochMs());
        assertTrue(reactions.isEmpty()); assertTrue(pins.isEmpty());
        events.onNext(new ChatEvent.MessageDeleted(CONVERSATION_ID, "m-1", "2026-11-04T11:00:00Z"));
        assertEquals(TimeAndJwt.isoToEpochMsOrNull("2026-11-03T11:00:00Z"), messages.get("m-1").getDeletedAtEpochMs());
    }

    @Test public void historyTombstoneClearsRelatedStateAndInboxPreview() {
        await(messageDao.upsert(own("m-1", 1L, "bye")));
        await(messageDao.upsert(copy(stored("m-2", 2L), "m-1", null, null, null, "bye")));
        await(reactionDao.upsertAll(List.of(new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true))));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        await(conversationDao.upsert(conversation(1L, "bye")));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(new MessagePageDto(List.of(dto("m-1", null, "me-1", 1L)
                        .withDeletedAt("2026-11-03T11:00:00Z", List.of(new ReactionSummaryDto("👍", 1, true)))), false))));
        await(repository.refreshHistory(CONVERSATION_ID));
        MessageEntity row = messages.get("m-1");
        assertEquals("", row.getContent()); assertNull(row.getAttachmentsJson()); assertTrue(row.getDeletedAtEpochMs() != null);
        assertTrue(reactions.isEmpty()); assertTrue(pins.isEmpty());
        assertNull(messages.get("m-2").getReplyToSnippet());
        assertNull(conversations.get(CONVERSATION_ID).getLastMessageContent());
        assertEquals(true, conversations.get(CONVERSATION_ID).getLastMessageDeleted());
    }

    @Test public void deleteOptimisticallyTombstonesAndClearsRelatedRows() {
        await(messageDao.upsert(own("m-1", 1L, "bye")));
        await(messageDao.upsert(copy(stored("m-2", 2L), "m-1", null, null, null, "bye")));
        await(reactionDao.upsertAll(List.of(new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true))));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        when(messageApi.deleteMessage(CONVERSATION_ID, "m-1")).thenReturn(responseCall(Response.success(204, null)));
        assertTrue(await(repository.deleteMessage(CONVERSATION_ID, "m-1")) instanceof Result.Success<?>);
        MessageEntity row = messages.get("m-1");
        assertEquals("", row.getContent()); assertTrue(row.getDeletedAtEpochMs() != null);
        assertTrue(reactions.isEmpty()); assertTrue(pins.isEmpty());
        assertNull(messages.get("m-2").getReplyToSnippet());
    }

    @Test public void failedDeleteRestoresRowReactionsAndPin() {
        await(messageDao.upsert(own("m-1", 1L, "bye")));
        await(reactionDao.upsertAll(List.of(new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true))));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        when(messageApi.deleteMessage(anyString(), anyString())).thenReturn(responseCall(Response.error(403, body(""))));
        assertTrue(await(repository.deleteMessage(CONVERSATION_ID, "m-1")) instanceof Result.Failure<?>);
        assertEquals("bye", messages.get("m-1").getContent()); assertNull(messages.get("m-1").getDeletedAtEpochMs());
        assertEquals(1, reactions.size()); assertEquals(1, pins.size());
    }

    @Test public void concurrentDeleteEventWinsOverFailedDeleteRollback() {
        await(messageDao.upsert(own("m-1", 1L, "bye")));
        await(reactionDao.upsertAll(List.of(new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true))));
        await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
        await(conversationDao.upsert(conversation(1L, "bye")));
        when(messageApi.deleteMessage(CONVERSATION_ID, "m-1")).thenAnswer(call -> {
            events.onNext(new ChatEvent.MessageDeleted(CONVERSATION_ID, "m-1", "2026-11-03T11:00:00Z"));
            return responseCall(Response.error(500, body("")));
        });
        assertTrue(await(repository.deleteMessage(CONVERSATION_ID, "m-1")) instanceof Result.Failure<?>);
        assertTrue(messages.get("m-1").getDeletedAtEpochMs() != null);
        assertTrue(reactions.isEmpty()); assertTrue(pins.isEmpty());
        assertNull(conversations.get(CONVERSATION_ID).getLastMessageContent());
        assertEquals(true, conversations.get(CONVERSATION_ID).getLastMessageDeleted());
    }

    @Test public void disposeDuringDeleteRestoresOptimisticState() {
        RxJavaPlugins.setIoSchedulerHandler(null);
        try {
            await(messageDao.upsert(own("m-1", 1L, "bye")));
            await(reactionDao.upsertAll(List.of(new MessageReactionEntity("m-1", CONVERSATION_ID, "👍", 1, true))));
            await(pinDao.upsert(new PinnedMessageEntity(CONVERSATION_ID, "m-1", 1L)));
            await(conversationDao.upsert(conversation(1L, "bye")));
            CountDownLatch networkStarted = new CountDownLatch(1);
            CountDownLatch releaseNetwork = new CountDownLatch(1);
            CountDownLatch rollbackApplied = new CountDownLatch(1);
            doAnswer(call -> {
                String id = call.getArgument(0);
                ConversationEntity row = conversations.get(id);
                long seq = call.getArgument(1);
                if (row != null && seq == row.getLastMessageSeq()) {
                    conversations.put(id, conversationLast(row, seq, call.getArgument(2),
                            row.getLastMessageSenderName(), row.getLastMessageAt(), false));
                }
                rollbackApplied.countDown();
                return Completable.complete();
            }).when(conversationDao).updateLastMessageContent(anyString(), anyLong(), any());
            Call<Void> pending = blockingCall(networkStarted, releaseNetwork);
            when(messageApi.deleteMessage(anyString(), anyString())).thenReturn(pending);
            TestObserver<Result<Unit>> observer =
                    repository.deleteMessage(CONVERSATION_ID, "m-1").test();
            awaitLatch(networkStarted);
            observer.dispose();
            releaseNetwork.countDown();
            awaitLatch(rollbackApplied);
            assertEquals("bye", messages.get("m-1").getContent());
            assertNull(messages.get("m-1").getDeletedAtEpochMs());
            assertEquals(1, reactions.size());
            assertEquals(1, pins.size());
            assertEquals("bye", conversations.get(CONVERSATION_ID).getLastMessageContent());
            assertEquals(false, conversations.get(CONVERSATION_ID).getLastMessageDeleted());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        }
    }

    @Test public void deletingInboxLastMessageSetsNeutralSnippetFlag() {
        await(messageDao.upsert(own("m-1", 1L, "bye")));
        await(conversationDao.upsert(conversation(1L, "bye")));
        when(messageApi.deleteMessage(anyString(), anyString())).thenReturn(responseCall(Response.success(204, null)));
        await(repository.deleteMessage(CONVERSATION_ID, "m-1"));
        ConversationEntity row = conversations.get(CONVERSATION_ID);
        assertEquals(true, row.getLastMessageDeleted()); assertNull(row.getLastMessageContent());
    }

    @Test public void deletingAlreadyDeletedMessageIsIdempotent() {
        await(messageDao.upsert(copy(own("m-1", 1L, ""), null, null, null, 5L, null)));
        assertTrue(await(repository.deleteMessage(CONVERSATION_ID, "m-1")) instanceof Result.Success<?>);
        verify(messageApi, times(0)).deleteMessage(anyString(), anyString());
    }

    @Test public void deleteForMeHidesTheMessageFromTheRoomProjection() {
        await(messageDao.upsert(own("m-local", 1L, "private to this device")));
        TestSubscriber<List<ChatMessage>> observer = repository.messagesFlow(CONVERSATION_ID).test();
        observer.assertValueAt(0, items -> items.stream().anyMatch(item -> "m-local".equals(item.getId())));

        await(repository.hideMessageForMe("m-local"));

        observer.assertValueAt(observer.values().size() - 1,
                items -> items.stream().noneMatch(item -> "m-local".equals(item.getId())));
        observer.cancel();
    }

    @Test public void messageDeleteRequestReachesServerForAdminAuthorization() {
        await(messageDao.upsert(stored("m-admin", 2L)));
        when(messageApi.deleteMessage(CONVERSATION_ID, "m-admin"))
                .thenReturn(responseCall(Response.success(204, null)));

        assertTrue(await(repository.deleteMessage(CONVERSATION_ID, "m-admin"))
                instanceof Result.Success<?>);

        verify(messageApi).deleteMessage(CONVERSATION_ID, "m-admin");
    }

    @Test public void searchWritesThroughAndHydratesPage() {
        when(messageApi.searchMessages(CONVERSATION_ID, "hi", MessageApi.DEFAULT_SEARCH_LIMIT, null))
                .thenReturn(responseCall(Response.success(new MessagePageDto(
                        List.of(dto("m-9", null, "u-other", 9L).withContent("hi there")), 9L, true))));
        Result<MessageSearchResult> result = await(repository.searchMessages(CONVERSATION_ID, "  hi  "));
        MessageSearchResult page = ((Result.Success<MessageSearchResult>) result).getValue();
        assertEquals(List.of("m-9"), page.getItems().stream().map(ChatMessage::getId).toList());
        assertEquals("hi there", page.getItems().get(0).getContent()); assertTrue(page.getHasMore());
        assertEquals(Long.valueOf(9L), page.getNextBeforeSeq()); assertEquals("hi there", messages.get("m-9").getContent());
    }

    @Test public void shortSearchDoesNotCallApi() {
        Result<MessageSearchResult> result = await(repository.searchMessages(CONVERSATION_ID, " h "));
        assertTrue(result instanceof Result.Success<?>);
        assertTrue(((Result.Success<MessageSearchResult>) result).getValue().getItems().isEmpty());
        verify(messageApi, times(0)).searchMessages(anyString(), anyString(), anyInt(), nullable(Long.class));
    }

    @Test public void timestampConversionHandlesFractionalOffsetsAndInvalidInput() {
        long expected = Instant.parse("2026-11-03T10:00:00.123456789Z").toEpochMilli();
        assertEquals(Long.valueOf(expected), TimeAndJwt.isoToEpochMsOrNull("2026-11-03T12:00:00.123456789+02:00"));
        assertNull(TimeAndJwt.isoToEpochMsOrNull("not-a-timestamp"));
    }

    @Test public void loadUntilLoadedReturnsImmediatelyWhenPresent() {
        await(messageDao.upsert(stored("m-9", 9L)));
        assertEquals(MessageJump.Found, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-9")));
        verify(messageApi, times(0)).getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt());
    }

    @Test public void loadUntilLoadedPagesBackwardUntilTargetIsStored() {
        await(messageDao.upsert(stored("m-90", 90L)));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-45", 45L)))))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-10", 10L)))))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-2", 2L)))));
        assertEquals(MessageJump.Found, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-2")));
        assertTrue(messages.containsKey("m-2"));
        verify(messageApi, times(3)).getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt());
        verify(messageApi).getMessages(CONVERSATION_ID, 45L, null, MessageApi.DEFAULT_PAGE_SIZE);
        verify(messageApi).getMessages(CONVERSATION_ID, 10L, null, MessageApi.DEFAULT_PAGE_SIZE);
    }

    @Test public void loadUntilLoadedStopsAtPageBudget() {
        await(messageDao.upsert(stored("m-90", 90L)));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-x", 1L)))));
        assertEquals(MessageJump.NotFound, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-gone", 3)));
        verify(messageApi, times(3)).getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt());
    }

    @Test public void loadUntilLoadedStopsWhenServerHasNoOlderHistory() {
        await(messageDao.upsert(stored("m-5", 5L)));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(responseCall(Response.success(page(false))));
        assertEquals(MessageJump.NotFound, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-old")));
        verify(messageApi, times(1)).getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt());
    }

    @Test public void loadUntilLoadedSurfacesPageFailure() {
        await(messageDao.upsert(stored("m-5", 5L)));
        when(messageApi.getMessages(anyString(), nullable(Long.class), nullable(Long.class), anyInt()))
                .thenReturn(failedCall(new IOException("down")));
        MessageJump jump = await(repository.loadUntilLoaded(CONVERSATION_ID, "m-old"));
        assertTrue(jump instanceof MessageJump.Failed);
        assertTrue(((MessageJump.Failed) jump).getError() instanceof ApiError.Network);
    }

    @Test public void loadUntilLoadedWithTargetSeqPagesContiguouslyAtMaxPageSizeInsideHorizon() {
        await(messageDao.upsert(stored("m-500", 500L)));
        when(messageApi.getMessages(CONVERSATION_ID, 500L, null, MessageApi.MAX_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-120", 120L)))));

        assertEquals(MessageJump.Found, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-120", 120L, 20)));
        verify(messageApi).getMessages(CONVERSATION_ID, 500L, null, MessageApi.MAX_PAGE_SIZE);
    }

    @Test public void loadUntilLoadedWithTargetSeqBeyondHorizonJumpsDirectlyAndCleansOnReopen() {
        await(messageDao.upsert(stored("m-5000", 5000L)));
        java.util.concurrent.atomic.AtomicLong recordedFloor = new java.util.concurrent.atomic.AtomicLong();
        when(tokenStore.recordHistoryJumpFloorIfAbsent(eqConversation(), anyLong())).thenAnswer(call -> {
            recordedFloor.compareAndSet(0L, call.getArgument(1));
            return Completable.complete();
        });
        when(tokenStore.consumeHistoryJumpFloor(eqConversation()))
                .thenAnswer(call -> Single.just(recordedFloor.getAndSet(0L)));
        when(messageApi.getMessages(CONVERSATION_ID, 15L + MessageRepository.JUMP_ANCHOR_LOOKAHEAD,
                null, MessageApi.DEFAULT_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-15", 15L)))));
        when(messageApi.getMessages(CONVERSATION_ID, null, 5000L, MessageApi.DEFAULT_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(page(false))));
        when(messageApi.getPins(CONVERSATION_ID)).thenReturn(responseCall(Response.success(body("[]"))));

        assertEquals(MessageJump.Found, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-15", 15L, 20)));
        assertTrue(messages.containsKey("m-15"));
        assertEquals(5000L, recordedFloor.get());

        await(repository.openConversation(CONVERSATION_ID));
        assertFalse(messages.containsKey("m-15"));
        assertTrue(messages.containsKey("m-5000"));
    }

    @Test public void loadUntilLoadedWithTargetSeqInsideLoadedRangeFetchesCenteredWithoutBackwardScan() {
        await(messageDao.upsert(stored("m-10", 10L)));
        await(messageDao.upsert(stored("m-30", 30L)));
        when(messageApi.getMessages(CONVERSATION_ID, 20L + MessageRepository.JUMP_ANCHOR_LOOKAHEAD,
                null, MessageApi.DEFAULT_PAGE_SIZE))
                .thenReturn(responseCall(Response.success(page(true, storedDto("m-20", 20L)))));

        assertEquals(MessageJump.Found, await(repository.loadUntilLoaded(CONVERSATION_ID, "m-20", 20L, 20)));
        verify(messageApi, times(0)).getMessages(CONVERSATION_ID, 10L, null, MessageApi.DEFAULT_PAGE_SIZE);
        verify(messageApi).getMessages(CONVERSATION_ID, 20L + MessageRepository.JUMP_ANCHOR_LOOKAHEAD,
                null, MessageApi.DEFAULT_PAGE_SIZE);
    }

    @Test public void selfMessageReadEventAdoptsWatermarkAndClearsUnreadBadge() {
        conversations.put(CONVERSATION_ID, conversationCopy(conversation(12L, "hello"),
                "hello", 0L, 3, false));

        events.onNext(new ChatEvent.MessageRead(CONVERSATION_ID, "me-1", 12L));

        assertEquals(12L, repository.peekLocalReadSeq(CONVERSATION_ID));
        assertEquals(0, conversations.get(CONVERSATION_ID).getUnreadCount());
        assertEquals(0L, conversations.get(CONVERSATION_ID).getPeerReadSeq());
    }

    private void syncOutbox() {
        outboxChanges.onNext(outbox.values().stream()
                .sorted(java.util.Comparator.comparingLong(OutboxEntity::getCreatedAt)).toList());
    }

    private static <T> Call<T> responseCall(Response<T> response) { return responseCall(response, () -> {}); }
    private static <T> Call<T> responseCall(Response<T> response, Runnable beforeExecute) {
        return new StubCall<>(() -> {
            beforeExecute.run();
            return response;
        });
    }
    private static <T> Call<T> failedCall(Throwable error) {
        return new StubCall<>(() -> {
            if (error instanceof IOException io) throw io;
            if (error instanceof RuntimeException runtime) throw runtime;
            throw new RuntimeException(error);
        });
    }
    private static <T> Call<T> blockingCall(CountDownLatch started, CountDownLatch release) {
        return new StubCall<>(() -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("disposed request");
        });
    }

    @FunctionalInterface
    private interface CallAction<T> {
        Response<T> execute() throws IOException;
    }

    private static final class StubCall<T> implements Call<T> {
        private final CallAction<T> action;
        private volatile boolean executed;
        private volatile boolean canceled;

        public StubCall(CallAction<T> action) {
            this.action = action;
        }

        @Override public Response<T> execute() throws IOException {
            executed = true;
            return action.execute();
        }
        @Override public void enqueue(retrofit2.Callback<T> callback) { throw new UnsupportedOperationException(); }
        @Override public boolean isExecuted() { return executed; }
        @Override public void cancel() { canceled = true; }
        @Override public boolean isCanceled() { return canceled; }
        @Override public Call<T> clone() { return new StubCall<>(action); }
        @Override public okhttp3.Request request() {
            return new okhttp3.Request.Builder().url("http://localhost/").build();
        }
        @Override public okio.Timeout timeout() { return okio.Timeout.NONE; }
    }
    private static void awaitLatch(CountDownLatch latch) {
        try { assertTrue("timed out waiting for request", latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
    private static ResponseBody body(String value) { return ResponseBody.create(null, value); }
    private static String jwtFor(String userId) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return "header." + payload + ".signature";
    }
    private static OutboxEntity outbox(String id, String content, String state, long createdAt) {
        return new OutboxEntity(id, CONVERSATION_ID, "TEXT", content, null, state, createdAt,
                "", "[]", false, "me-1");
    }
    private static MessageDto dto(String id, String clientId, String senderId, long seq) {
        return new MessageDto(id, seq, CONVERSATION_ID, senderId, clientId, "TEXT", "hi", "2026-11-03T09:12:04Z");
    }
    private static MessageDto storedDto(String id, long seq) {
        return new MessageDto(id, seq, CONVERSATION_ID, "u-other", "TEXT", id, "2026-11-03T09:12:04Z");
    }
    private static MessagePageDto page(boolean hasMore, MessageDto... rows) {
        return new MessagePageDto(List.of(rows), hasMore);
    }
    private static MessageEntity stored(String id, long seq) {
        return new MessageEntity(id, CONVERSATION_ID, seq, "u-other", "Lan", "TEXT", id,
                null, null, null, null, seq, null, null, null);
    }
    private static MessageEntity own(String id, long seq, String content) {
        return new MessageEntity(id, CONVERSATION_ID, seq, "me-1", "Me", "TEXT", content,
                null, null, null, null, seq, null, null, null);
    }
    private static MessageEntity copy(MessageEntity source, String replyToId, String attachmentsJson,
            Long editedAt, Long deletedAt, String replySnippet) {
        return new MessageEntity(source.getId(), source.getConversationId(), source.getSeq(), source.getSenderId(),
                source.getSenderDisplayName(), source.getType(), source.getContent(), source.getClientMessageId(),
                replyToId != null ? replyToId : source.getReplyToId(), source.getReplyToSenderName(), replySnippet,
                source.getCreatedAt(), attachmentsJson, editedAt, deletedAt,
                deletedAt == null ? source.getMentionsJson() : "[]",
                deletedAt == null && source.isMentionAll());
    }
    private static ConversationEntity conversation(long seq, String content) {
        return new ConversationEntity(CONVERSATION_ID, "DIRECT", null, seq, content, "Me", seq, 0,
                "Lan", null, null, 0L, null, null, false);
    }
    private static ConversationEntity conversationCopy(ConversationEntity row, String content,
            long peerRead, int unread, boolean deleted) {
        return new ConversationEntity(row.getId(), row.getType(), row.getTitle(), row.getLastMessageSeq(),
                content, row.getLastMessageSenderName(), row.getLastMessageAt(), unread, row.getOtherUserName(),
                row.getOtherUserAvatar(), row.getAvatarUrl(), peerRead, row.getMyRole(), row.getOtherUserId(), deleted);
    }
    private static ConversationEntity conversationLast(ConversationEntity row, long seq, String content,
            String sender, Long at, boolean deleted) {
        return new ConversationEntity(row.getId(), row.getType(), row.getTitle(), seq, content, sender, at,
                row.getUnreadCount(), row.getOtherUserName(), row.getOtherUserAvatar(), row.getAvatarUrl(),
                row.getPeerReadSeq(), row.getMyRole(), row.getOtherUserId(), deleted);
    }
    private static String eqConversation() { return org.mockito.ArgumentMatchers.eq(CONVERSATION_ID); }

    private static <T> T await(Single<T> source) {
        TestObserver<T> observer = source.test();
        observer.awaitDone(5, TimeUnit.SECONDS).assertNoErrors().assertComplete();
        return observer.values().get(0);
    }
    private static void await(Completable source) {
        TestObserver<Void> observer = source.test();
        observer.awaitDone(5, TimeUnit.SECONDS).assertNoErrors().assertComplete();
    }
    private static <T> T awaitMaybe(Maybe<T> source) {
        TestObserver<T> observer = source.test();
        observer.awaitDone(5, TimeUnit.SECONDS).assertNoErrors().assertComplete();
        return observer.values().isEmpty() ? null : observer.values().get(0);
    }

    private record ReactionKey(String messageId, String emoji) {}
    private record PinKey(String conversationId, String messageId) {}
}
