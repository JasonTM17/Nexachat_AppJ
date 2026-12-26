package com.nexachat.message.support;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.message.dto.MessageE2eeRow;
import com.nexachat.message.dto.MessageMentionResponse;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.MessageSidecarSnapshot;
import com.nexachat.message.dto.MessageSidecarSnapshot.AttachmentRow;
import com.nexachat.message.dto.ReactionRow;
import com.nexachat.message.dto.ReactionView;
import com.nexachat.message.dto.ReplyRefRow;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.message.entity.Message;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.MessageSidecarRepository;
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

    @Test
    public void pageSnapshotHydratesSidecarsInOneCallAndSuppressesDeletedRows() {
        UUID liveId = UUID.randomUUID();
        UUID deletedId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        MessageRow live = new MessageRow(liveId, conversationId, 3L, author, "Sender",
                Message.Type.TEXT, "live", UUID.randomUUID(), null, NOW, null, null);
        MessageRow deleted = new MessageRow(deletedId, conversationId, 4L, author, "Sender",
                Message.Type.TEXT, "gone", UUID.randomUUID(), null, NOW, null, NOW);
        UUID deviceId = UUID.randomUUID();
        String envelopes = "[{\"deviceId\":\"" + deviceId + "\",\"wrappedKey\":\"wrapped-key\"}]";
        StorageService storage = mock(StorageService.class);
        when(storage.resolveUrl("attachments/x")).thenReturn("/api/v1/files/attachments/x");
        MessageSidecarRepository sidecars = mock(MessageSidecarRepository.class);
        when(sidecars.load(List.of(liveId, deletedId))).thenReturn(new MessageSidecarSnapshot(
                Map.of(
                        liveId, List.of(new AttachmentRow(liveId, UUID.randomUUID(), "attachments/x",
                                "x.pdf", "application/pdf", 42L, 10, 20, null, "hash")),
                        deletedId, List.of(new AttachmentRow(deletedId, UUID.randomUUID(), "attachments/x",
                                "x.pdf", "application/pdf", 42L, null, null, null, null))),
                List.of(new ReactionRow(liveId, viewer, "x"), new ReactionRow(liveId, author, "x"),
                        new ReactionRow(deletedId, viewer, "x")),
                Map.of(liveId, List.of(new MessageMentionResponse(viewer, 0, 2)),
                        deletedId, List.of(new MessageMentionResponse(viewer, 0, 2))),
                Map.of(liveId, new MessageE2eeRow(liveId, "E2EE_V1", envelopes),
                        deletedId, new MessageE2eeRow(deletedId, "E2EE_V1", "[]"))));
        MessageResponseAssembler wired = new MessageResponseAssembler(
                messages, attachments, reactions, null, storage, Clock.fixed(NOW, ZoneOffset.UTC));
        wired.setSidecarRepository(sidecars);

        List<MessageResponse> page = wired.forPage(List.of(live, deleted), viewer);

        MessageResponse liveResponse = page.get(0);
        assertThat(liveResponse.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.url()).isEqualTo("/api/v1/files/attachments/x");
            assertThat(attachment.originalName()).isEqualTo("x.pdf");
            assertThat(attachment.sizeBytes()).isEqualTo(42L);
            assertThat(attachment.blurHash()).isEqualTo("hash");
        });
        assertThat(liveResponse.reactions()).containsExactly(new ReactionView("x", 2, true));
        assertThat(liveResponse.mentions()).containsExactly(new MessageMentionResponse(viewer, 0, 2));
        assertThat(liveResponse.encryption()).isEqualTo("E2EE_V1");
        assertThat(liveResponse.e2eeEnvelopes()).singleElement()
                .satisfies(envelope -> assertThat(envelope.deviceId()).isEqualTo(deviceId));

        MessageResponse deletedResponse = page.get(1);
        assertThat(deletedResponse.attachments()).isEmpty();
        assertThat(deletedResponse.reactions()).isEmpty();
        assertThat(deletedResponse.mentions()).isEmpty();
        assertThat(deletedResponse.encryption()).isEqualTo("E2EE_V1");
        assertThat(deletedResponse.e2eeEnvelopes()).isNull();

        verify(sidecars).load(List.of(liveId, deletedId));
        verifyNoInteractions(attachments, reactions);
        verify(messages, never()).findE2eeByIdIn(any());
    }

    @Test
    public void writePathResponsesKeepRepositoryHydrationEvenWhenPageSidecarsAreWired() {
        MessageSidecarRepository sidecars = mock(MessageSidecarRepository.class);
        MessageResponseAssembler wired = new MessageResponseAssembler(
                messages, attachments, reactions, null, null, Clock.fixed(NOW, ZoneOffset.UTC));
        wired.setSidecarRepository(sidecars);
        when(attachments.findByMessage_IdIn(List.of(row.id()))).thenReturn(List.of());
        when(reactions.findRowsByMessageIdIn(List.of(row.id()))).thenReturn(List.of());
        when(messages.findReplyRefsByIdIn(List.of(target))).thenReturn(List.of());

        wired.forBroadcast(row);

        verify(attachments).findByMessage_IdIn(List.of(row.id()));
        verify(reactions).findRowsByMessageIdIn(List.of(row.id()));
        verify(messages).findReplyRefsByIdIn(List.of(target));
        verifyNoInteractions(sidecars);
    }
}
