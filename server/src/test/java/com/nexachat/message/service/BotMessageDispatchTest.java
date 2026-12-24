package com.nexachat.message.service;


import com.nexachat.message.entity.Message;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.controller.MessageController;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.config.MessageRecallProperties;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.service.MessageSendDispatcher;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.support.BotCommandRouter;
import com.nexachat.bot.support.BotCommands;
import com.nexachat.bot.service.BotService;
import com.nexachat.bot.service.BotSourceAdmission;
import com.nexachat.bot.repository.BotUpdateRepository;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.e2ee.service.E2eeDeviceService;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.streak.service.StreakService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.model.StompUserPrincipal;
import com.nexachat.ws.controller.WsMessageController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Focused unit evidence for the atomic source/reply/queue dispatch path:
 * created-only routing, current capability guards before dedup, the shared
 * restricted normal writer, deterministic notices and the two-attempt
 * outside-transaction dispatcher used by both REST and STOMP transports.
 */
class BotMessageDispatchTest {

    private final UUID sender = UUID.randomUUID();
    private final UUID chat = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID externalBot = UUID.randomUUID();
    private final UUID installEpoch = UUID.randomUUID();
    private final UUID membershipEpoch = UUID.randomUUID();
    private final UUID sourceMessage = UUID.randomUUID();

    private final MessageRepository messages = mock(MessageRepository.class);
    private final MessageAttachmentRepository attachments = mock(MessageAttachmentRepository.class);
    private final MessageReactionRepository reactions = mock(MessageReactionRepository.class);
    private final ReactionEventRepository reactionEvents = mock(ReactionEventRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationMemberRepository members = mock(ConversationMemberRepository.class);
    private final PinnedMessageRepository pins = mock(PinnedMessageRepository.class);
    private final StorageService storage = mock(StorageService.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserBlockRepository blocks = mock(UserBlockRepository.class);
    private final BotService bots = mock(BotService.class);
    private final BotSourceAdmission admission = mock(BotSourceAdmission.class);
    private final BotUpdateRepository updates = mock(BotUpdateRepository.class);
    private final StreakService streak = mock(StreakService.class);
    private final Conversation conversation = mock(Conversation.class);

    private final Map<String, MessageRow> stored = new HashMap<>();
    private final List<Object> published = new ArrayList<>();
    private final AtomicLong changeVersion = new AtomicLong();
    private long nextSeq = 20;

    private MessageService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<E2eeDeviceService> e2ee = mock(ObjectProvider.class);
        service = new MessageService(messages, null, attachments, reactions, reactionEvents,
                conversations, members, users, pins, storage, publisher, new SyncProperties(),
                new MessageRecallProperties(), e2ee, blocks);
        service.setBotService(bots);
        service.setBotSourceAdmission(admission);
        service.setBotUpdateRepository(updates);
        service.setStreakService(streak);

        when(conversation.getId()).thenReturn(chat);
        when(conversation.getType()).thenReturn(Conversation.Type.DIRECT);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        when(members.existsByConversation_IdAndUser_Id(chat, sender)).thenReturn(true);
        when(members.findOtherMemberIds(chat, sender)).thenReturn(List.of());
        when(members.advanceReadWatermark(any(), any(), anyLong())).thenReturn(0);
        when(users.findAccountKindById(sender)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(users.findAuthValidityById(sender)).thenReturn(Optional.empty());
        when(conversations.findByIdForUpdate(chat)).thenReturn(Optional.of(conversation));
        when(conversations.incrementAndGetChangeVersion(chat))
                .thenAnswer(inv -> changeVersion.incrementAndGet());
        when(attachments.findByMessage_IdIn(any())).thenReturn(List.of());
        when(reactions.findRowsByMessageIdIn(any())).thenReturn(List.of());
        when(messages.findAdmittedReplyRefsByIdIn(any(), any())).thenReturn(List.of());
        when(messages.findReplyRefsByIdIn(any())).thenReturn(List.of());
        when(messages.findE2eeByIdIn(any())).thenReturn(List.of());
        doAnswer(inv -> {
            published.add(inv.getArgument(0));
            return null;
        }).when(publisher).publishEvent(any(Object.class));
        when(messages.insertIgnoringDuplicateKey(any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    UUID conversationId = inv.getArgument(0);
                    UUID senderId = inv.getArgument(1);
                    UUID clientId = inv.getArgument(2);
                    String type = inv.getArgument(3);
                    String content = inv.getArgument(4);
                    UUID replyTo = inv.getArgument(5);
                    boolean suppressed = inv.getArgument(6);
                    String storeKey = senderId + ":" + clientId;
                    if (stored.containsKey(storeKey)) {
                        return 0;
                    }
                    MessageRow row = new MessageRow(UUID.randomUUID(), conversationId, nextSeq++,
                            senderId, displayName(senderId), Message.Type.valueOf(type), content,
                            clientId, replyTo, Instant.now(), null, null, false,
                            changeVersion.get(), 1L);
                    stored.put(storeKey, row);
                    return 1;
                });
        when(messages.findRowBySenderAndClientMessageId(any(), any())).thenAnswer(inv ->
                Optional.ofNullable(stored.get(inv.getArgument(0) + ":" + inv.getArgument(1))));

        BotSourceAdmission.SourceCapture capture = capture(
                new BotSourceAdmission.InstalledBotState(externalBot, BotCatalog.KIND_EXTERNAL,
                        "ext_bot", "Ext Bot", "External test bot", owner, true, false, true,
                        "HUMAN", installEpoch, 1L));
        when(admission.capture(chat, sender)).thenReturn(capture);
        when(admission.currentMembershipEpoch(chat, sender)).thenReturn(membershipEpoch);
    }

    // ------------------------------------------------------------ public send

    @Test
    void botCallerCannotUsePublicSend() {
        UUID botId = BotCatalog.all().getFirst().id();
        when(users.findAccountKindById(botId)).thenReturn(Optional.of(User.AccountKind.BOT));
        assertThatThrownBy(() -> service.send(botId, chat,
                new SendMessageRequest(key, "TEXT", "/help", null, List.of())))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED));
        verifyNoInteractions(bots);
    }

    @Test
    void createdOnlySharedRestrictedWriterOrdersSourceReplyAndCreditsOnlyHumanRead() {
        var helper = BotCatalog.all().getFirst();
        when(bots.route(eq(conversation), any(MessageRow.class))).thenReturn(
                new BotCommandRouter.Builtin(new BotCommands.Reply(helper,
                        "Helper Bot (@helper_bot)\nHi")));

        MessageService.SendResult result = service.send(sender, chat,
                new SendMessageRequest(key, "TEXT", "/echo Hi", null, List.of()));

        assertThat(result.created()).isTrue();
        UUID sourceId = result.message().id();
        UUID replyKey = UUID.nameUUIDFromBytes(("nexachat:bot:" + sourceId + ":" + helper.id())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        MessageRow source = stored.get(sender + ":" + key);
        MessageRow reply = stored.get(helper.id() + ":" + replyKey);
        assertThat(source).isNotNull();
        assertThat(reply).isNotNull();
        assertThat(reply.type()).isEqualTo(Message.Type.TEXT);
        assertThat(reply.replyToId()).isEqualTo(sourceId);
        assertThat(reply.content()).isEqualTo("Helper Bot (@helper_bot)\nHi");
        assertThat(published).hasSize(2);
        assertThat(((MessageCreatedEvent) published.get(0)).message().id()).isEqualTo(sourceId);
        assertThat(((MessageCreatedEvent) published.get(1)).message().id()).isEqualTo(reply.id());
        verify(members).advanceReadWatermark(chat, sender, source.seq());
        verify(members, never()).advanceReadWatermark(eq(chat), eq(helper.id()), anyLong());
        verify(members, never()).advanceReadWatermark(eq(chat), eq(sender), eq(reply.seq()));
        verify(streak).recordMessageSent(eq(chat), any(), eq(sender), eq(source.createdAt()));
        verify(streak, never()).recordMessageSent(eq(chat), any(), eq(helper.id()), any());
        verify(conversations).advanceLastMessage(chat, source.id(), source.seq());
        verify(conversations).advanceLastMessage(chat, reply.id(), reply.seq());
    }

    @Test
    void replayNeverRoutesOrInsertsReply() {
        MessageRow existing = source();
        stored.put(sender + ":" + key, existing);

        MessageService.SendResult result = service.send(sender, chat,
                new SendMessageRequest(key, "TEXT", "/echo Hi", null, List.of()));

        assertThat(result.created()).isFalse();
        assertThat(result.message().id()).isEqualTo(existing.id());
        verifyNoInteractions(bots, updates);
        verify(messages, never()).insertIgnoringDuplicateKey(any(), any(), any(), any(), any(), any(), anyBoolean());
        assertThat(published).hasSize(1);
        assertThat(((MessageCreatedEvent) published.getFirst()).replay()).isTrue();
    }

    @Test
    void externalRouteEnqueuesOnlyCreatedHumanPlainSlashSourceAtomically() {
        when(bots.route(eq(conversation), any(MessageRow.class))).thenReturn(
                new BotCommandRouter.External(externalBot, "ext_bot", "ping", "hi",
                        "/ping@ext_bot hi"));
        when(updates.enqueue(any(), any(), any(), any(), anyLong(), any(), any(), any()))
                .thenReturn(new BotUpdateRepository.EnqueueResult(
                        BotUpdateRepository.EnqueueStatus.ENQUEUED, 5L));

        MessageService.SendResult result = service.send(sender, chat,
                new SendMessageRequest(key, "TEXT", "/ping@ext_bot hi", null, List.of()));

        assertThat(result.created()).isTrue();
        MessageRow source = stored.get(sender + ":" + key);
        verify(users).lockForShareSorted(anyList());
        verify(admission).lockExternalBotsForUpdate(List.of(externalBot));
        verify(admission).revalidateInstalledSet(any());
        verify(updates).enqueue(eq(externalBot), eq(chat), eq(source.id()), eq(sender),
                eq(source.changeVersion()), eq(installEpoch), eq(membershipEpoch),
                eq(source.expiresAt()));
        assertThat(stored).hasSize(1);
        assertThat(published).hasSize(1);
    }

    @Test
    void queueFullPreservesSourceAndWritesDeterministicBusyNotice() {
        when(bots.route(eq(conversation), any(MessageRow.class))).thenReturn(
                new BotCommandRouter.External(externalBot, "ext_bot", "ping", "", "/ping@ext_bot"));
        when(updates.enqueue(any(), any(), any(), any(), anyLong(), any(), any(), any()))
                .thenReturn(new BotUpdateRepository.EnqueueResult(
                        BotUpdateRepository.EnqueueStatus.QUEUE_FULL, 0));

        MessageService.SendResult result = service.send(sender, chat,
                new SendMessageRequest(key, "TEXT", "/ping@ext_bot", null, List.of()));

        assertThat(result.created()).isTrue();
        MessageRow source = stored.get(sender + ":" + key);
        MessageRow notice = stored.values().stream()
                .filter(row -> row.type() == Message.Type.SYSTEM).findFirst().orElse(null);
        assertThat(notice).isNotNull();
        assertThat(notice.senderId()).isEqualTo(sender);
        assertThat(notice.replyToId()).isEqualTo(source.id());
        assertThat(notice.content()).contains("busy");
        String expected = BotCommands.boundContent(
                "This bot is busy right now and cannot accept new commands. Your message was sent; please try again shortly.");
        UUID expectedKey = UUID.nameUUIDFromBytes(
                ("nexachat:bot-routing-fallback:" + source.id() + ":" + expected)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(notice.clientMessageId()).isEqualTo(expectedKey);
        verify(members).advanceReadWatermark(chat, sender, source.seq());
        verify(members, never()).advanceReadWatermark(chat, sender, notice.seq());
        verify(streak).recordMessageSent(eq(chat), any(), eq(sender), eq(source.createdAt()));
    }

    @Test
    void routerNoticeWritesDeterministicSystemNoticeWithoutHumanReadOrQueue() {
        UUID noticeKey = UUID.nameUUIDFromBytes("notice-key".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(bots.route(eq(conversation), any(MessageRow.class))).thenAnswer(inv -> {
            MessageRow source = inv.getArgument(1);
            return new BotCommandRouter.Notice("Choose a bot:\n/ping@ext_bot", sender,
                    source.id(), noticeKey);
        });

        service.send(sender, chat, new SendMessageRequest(key, "TEXT", "/ping", null, List.of()));

        MessageRow source = stored.get(sender + ":" + key);
        MessageRow notice = stored.get(sender + ":" + noticeKey);
        assertThat(notice).isNotNull();
        assertThat(notice.type()).isEqualTo(Message.Type.SYSTEM);
        assertThat(notice.replyToId()).isEqualTo(source.id());
        assertThat(notice.content()).isEqualTo("Choose a bot:\n/ping@ext_bot");
        verify(members).advanceReadWatermark(chat, sender, source.seq());
        verify(members, never()).advanceReadWatermark(chat, sender, notice.seq());
        verifyNoInteractions(updates);
        verify(streak).recordMessageSent(eq(chat), any(), eq(sender), eq(source.createdAt()));
    }

    @Test
    void strictMismatchIsReturnedForDispatcherRollbackWhileSafeSendWritesFallbackNotice() {
        doThrow(new BotSourceAdmission.AdmissionSetChangedException())
                .when(admission).revalidateInstalledSet(any());
        SendMessageRequest request = new SendMessageRequest(key, "TEXT", "/echo Hi", null, List.of());

        assertThatThrownBy(() -> service.sendStrictAdmission(sender, chat, request))
                .isInstanceOf(BotSourceAdmission.AdmissionSetChangedException.class);
        assertThat(stored).isEmpty();
        verifyNoInteractions(bots);

        when(bots.route(eq(conversation), any(MessageRow.class))).thenReturn(new BotCommandRouter.None());
        MessageService.SendResult safe = service.send(sender, chat, request);
        assertThat(safe.created()).isTrue();
        MessageRow source = stored.get(sender + ":" + key);
        MessageRow notice = stored.values().stream()
                .filter(row -> row.type() == Message.Type.SYSTEM).findFirst().orElse(null);
        assertThat(source).isNotNull();
        assertThat(notice).isNotNull();
        assertThat(notice.replyToId()).isEqualTo(source.id());
        assertThat(notice.content()).contains("routing changed");
        verifyNoInteractions(bots);
        verifyNoInteractions(updates);
    }

    // ------------------------------------------------- restricted external reply

    @Test
    void restrictedExternalReplyValidatesBeforeDedupAndRejectsFingerprintConflict() {
        UUID sourceId = sourceMessage;
        BotSourceAdmission.ReplyCapture capture = new BotSourceAdmission.ReplyCapture(
                externalBot, 5L, chat, sourceId, sender, "DIRECT", null,
                List.of(externalBot, owner, sender));
        when(admission.captureReplyParents(externalBot, 5L)).thenReturn(capture);
        when(admission.validateReplyCapability(eq(externalBot), eq(1L), eq(5L), eq(chat), eq(sourceId)))
                .thenReturn(new BotSourceAdmission.ReplyCapability(externalBot, owner, "ext_bot",
                        "Ext Bot", sourceId, chat, sender, "Sender", "/ping", "DIRECT",
                        Instant.now(), Instant.now().plusSeconds(3600), installEpoch,
                        membershipEpoch, 4L));
        UUID client = UUID.randomUUID();
        MessageRow replay = new MessageRow(UUID.randomUUID(), chat, 99L, externalBot,
                "Ext Bot", Message.Type.TEXT, "Ext Bot (@ext_bot)\nfirst", client, sourceId,
                Instant.now(), null, null, false, 3L, 1L);
        stored.put(externalBot + ":" + client, replay);

        assertThatThrownBy(() -> service.sendExternalBotMessage(new MessageService.ExternalBotSend(
                externalBot, 1L, chat, client, "changed", sourceId, 5L)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ApiErrorCode.IDEMPOTENCY_KEY_REUSED));
        verify(admission).validateReplyCapability(eq(externalBot), eq(1L), eq(5L), eq(chat), eq(sourceId));

        MessageService.SendResult replayed = service.sendExternalBotMessage(
                new MessageService.ExternalBotSend(externalBot, 1L, chat, client, "first", sourceId, 5L));
        assertThat(replayed.created()).isFalse();
        assertThat(replayed.message().id()).isEqualTo(replay.id());

        assertThatThrownBy(() -> service.sendExternalBotMessage(new MessageService.ExternalBotSend(
                externalBot, 1L, chat, UUID.randomUUID(), "x".repeat(4097), sourceId, 5L)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        MessageService.SendResult created = service.sendExternalBotMessage(
                new MessageService.ExternalBotSend(externalBot, 1L, chat, UUID.randomUUID(),
                        "hello", sourceId, 5L));
        assertThat(created.created()).isTrue();
        assertThat(created.message().senderId()).isEqualTo(externalBot);
        assertThat(created.message().replyToId()).isEqualTo(sourceId);
        assertThat(created.message().content()).isEqualTo("Ext Bot (@ext_bot)\nhello");
        verify(members, never()).advanceReadWatermark(any(), any(), anyLong());
        verifyNoInteractions(streak);
        verify(updates, never()).enqueue(any(), any(), any(), any(), anyLong(), any(), any(), any());
    }

    @Test
    void restrictedReplyGuardFailureWinsOverMatchingDedupReplay() {
        BotSourceAdmission.ReplyCapture capture = new BotSourceAdmission.ReplyCapture(
                externalBot, 5L, chat, sourceMessage, sender, "DIRECT", null,
                List.of(externalBot, owner, sender));
        when(admission.captureReplyParents(externalBot, 5L)).thenReturn(capture);
        when(admission.validateReplyCapability(any(), any(), anyLong(), any(), any()))
                .thenThrow(ApiException.of(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available"));
        UUID client = UUID.randomUUID();
        stored.put(externalBot + ":" + client, new MessageRow(UUID.randomUUID(), chat, 99L,
                externalBot, "Ext Bot", Message.Type.TEXT, "Ext Bot (@ext_bot)\nhello", client,
                sourceMessage, Instant.now(), null, null, false, 3L, 1L));

        assertThatThrownBy(() -> service.sendExternalBotMessage(new MessageService.ExternalBotSend(
                externalBot, 1L, chat, client, "hello", sourceMessage, 5L)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE));
        verify(messages, never()).insertIgnoringDuplicateKey(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    // --------------------------------------------------------- dispatcher/HTTP

    @Test
    void dispatcherRetriesOnlyOnAdmissionSetMismatchAndAtMostTwice() {
        MessageService mockService = mock(MessageService.class);
        SendMessageRequest request = new SendMessageRequest(key, "TEXT", "/echo Hi", null, List.of());
        MessageService.SendResult result = new MessageService.SendResult(null, true);
        when(mockService.sendStrictAdmission(sender, chat, request))
                .thenThrow(new BotSourceAdmission.AdmissionSetChangedException());
        when(mockService.send(sender, chat, request)).thenReturn(result);
        MessageSendDispatcher dispatcher = new MessageSendDispatcher(mockService);

        assertThat(dispatcher.send(sender, chat, request)).isSameAs(result);
        verify(mockService).sendStrictAdmission(sender, chat, request);
        verify(mockService).send(sender, chat, request);

        MessageService second = mock(MessageService.class);
        ApiException blocked = ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        when(second.sendStrictAdmission(sender, chat, request)).thenThrow(blocked);
        MessageSendDispatcher noRetry = new MessageSendDispatcher(second);
        assertThatThrownBy(() -> noRetry.send(sender, chat, request)).isSameAs(blocked);
        verify(second, never()).send(any(), any(), any());
    }

    @Test
    void restAndStompTransportsRouteSendThroughTheSharedDispatcher() {
        MessageService mockService = mock(MessageService.class);
        MessageSendDispatcher dispatcher = mock(MessageSendDispatcher.class);
        when(dispatcher.send(any(), any(), any())).thenReturn(new MessageService.SendResult(null, true));

        MessageController rest = new MessageController(mockService, dispatcher);
        SendMessageRequest request = new SendMessageRequest(key, "TEXT", "hello", null, List.of());
        ResponseEntity<MessageResponse> response = rest.send(new JwtPrincipal(sender), chat, request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        verify(dispatcher).send(sender, chat, request);
        verify(mockService, never()).send(any(), any(), any());
        verify(mockService, never()).sendStrictAdmission(any(), any(), any());

        WsMessageController stomp = new WsMessageController(mockService,
                mock(SimpMessagingTemplate.class), dispatcher);
        stomp.send(chat, request, new StompUserPrincipal(sender));
        verify(dispatcher, org.mockito.Mockito.times(2)).send(sender, chat, request);
        verify(mockService, never()).send(any(), any(), any());
    }

    // --------------------------------------------------------------- helpers

    private BotSourceAdmission.SourceCapture capture(
            BotSourceAdmission.InstalledBotState... installed) {
        List<BotSourceAdmission.InstalledBotState> states = List.of(installed);
        List<UUID> parents = new ArrayList<>();
        parents.add(sender);
        List<UUID> externalIds = new ArrayList<>();
        for (BotSourceAdmission.InstalledBotState state : states) {
            parents.add(state.botId());
            if (state.ownerId() != null) {
                parents.add(state.ownerId());
            }
            if (!state.builtin()) {
                externalIds.add(state.botId());
            }
        }
        return new BotSourceAdmission.SourceCapture(chat, "DIRECT", null, false, sender,
                parents.stream().distinct().sorted().toList(),
                externalIds.stream().distinct().sorted().toList(), states);
    }

    private MessageRow source() {
        return new MessageRow(sourceMessage, chat, 10L, sender, "Sender", Message.Type.TEXT,
                "/echo Hi", key, null, Instant.now(), null, null, false, 1L, 1L);
    }

    private static String displayName(UUID senderId) {
        return BotCatalog.all().getFirst().id().equals(senderId)
                ? BotCatalog.all().getFirst().displayName() : "Sender";
    }
}
