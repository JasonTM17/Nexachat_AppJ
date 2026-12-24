package com.nexachat.rag;

import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.summary.repository.SummaryConsentRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.listener.MessageCreatedAskCacheListener;
import com.nexachat.rag.model.VerifiedAskPriorTurn;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
public class AskHistoryWatermarkTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

    @Test
    public void appendOnlyMessagesKeepHistoryReceiptValidWhileMutationsInvalidateIt() {
        UUID userId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        Instant admittedFrom = NOW.minusSeconds(300);

        AskHistoryReceiptCodec codec = new AskHistoryReceiptCodec(
                new JwtProperties("watermark-secret-material-".repeat(2), 900, 30));
        ConversationRepository conversations = mock(ConversationRepository.class);
        ConversationMemberRepository members = mock(ConversationMemberRepository.class);
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        RagQuestionCache questionCache = mock(RagQuestionCache.class);
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        RateLimitService rateLimiter = new RateLimitService();

        var p5Enabled = new HardeningP5Properties();
        p5Enabled.setReceiptWatermark(true);

        AskHistoryService watermarkService = null;
        AskHistoryService service = null;
        // Direct construction with ObjectProvider returning enabled p5Properties.
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<HardeningP5Properties> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(p5Enabled);
        AskHistoryService history = new AskHistoryService(
                codec, conversations, members, consent, questionCache, retrieval,
                rateLimiter, Clock.fixed(NOW, ZoneOffset.UTC), provider);

        var initialContext = new RagQuestionCache.ContextSnapshot(5L, null, 2L);
        var consentSnapshot = new SummaryConsentRepository.ConsentSnapshot(true, 4L);
        var initialScope = new AskHistoryReceiptCodec.Scope(
                userId, conversationId, admittedFrom, initialContext, consentSnapshot);

        String receipt = history.issue(initialScope, AskHistoryService.VerifiedHistory.NONE, null,
                "Họp lúc nào?", "Thứ 5 lúc 3h.");
        assertThat(receipt).isNotBlank();

        // Simulate 10 "ok" appends advancing ai_context_seq (5 -> 15) with epoch untouched (2 -> 2).
        var appendedContext = new RagQuestionCache.ContextSnapshot(15L, null, 2L);
        var appendedScope = new AskHistoryReceiptCodec.Scope(
                userId, conversationId, admittedFrom, appendedContext, consentSnapshot);
        assertThat(history.verifyTurns(appendedScope,
                List.of(new VerifiedAskPriorTurn("Họp lúc nào?", "Thứ 5 lúc 3h.", receipt))).valid())
                .isTrue();

        Conversation conversation = mock(Conversation.class);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(members.findJoinedAt(conversationId, userId)).thenReturn(Optional.of(admittedFrom));
        when(consent.lockForResponse(userId)).thenReturn(consentSnapshot);
        when(questionCache.contextSnapshot(conversationId)).thenReturn(appendedContext);
        when(questionCache.lockContextForResponse(conversationId, appendedContext)).thenReturn(true);
        when(questionCache.contextUnchanged(conversationId, appendedContext)).thenReturn(true);

        assertThat(history.validate(userId, conversationId, List.of(receipt))
                .stream().map(AskHistoryService.ValidationResult::valid)).containsExactly(true);

        // Simulate recall/edit bumping ai_context_version (epoch 2 -> 3): receipt must fail closed.
        var mutatedContext = new RagQuestionCache.ContextSnapshot(16L, null, 3L);
        var mutatedScope = new AskHistoryReceiptCodec.Scope(
                userId, conversationId, admittedFrom, mutatedContext, consentSnapshot);
        assertThat(history.verifyTurns(mutatedScope,
                List.of(new VerifiedAskPriorTurn("Họp lúc nào?", "Thứ 5 lúc 3h.", receipt))).valid())
                .isFalse();
        when(questionCache.contextSnapshot(conversationId)).thenReturn(mutatedContext);
        when(questionCache.lockContextForResponse(conversationId, mutatedContext)).thenReturn(true);
        when(questionCache.contextUnchanged(conversationId, mutatedContext)).thenReturn(true);
        var mutated = history.validate(userId, conversationId, List.of(receipt));
        assertThat(mutated.stream().map(AskHistoryService.ValidationResult::valid)).containsExactly(false);
        assertThat(mutated.get(0).reason()).isEqualTo(AskHistoryService.ValidationReason.STALE);
    }

    @Test
    public void createdListenerSkipsAdvisoryLockCacheDeleteOnlyWhenWatermarkEnabled() {
        RagQuestionCache cache = mock(RagQuestionCache.class);
        UUID conversationId = UUID.randomUUID();
        MessageResponse msgResponse = mock(MessageResponse.class);
        when(msgResponse.type()).thenReturn("TEXT");
        MessageCreatedEvent textEvent = new MessageCreatedEvent(conversationId, msgResponse);

        HardeningP5Properties enabled = new HardeningP5Properties();
        enabled.setReceiptWatermark(true);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<HardeningP5Properties> enabledProvider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(enabledProvider.getIfAvailable(any())).thenReturn(enabled);
        new MessageCreatedAskCacheListener(cache, enabledProvider).onMessageCreated(textEvent);
        verify(cache, never()).deleteAllForConversation(any());

        HardeningP5Properties disabled = new HardeningP5Properties();
        disabled.setReceiptWatermark(false);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<HardeningP5Properties> disabledProvider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(disabledProvider.getIfAvailable(any())).thenReturn(disabled);
        new MessageCreatedAskCacheListener(cache, disabledProvider).onMessageCreated(textEvent);
        verify(cache).deleteAllForConversation(conversationId);
    }
}
