package com.nexachat.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.summary.SummaryConsentRepository;
import com.nexachat.summary.SummaryLanguage;
import com.nexachat.summary.llm.AiTokenBudgetTracker;
import com.nexachat.summary.llm.LlmClient;
import com.nexachat.summary.llm.LlmFallbackProperties;
import com.nexachat.summary.llm.LlmProperties;
import com.nexachat.summary.llm.Redactor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagQueryExpansionServiceTest {

    private FakeOpenAiServer primary;
    private LlmClient client;
    private SummaryConsentRepository consentRepository;
    private RagStats stats;
    private RagQueryExpansionService service;
    private UUID userId;

    @BeforeEach
    void setUp() throws Exception {
        primary = new FakeOpenAiServer();
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("primary-key");
        properties.setModel("primary-model");
        properties.setBaseUrl(primary.baseUrl());
        properties.setTimeoutMs(5_000);
        client = new LlmClient(properties, new LlmFallbackProperties(), new ObjectMapper());
        consentRepository = mock(SummaryConsentRepository.class);
        userId = UUID.randomUUID();
        when(consentRepository.isConsented(userId)).thenReturn(true);
        stats = new RagStats();
        service = new RagQueryExpansionService(
                client, consentRepository, new Redactor(), new ObjectMapper(), new RagProperties(), stats);
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.close();
        }
        if (primary != null) {
            primary.close();
        }
    }

    @Test
    void translatesAndExtractsKeywordsWithTheUntrustedQuestionRedacted() throws Exception {
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse(
                        "{\"translation\":\"Cuộc họp ở phòng nào?\",\"keywords\":[\"phòng họp\",\"cuộc họp\",\"phòng\"]}")));

        Optional<RagQueryExpansion.Expansion> expansion = service.expand(
                userId, "Which room is the meeting? Call +84912345678", SummaryLanguage.EN,
                SummaryLanguage.VI, AskDeadline.start(30_000));

        assertThat(expansion).isPresent();
        assertThat(expansion.get().translation()).isEqualTo("Cuộc họp ở phòng nào?");
        assertThat(expansion.get().keywords()).containsExactly("phòng họp", "cuộc họp", "phòng");
        assertThat(expansion.get().retrievalText("Which room is the meeting?"))
                .startsWith("Cuộc họp ở phòng nào? phòng họp cuộc họp phòng ")
                .endsWith("Which room is the meeting?");
        String sent = primary.requests().getFirst().body();
        assertThat(sent).contains("Vietnamese").doesNotContain("+84912345678");
        assertThat(stats.snapshot().queryExpansionCalls()).isEqualTo(1);
        assertThat(stats.snapshot().queryExpansionFailures()).isZero();
    }

    @Test
    void acceptsFencedJsonAndDropsBlankOrOversizedKeywords() throws Exception {
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("```json\n{\"translation\":\"Ngân sách là bao nhiêu?\","
                        + "\"keywords\":[\"ngân sách\",\"\",\"chi phí\"]}\n```")));

        Optional<RagQueryExpansion.Expansion> expansion = service.expand(
                userId, "What is the budget?", SummaryLanguage.EN, SummaryLanguage.VI,
                AskDeadline.start(30_000));

        assertThat(expansion).isPresent();
        assertThat(expansion.get().keywords()).containsExactly("ngân sách", "chi phí");
    }

    @Test
    void malformedExpansionFailsClosedWithoutThrowing() throws Exception {
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("not json")));

        assertThat(service.expand(userId, "What is the budget?", SummaryLanguage.EN,
                SummaryLanguage.VI, AskDeadline.start(30_000))).isEmpty();
        assertThat(stats.snapshot().queryExpansionCalls()).isZero();
        assertThat(stats.snapshot().queryExpansionFailures()).isEqualTo(1);
    }

    @Test
    void malformedPrimaryResponseGetsOneFallbackAttempt() throws Exception {
        try (FakeOpenAiServer fallback = new FakeOpenAiServer()) {
            LlmProperties primaryProps = new LlmProperties();
            primaryProps.setEnabled(true);
            primaryProps.setApiKey("primary-key");
            primaryProps.setModel("primary-model");
            primaryProps.setBaseUrl(primary.baseUrl());
            primaryProps.setTimeoutMs(5_000);
            LlmFallbackProperties fallbackProps = new LlmFallbackProperties();
            fallbackProps.setEnabled(true);
            fallbackProps.setApiKey("fallback-key");
            fallbackProps.setModel("fallback-model");
            fallbackProps.setBaseUrl(fallback.baseUrl());
            fallbackProps.setTimeoutMs(5_000);
            LlmClient clientWithFallback = new LlmClient(primaryProps, fallbackProps, new ObjectMapper());
            try {
                RagStats fallbackStats = new RagStats();
                RagQueryExpansionService withFallback = new RagQueryExpansionService(
                        clientWithFallback, consentRepository, new Redactor(), new ObjectMapper(),
                        new RagProperties(), fallbackStats);
                primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse("not json")));
                fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse(
                                "{\"translation\":\"Ngân sách là bao nhiêu?\",\"keywords\":[\"ngân sách\"]}")));

                Optional<RagQueryExpansion.Expansion> expansion = withFallback.expand(
                        userId, "What is the budget?", SummaryLanguage.EN, SummaryLanguage.VI,
                        AskDeadline.start(30_000));

                assertThat(expansion).isPresent();
                assertThat(primary.requestCount()).isEqualTo(1);
                assertThat(fallback.requestCount()).isEqualTo(1);
                assertThat(fallbackStats.snapshot().queryExpansionCalls()).isEqualTo(1);
            } finally {
                clientWithFallback.close();
            }
        }
    }

    @Test
    void fallbackServesExpansionWhenPrimaryIsUnusable() throws Exception {
        try (FakeOpenAiServer fallback = new FakeOpenAiServer()) {
            LlmProperties primaryProps = new LlmProperties();
            primaryProps.setEnabled(false);
            LlmFallbackProperties fallbackProps = new LlmFallbackProperties();
            fallbackProps.setEnabled(true);
            fallbackProps.setApiKey("fallback-key");
            fallbackProps.setModel("fallback-model");
            fallbackProps.setBaseUrl(fallback.baseUrl());
            fallbackProps.setTimeoutMs(5_000);
            LlmClient fallbackOnly = new LlmClient(primaryProps, fallbackProps, new ObjectMapper());
            try {
                RagStats fallbackStats = new RagStats();
                RagQueryExpansionService fallbackService = new RagQueryExpansionService(
                        fallbackOnly, consentRepository, new Redactor(), new ObjectMapper(),
                        new RagProperties(), fallbackStats);
                fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse(
                                "{\"translation\":\"Ngân sách là bao nhiêu?\",\"keywords\":[\"ngân sách\"]}")));

                Optional<RagQueryExpansion.Expansion> expansion = fallbackService.expand(
                        userId, "What is the budget?", SummaryLanguage.EN, SummaryLanguage.VI,
                        AskDeadline.start(30_000));

                assertThat(expansion).isPresent();
                assertThat(fallback.requestCount()).isEqualTo(1);
                assertThat(primary.requestCount()).isZero();
                assertThat(fallbackStats.snapshot().queryExpansionCalls()).isEqualTo(1);
            } finally {
                fallbackOnly.close();
            }
        }
    }

    @Test
    void countsBilledTokensEvenWhenExpansionIsMalformed() throws Exception {
        AiTokenBudgetTracker budget = mock(AiTokenBudgetTracker.class);
        RagQueryExpansionService tracked = new RagQueryExpansionService(
                client, consentRepository, new Redactor(), new ObjectMapper(), new RagProperties(), stats,
                null, budget);
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200, """
                {"choices":[{"message":{"content":"not json"}}],
                 "usage":{"prompt_tokens":34,"completion_tokens":7}}
                """));

        assertThat(tracked.expand(userId, "Which room?", SummaryLanguage.EN,
                SummaryLanguage.VI, AskDeadline.start(30_000))).isEmpty();
        verify(budget).recordUsage(userId, 34, 7);
        assertThat(stats.snapshot().queryExpansionFailures()).isEqualTo(1);
    }

    @Test
    void preservesTheOriginalQuestionWhenTheExpansionFillsTheLimit() {
        String question = "Which room is reserved for the team?";
        var expansion = new RagQueryExpansion.Expansion("x".repeat(400),
                java.util.Collections.nCopies(8, "y".repeat(80)));
        assertThat(expansion.retrievalText(question)).hasSizeLessThanOrEqualTo(800).endsWith(question);
        String rewritten = question + " " + "x".repeat(798 - question.length()) + "😀tail";
        assertThat(expansion.retrievalText(rewritten)).isEqualTo(rewritten.substring(0, 799));
    }

    @Test
    void providerFailureFailsClosedWithoutThrowing() throws Exception {
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "down"));

        assertThat(service.expand(userId, "What is the budget?", SummaryLanguage.EN,
                SummaryLanguage.VI, AskDeadline.start(30_000))).isEmpty();
        assertThat(stats.snapshot().queryExpansionFailures()).isEqualTo(1);
    }

    @Test
    void doesNotCallTheProviderWithoutConsent() {
        when(consentRepository.isConsented(userId)).thenReturn(false);

        assertThat(service.expand(userId, "What is the budget?", SummaryLanguage.EN,
                SummaryLanguage.VI, AskDeadline.start(30_000))).isEmpty();
        assertThat(primary.requestCount()).isZero();
        assertThat(stats.snapshot().queryExpansionFailures()).isZero();
    }

    @Test
    void respectsTheDisabledSwitch() {
        RagProperties properties = new RagProperties();
        properties.setQueryExpansionEnabled(false);
        RagQueryExpansionService disabled = new RagQueryExpansionService(
                client, consentRepository, new Redactor(), new ObjectMapper(), properties, stats);

        assertThat(disabled.expand(userId, "What is the budget?", SummaryLanguage.EN,
                SummaryLanguage.VI, AskDeadline.start(30_000))).isEmpty();
        assertThat(primary.requestCount()).isZero();
    }
}
