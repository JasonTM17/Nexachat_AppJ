package com.nexachat.message;

import com.nexachat.attachment.StorageService;
import com.nexachat.bot.BotCatalog;
import com.nexachat.bot.BotCommands;
import com.nexachat.bot.BotService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.SendMessageRequest;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class BotMessageDispatchTest {
    private final UUID sender = UUID.randomUUID(), chat = UUID.randomUUID(), key = UUID.randomUUID();
    private final MessageRepository messages = mock(MessageRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationMemberRepository members = mock(ConversationMemberRepository.class);
    private final MessageAttachmentRepository attachments = mock(MessageAttachmentRepository.class);
    private final MessageReactionRepository reactions = mock(MessageReactionRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final BotService bots = mock(BotService.class);
    private final MessageService service = new MessageService(messages, attachments, reactions,
        mock(ReactionEventRepository.class), conversations, members, mock(PinnedMessageRepository.class),
        mock(StorageService.class), events, new SyncProperties());
    private final Conversation conversation = mock(Conversation.class);
    private MessageRow source() {
        return new MessageRow(UUID.randomUUID(), chat, 10L, sender, "Sender", Message.Type.TEXT,
            "/echo Hi", key, null, Instant.now(), null, null, false, 1L, 1L);
    }
    private void setup() {
        service.setBotService(bots);
        when(members.existsByConversation_IdAndUser_Id(chat, sender)).thenReturn(true);
        when(conversations.findByIdForUpdate(chat)).thenReturn(Optional.of(conversation));
        when(conversations.incrementChangeVersion(chat)).thenReturn(1);
        when(conversations.findChangeVersion(chat)).thenReturn(1L);
        when(attachments.findByMessage_IdIn(any())).thenReturn(List.of());
        when(reactions.findRowsByMessageIdIn(any())).thenReturn(List.of());
        when(messages.findAdmittedReplyRefsByIdIn(any(), any())).thenReturn(List.of());
    }
    @Test void botCallerCannotUsePublicSend() {
        assertThatThrownBy(() -> service.send(BotCatalog.all().getFirst().id(), chat,
            new SendMessageRequest(key, "TEXT", "/help", null, List.of())))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED));
        verifyNoInteractions(messages, bots, members);
    }
    @Test void replayNeverCallsBotHandler() {
        service.setBotService(bots);
        when(members.existsByConversation_IdAndUser_Id(chat, sender)).thenReturn(true);
        when(conversations.findByIdForUpdate(chat)).thenReturn(Optional.of(conversation));
        when(attachments.findByMessage_IdIn(any())).thenReturn(List.of());
        when(reactions.findRowsByMessageIdIn(any())).thenReturn(List.of());
        when(messages.findAdmittedReplyRefsByIdIn(any(), any())).thenReturn(List.of());
        when(messages.findRowBySenderAndClientMessageId(sender, key)).thenReturn(Optional.of(source()));
        assertThat(service.send(sender, chat, new SendMessageRequest(key, "TEXT", "/echo Hi", null, List.of())).created()).isFalse();
        verifyNoInteractions(bots);
        verify(messages, never()).insertIgnoringDuplicateKey(any(),any(),any(),any(),any(),any(),anyBoolean());
    }
    @Test void sourceThenReplyEventsAreOrderedAndOnlySourceAdvancesHumanRead() {
        setup();
        MessageRow source = source();
        var bot = BotCatalog.all().getFirst();
        when(messages.findRowBySenderAndClientMessageId(sender, key)).thenReturn(Optional.empty(), Optional.of(source));
        when(messages.insertIgnoringDuplicateKey(any(),any(),any(),any(),any(),any(),anyBoolean())).thenReturn(1);
        when(bots.replyFor(conversation, source)).thenReturn(Optional.of(new BotCommands.Reply(bot, "Helper Bot (@helper_bot)\nHi")));
        MessageRow reply = new MessageRow(UUID.randomUUID(),chat,11L,bot.id(),bot.displayName(),Message.Type.TEXT,
            "Helper Bot (@helper_bot)\nHi",UUID.randomUUID(),source.id(),source.createdAt().plusSeconds(1),null,null,false,2L,1L);
        when(messages.findRowBySenderAndClientMessageId(eq(bot.id()),any())).thenReturn(Optional.empty(),Optional.of(reply));
        service.send(sender,chat,new SendMessageRequest(key,"TEXT","/echo Hi",null,List.of()));
        var ordered = inOrder(events);
        ordered.verify(events).publishEvent(argThat((MessageCreatedEvent event) -> event.message().id().equals(source.id())));
        ordered.verify(events).publishEvent(argThat((MessageCreatedEvent event) -> event.message().id().equals(reply.id())));
        verify(members).advanceReadWatermark(chat,sender,10L);
        verify(members,never()).advanceReadWatermark(chat,sender,11L);
        verify(members,never()).advanceReadWatermark(eq(chat),eq(bot.id()),anyLong());
    }
}
