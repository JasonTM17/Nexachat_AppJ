package com.nexachat.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.repository.SummaryConsentRepository.ConsentSnapshot;
import com.nexachat.summary.model.SummaryLanguage;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskExecution;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.service.AskResponseWriter;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
import com.nexachat.rag.support.RagStats;
/** Fast-path response writer: one combined FOR SHARE scope query and in-memory post-serialization expiry guard. */
public class AskResponseWriterFastPathTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final Instant admittedFrom = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant now = Instant.parse("2026-12-20T10:00:00Z");

    @Test
    public void cacheHitLocksConversationAndMembershipOnceAndSkipsDuplicatePublicationQueries() throws Exception {
        RagQuestionCache cache = mock(RagQuestionCache.class);
        AskHistoryService history = mock(AskHistoryService.class);
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        RagQuestionCache.ContextSnapshot context = new RagQuestionCache.ContextSnapshot(5, null, 2);
        ConsentSnapshot consent = new ConsentSnapshot(true, 4);
        when(cache.lockResponseScope(conversationId, userId, context, admittedFrom)).thenReturn(true);
        when(history.dependenciesCurrent(any(), any())).thenReturn(true);
        when(history.admittedFromUnchanged(any())).thenReturn(true);
        AskResponseWriter writer = writer(cache, history, retrieval, consent);

        AskExecution execution = execution(context, consent, AskHistoryService.VerifiedHistory.NONE,
                new AskResponse("cached answer", List.of(), AskMode.CACHE, false,
                        new AskResponse.Usage(0, 0, true)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        writer.write(userId, execution, response);

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("mode").asText()).isEqualTo("CACHE");
        assertThat(body.path("answer").asText()).isEqualTo("cached answer");
        verify(cache).lockResponseScope(conversationId, userId, context, admittedFrom);
        verify(cache, never()).lockContextForResponse(any(), any());
        verify(cache, never()).contextUnchanged(any(), any());
        verify(history, never()).admittedFromUnchanged(any());
        verify(history, times(2)).dependenciesCurrent(any(), any());
    }

    @Test
    public void expiryCrossingDuringSerializationStillSuppressesTheCachedPayload() throws Exception {
        RagQuestionCache cache = mock(RagQuestionCache.class);
        AskHistoryService history = mock(AskHistoryService.class);
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        RagQuestionCache.ContextSnapshot expired = new RagQuestionCache.ContextSnapshot(
                5, now.minusSeconds(1), 2);
        ConsentSnapshot consent = new ConsentSnapshot(true, 4);
        when(cache.lockResponseScope(conversationId, userId, expired, admittedFrom)).thenReturn(true);
        when(history.dependenciesCurrent(any(), any())).thenReturn(true);
        AskResponseWriter writer = writer(cache, history, retrieval, consent);

        AskExecution execution = execution(expired, consent, AskHistoryService.VerifiedHistory.NONE,
                new AskResponse("must not leak", List.of(), AskMode.CACHE, false,
                        new AskResponse.Usage(0, 0, true)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        writer.write(userId, execution, response);

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(body.path("notFoundReason").asText()).isEqualTo("CONTEXT_CHANGED");
        assertThat(response.getContentAsString()).doesNotContain("must not leak");
    }

    @Test
    public void verifiedFollowUpHistoryKeepsTheContextLockAndAdmissionRecheck() throws Exception {
        RagQuestionCache cache = mock(RagQuestionCache.class);
        AskHistoryService history = mock(AskHistoryService.class);
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        RagQuestionCache.ContextSnapshot context = new RagQuestionCache.ContextSnapshot(5, null, 2);
        ConsentSnapshot consent = new ConsentSnapshot(true, 4);
        when(cache.lockContextForResponse(conversationId, context)).thenReturn(true);
        when(history.dependenciesCurrent(any(), any())).thenReturn(true);
        when(history.admittedFromUnchanged(any())).thenReturn(true);
        when(history.issue(any(), any(), any(), any(), any())).thenReturn("receipt");
        AskResponseWriter writer = writer(cache, history, retrieval, consent);

        var scope = new AskHistoryReceiptCodec.Scope(userId, conversationId, admittedFrom, context, consent);
        var receipt = new AskHistoryReceiptCodec.Receipt(
                scope, List.of(), now.plusSeconds(60), "00");
        var verified = new AskHistoryService.VerifiedHistory(
                List.of(new AskPriorTurn("prior?", "prior answer")), List.of(receipt), true);
        var citation = new RagCitation(UUID.randomUUID(), 1, "follow-up source");
        AskExecution execution = execution(context, consent, verified,
                new AskResponse("follow-up answer", List.of(citation), AskMode.LLM, false,
                        new AskResponse.Usage(1, 50, false)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        writer.write(userId, execution, response);

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("mode").asText()).isEqualTo("LLM");
        assertThat(body.path("historyReceipt").asText()).isEqualTo("receipt");
        verify(cache).lockContextForResponse(conversationId, context);
        verify(cache, never()).lockResponseScope(any(), any(), any(), any());
        verify(history, times(2)).admittedFromUnchanged(any());
    }

    private AskExecution execution(
            RagQuestionCache.ContextSnapshot context,
            ConsentSnapshot consent,
            AskHistoryService.VerifiedHistory history,
            AskResponse response) {
        var scope = new AskHistoryReceiptCodec.Scope(userId, conversationId, admittedFrom, context, consent);
        return new AskExecution(consent, response, conversationId, context, null,
                new AskExecution.Publication(scope, "question", history), SummaryLanguage.EN);
    }

    private AskResponseWriter writer(
            RagQuestionCache cache,
            AskHistoryService history,
            RagRetrievalService retrieval,
            ConsentSnapshot lockedConsent) {
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.lockForResponse(any())).thenReturn(lockedConsent);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        return new AskResponseWriter(mapper, consent, new RagStats(), transactions, cache,
                retrieval, history, ConversationAiOptOuts.none(), Clock.fixed(now, ZoneOffset.UTC));
    }
}
