package com.nexachat.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.summary.ConversationAiOptOuts;
import com.nexachat.summary.SummaryConsentRepository;
import com.nexachat.summary.SummaryLanguage;
import com.nexachat.summary.engine.LanguageDetector;
import com.nexachat.summary.engine.StopWords;
import com.nexachat.summary.engine.SummaryMessage;
import com.nexachat.summary.engine.SummaryWindow;
import com.nexachat.summary.llm.CircuitBreaker;
import com.nexachat.summary.llm.LanguageCheck;
import com.nexachat.summary.llm.LlmClient;
import com.nexachat.summary.llm.LlmFallbackProperties;
import com.nexachat.summary.llm.LlmProperties;
import com.nexachat.summary.llm.Redactor;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VietnameseStopWordsTest {

    @Test
    void accentedVietnameseContentWordsAreNotFoldedIntoStopwords() {
        List<String> viContent = List.of("số", "ăn", "tổ", "mẹ", "bàn", "tư", "mai", "đá", "tài");
        for (String word : viContent) {
            List<String> terms = RagQuestionTerms.contentTerms(word, SummaryLanguage.VI);
            assertThat(terms)
                    .as("Vietnamese content word '%s' must survive stopword filtering", word)
                    .isNotEmpty();
        }
        assertThat(StopWords.contains("của", "cua", com.nexachat.summary.engine.SummaryLanguage.VI)).isTrue();
        assertThat(StopWords.contains("số", "so", com.nexachat.summary.engine.SummaryLanguage.VI)).isFalse();
        assertThat(StopWords.contains("ăn", "an", com.nexachat.summary.engine.SummaryLanguage.VI)).isFalse();
    }

    @Test
    void englishModeDoesNotApplyVietnameseStopwordsToEnglishContentWords() {
        for (String enWord : List.of("ban", "rat", "den", "hay")) {
            assertThat(RagQuestionTerms.contentTerms(enWord, SummaryLanguage.EN))
                    .as("English word '%s' must not be dropped as a Vietnamese stopword", enWord)
                    .containsExactly(enWord);
        }
    }

    @Test
    void unaccentedVietnameseAndLocaleHintAreDetectedAccurately() {
        var window = new SummaryWindow(List.of(
                new SummaryMessage("m1", 1, "u1", "An", "Mai an gi o room A302?")));
        assertThat(LanguageDetector.detect(window))
                .isEqualTo(com.nexachat.summary.engine.SummaryLanguage.VI);

        var neutral = new SummaryWindow(List.of(
                new SummaryMessage("m2", 1, "u1", "An", "Project Alpha status")));
        assertThat(LanguageDetector.detect(neutral, Locale.forLanguageTag("vi-VN")))
                .isEqualTo(com.nexachat.summary.engine.SummaryLanguage.VI);
    }

    @Test
    void shortNumericAndCodeAnswersPassLanguageCheckAndNeverTripBreakerOnMismatch() throws Exception {
        assertThat(LanguageCheck.matches("14:30", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Room A302", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Alice", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("v2.4.1", SummaryLanguage.EN)).isTrue();
        assertThat(LanguageCheck.matches("   ", SummaryLanguage.VI)).isFalse();

        try (FakeOpenAiServer server = new FakeOpenAiServer()) {
            server.handle((exchange, body, auth) -> FakeOpenAiServer.respond(
                    exchange, 200, FakeOpenAiServer.jsonResponse(
                            "{\"answer\":\"The team will review the final budget tomorrow morning.\",\"citations\":[1]}")));

            LlmProperties llmProps = new LlmProperties();
            llmProps.setEnabled(true);
            llmProps.setBaseUrl(server.baseUrl());
            llmProps.setApiKey("test-key");
            llmProps.setModel("gpt-test");
            llmProps.setTimeoutMs(5_000);
            LlmFallbackProperties fallbackProps = new LlmFallbackProperties();
            CircuitBreaker breaker = new CircuitBreaker(Clock.systemUTC());
            SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
            when(consent.isConsented(any())).thenReturn(true);

            LlmClient client = new LlmClient(llmProps, fallbackProps, new ObjectMapper());
            try {
                RagLlmAnswerService service = new RagLlmAnswerService(
                        client,
                        new RagPromptBuilder(new ObjectMapper(), new Redactor()),
                        new RagOutputValidator(new ObjectMapper()),
                        breaker, consent, new RagStats(),
                        ConversationAiOptOuts.none(), new RagProperties());

                UUID msgId = UUID.randomUUID();
                RagMessage msg = RagTestSupport.message(UUID.randomUUID(), msgId, 1, UUID.randomUUID(),
                        "An", "Nhóm sẽ duyệt ngân sách vào sáng mai.");
                RagContextItem item = new RagContextItem(1, List.of(msgId), 1, "U1", msg.content());

                for (int i = 0; i < 6; i++) {
                    RagLlmOutcome outcome = service.answerDetailed(
                            UUID.randomUUID(), msg.conversationId(),
                            "Khi nào duyệt ngân sách?", SummaryLanguage.VI,
                            List.of(item), Map.of(msgId, msg), List.of());
                    assertThat(outcome.status()).isNotEqualTo(RagLlmOutcome.Status.ANSWER);
                }

                assertThat(breaker.allowRequest())
                        .as("Language mismatch on valid JSON must not trip CircuitBreaker")
                        .isTrue();
            } finally {
                client.close();
            }
        }
    }

    @Test
    void primaryFailureStillCountsWhenFallbackReturnsLanguageMismatch() throws Exception {
        try (FakeOpenAiServer primary = new FakeOpenAiServer();
             FakeOpenAiServer fallback = new FakeOpenAiServer()) {
            primary.handle((exchange, body, auth) -> FakeOpenAiServer.respond(exchange, 500, "down"));
            fallback.handle((exchange, body, auth) -> FakeOpenAiServer.respond(
                    exchange, 200, FakeOpenAiServer.jsonResponse(
                            "{\"answer\":\"Tomorrow morning we deploy everything.\",\"citations\":[1]}")));

            LlmProperties llmProps = new LlmProperties();
            llmProps.setEnabled(true);
            llmProps.setBaseUrl(primary.baseUrl());
            llmProps.setApiKey("primary-key");
            llmProps.setModel("gpt-test");
            llmProps.setTimeoutMs(5_000);
            LlmFallbackProperties fallbackProps = new LlmFallbackProperties();
            fallbackProps.setEnabled(true);
            fallbackProps.setBaseUrl(fallback.baseUrl());
            fallbackProps.setApiKey("fallback-key");
            fallbackProps.setModel("fallback-test");
            fallbackProps.setTimeoutMs(5_000);

            CircuitBreaker breaker = new CircuitBreaker(Clock.systemUTC());
            SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
            when(consent.isConsented(any())).thenReturn(true);

            LlmClient client = new LlmClient(llmProps, fallbackProps, new ObjectMapper());
            try {
                RagLlmAnswerService service = new RagLlmAnswerService(
                        client,
                        new RagPromptBuilder(new ObjectMapper(), new Redactor()),
                        new RagOutputValidator(new ObjectMapper()),
                        breaker, consent, new RagStats(),
                        ConversationAiOptOuts.none(), new RagProperties());

                UUID msgId = UUID.randomUUID();
                RagMessage msg = RagTestSupport.message(UUID.randomUUID(), msgId, 1, UUID.randomUUID(),
                        "An", "Nhóm sẽ duyệt ngân sách vào sáng mai.");
                RagContextItem item = new RagContextItem(1, List.of(msgId), 1, "U1", msg.content());

                for (int i = 0; i < 5; i++) {
                    service.answerDetailed(
                            UUID.randomUUID(), msg.conversationId(),
                            "Khi nào duyệt ngân sách?", SummaryLanguage.VI,
                            List.of(item), Map.of(msgId, msg), List.of());
                }
                assertThat(breaker.allowRequest())
                        .as("5 primary 500 failures must open CircuitBreaker even if fallback mismatches language")
                        .isFalse();
            } finally {
                client.close();
            }
        }
    }
}
