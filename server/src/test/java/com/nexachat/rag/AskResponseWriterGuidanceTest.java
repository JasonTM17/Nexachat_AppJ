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
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskExecution;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.service.AskResponseWriter;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.RagStats;
public class AskResponseWriterGuidanceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void consentSuppressedResponseCarriesLocalizedVietnameseGuidance() throws Exception {
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.lockForResponse(any())).thenReturn(new ConsentSnapshot(false, 2));
        AskResponseWriter writer = writer(consent, mock(RagQuestionCache.class));
        AskResponse previous = new AskResponse("old answer", List.of(), AskMode.LLM, false,
                new AskResponse.Usage(1, 10, false));

        AskExecution execution = new AskExecution(new ConsentSnapshot(true, 1), previous,
                null, null, null, null, SummaryLanguage.VI);
        MockHttpServletResponse response = new MockHttpServletResponse();
        writer.write(UUID.randomUUID(), execution, response);

        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(body.path("notFoundReason").asText()).isEqualTo("CONSENT_REQUIRED");
        assertThat(body.path("clarificationHint").asText()).isNotBlank().contains("Cần bật đồng ý");
        assertThat(body.path("suggestedQuestions").size()).isBetween(1, 3);
        assertThat(body.path("suggestedQuestions").get(0).asText())
                .isEqualTo("Tóm tắt nội dung chính của cuộc trò chuyện");
    }

    @Test
    public void contextSuppressedResponseCarriesLocalizedEnglishGuidance() throws Exception {
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.lockForResponse(any())).thenReturn(new ConsentSnapshot(true, 1));
        RagQuestionCache cache = mock(RagQuestionCache.class);
        when(cache.lockContextForResponse(any(), any())).thenReturn(false);
        AskResponseWriter writer = writer(consent, cache);
        AskResponse previous = new AskResponse("old answer", List.of(), AskMode.LLM, false,
                new AskResponse.Usage(1, 10, false));
        UUID conversationId = UUID.randomUUID();

        AskExecution execution = new AskExecution(new ConsentSnapshot(true, 1), previous,
                conversationId, new RagQuestionCache.ContextSnapshot(1, null, 0),
                null, null, SummaryLanguage.EN);
        MockHttpServletResponse response = new MockHttpServletResponse();
        writer.write(UUID.randomUUID(), execution, response);

        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(body.path("notFoundReason").asText()).isEqualTo("CONTEXT_CHANGED");
        assertThat(body.path("clarificationHint").asText()).isNotBlank().contains("conversation changed");
        assertThat(body.path("suggestedQuestions").size()).isBetween(1, 3);
        assertThat(body.path("suggestedQuestions").get(0).asText())
                .isEqualTo("Summarize the main points of this chat");
    }

    private AskResponseWriter writer(SummaryConsentRepository consent, RagQuestionCache cache) {
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        return new AskResponseWriter(mapper, consent, new RagStats(), transactions, cache,
                mock(RagRetrievalService.class), mock(AskHistoryService.class), ConversationAiOptOuts.none());
    }
}
