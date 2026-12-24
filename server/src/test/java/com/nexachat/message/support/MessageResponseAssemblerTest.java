package com.nexachat.message.support;

import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.ReactionRow;
import com.nexachat.message.dto.ReactionView;
import com.nexachat.message.dto.ReplyRefRow;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.message.entity.Message;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
public class MessageResponseAssemblerTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final MessageRepository messages = mock(MessageRepository.class);
    private final MessageAttachmentRepository attachments = mock(MessageAttachmentRepository.class);
    private final MessageReactionRepository reactions = mock(MessageReactionRepository.class);
    private final MessageResponseAssembler assembler = new MessageResponseAssembler(
            messages, attachments, reactions, null, null, Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID viewer = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final MessageRow row = new MessageRow(UUID.randomUUID(), UUID.randomUUID(), 2L, author,
            "Sender", Message.Type.TEXT, "Reply", UUID.randomUUID(), target, NOW, null, null);

    @Test
    public void pageCannotLeakQuoteOrIdWhenViewerWasNotAdmitted() {
        var result = assembler.forPage(List.of(row), viewer).get(0);
        assertThat(result.replyTo()).isNull();
        assertThat(result.replyToId()).isNull();
        verify(messages).findAdmittedReplyRefsByIdIn(viewer, List.of(target));
        verify(messages, never()).findReplyRefsByIdIn(List.of(target));
    }

    @Test
    public void onlyBroadcastUsesSharedRefsAndReactionsRemainViewerSpecific() {
        var ref = new ReplyRefRow(target, author, "Sender", Message.Type.TEXT,
                "Quote", null, NOW.minusSeconds(10), null, null);
        when(messages.findReplyRefsByIdIn(List.of(target))).thenReturn(List.of(ref));
        when(reactions.findRowsByMessageIdIn(List.of(row.id()))).thenReturn(List.of(
                new ReactionRow(row.id(), viewer, "x")));
        var broadcast = assembler.forBroadcast(row);
        assertThat(broadcast.replyTo().content()).isEqualTo("Quote");
        assertThat(broadcast.reactions()).containsExactly(new ReactionView("x", 1, false));

        var personal = assembler.forViewer(row, viewer);
        assertThat(personal.replyTo()).isNull();
        assertThat(personal.reactions()).containsExactly(new ReactionView("x", 1, true));
        verify(messages).findAdmittedReplyRefsByIdIn(viewer, List.of(target));
    }

    @Test
    public void hidesExpiredAndEncryptedQuoteContentEvenForAdmittedViewer() {
        var expired = new ReplyRefRow(target, author, "Sender", Message.Type.TEXT,
                "Expired", null, NOW.minusSeconds(10), null, NOW);
        var encrypted = new ReplyRefRow(target, author, "Sender", Message.Type.TEXT,
                "Ciphertext", null, NOW.minusSeconds(10), "E2EE", null);
        when(messages.findAdmittedReplyRefsByIdIn(viewer, List.of(target)))
                .thenReturn(List.of(expired)).thenReturn(List.of(encrypted));
        var first = assembler.forViewer(row, viewer).replyTo();
        assertThat(first.deleted()).isTrue();
        assertThat(first.content()).isNull();
        var second = assembler.forViewer(row, viewer).replyTo();
        assertThat(second.encrypted()).isTrue();
        assertThat(second.content()).isNull();
    }

    @Test
    public void emptyPageDoesNotQueryStorage() {
        assertThat(assembler.forPage(List.of(), viewer)).isEmpty();
        verifyNoInteractions(messages, attachments, reactions);
    }
}
