package com.nexachat.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.model.RagLlmOutcome;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RagPrompt;
import com.nexachat.rag.support.AskDeadline;
import com.nexachat.rag.support.RagOutputValidator;
import com.nexachat.rag.support.RagPromptBuilder;
import com.nexachat.rag.support.RagStats;
public class RagLlmAnswerServiceFallbackTest {

    private FakeOpenAiServer primary;
    private FakeOpenAiServer fallback;
    private LlmProperties properties;
    private LlmFallbackProperties fallbackProperties;
    private LlmClient client;
    private RagLlmAnswerService service;
    private RagStats stats;
    private CircuitBreaker circuitBreaker;
    private UUID userId;
    private UUID messageId;
    private UUID conversationId;
    private UUID senderId;

    @AfterEach
    public void closeResources() {
        if (client != null) {
            client.close();
        }
        if (primary != null) {
            primary.close();
        }
        if (fallback != null) {
            fallback.close();
        }
    }

    @Test
    public void primaryFailureFallsBackAndLabelsTheAnswer() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "primary down"));
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNotNull();
        assertThat(answer.answer()).contains("March 14");
        assertThat(answer.citationIds()).contains(messageId);
        assertThat(answer.provider()).isEqualTo("fallback");
        assertThat(fallback.requestCount()).isPositive();
    }

    @Test
    public void primaryInvalidJsonFallsBackToFallbackProviderAndReturnsValidatedAnswer() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("not json at all")));
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNotNull();
        assertThat(answer.provider()).isEqualTo("fallback");
        assertThat(answer.citationIds()).contains(messageId);
        assertThat(fallback.requestCount()).isEqualTo(1);
    }

    @Test
    public void primaryLanguageMismatchRetriesWithALanguageReminderBeforeFallback() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse(body.contains("REMINDER:")
                        ? "{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}"
                        : "{\"answer\":\"Cuộc di chuyển được lên lịch vào ngày 14 tháng 3.\",\"citations\":[1]}")));
        fallback.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 400, "location not supported"));

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertThat(outcome.status()).isEqualTo(RagLlmOutcome.Status.ANSWER);
        assertThat(outcome.answer().answer()).contains("March 14");
        assertThat(outcome.answer().provider()).isEqualTo("primary");
        assertThat(primary.requestCount()).isEqualTo(2);
        assertThat(primary.requests().get(1).body()).contains("REMINDER:", "English");
        assertThat(fallback.requestCount()).isZero();
        assertThat(stats.snapshot().llmFailures()).isZero();
        assertThat(circuitBreaker.allowRequest()).isTrue();
    }

    @Test
    public void memberNameInQuestionIsRewrittenToThePromptSenderLabel() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse(
                        "{\"answer\":\"U1 said the server migration is scheduled for March 14.\",\"citations\":[1]}")));
        RagMessage message = new RagMessage(messageId, conversationId, 1, senderId, "Minh Khoa",
                "The server migration is scheduled for March 14 at 02:00.", java.time.Instant.EPOCH, null, null);
        List<RagContextItem> context = List.of(
                new RagContextItem(1, List.of(messageId), 1, "U1", message.content()));

        RagLlmOutcome outcome = service.answerDetailed(userId, conversationId,
                "What did Minh Khoa say about the migration?", SummaryLanguage.EN,
                context, Map.of(messageId, message), List.of());

        assertThat(outcome.status()).isEqualTo(RagLlmOutcome.Status.ANSWER);
        assertThat(outcome.answer().answer()).contains("U1 said");
        assertThat(primary.requestCount()).isEqualTo(1);
        assertThat(primary.requests().getFirst().body())
                .contains("What did U1 say about the migration?")
                .doesNotContain("What did Minh Khoa");
        assertThat(fallback.requestCount()).isZero();
    }

    @Test
    public void primarySuccessDoesNotCallTheFallback() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNotNull();
        assertThat(answer.provider()).isEqualTo("primary");
        assertThat(fallback.requestCount()).isZero();
    }

    @Test
    public void namedSpeakerProviderUsesTheVerifiedQuoteContract() throws Exception {
        startServers();
        String quote = "The server migration is scheduled for March 14 at 02:00.";
        primary.handle((exchange, requestBody, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"" + quote + "\",\"citations\":[1]}")));

        RagLlmOutcome outcome = service.answerSpeakerQuote(userId, conversationId, "When is the server migration scheduled?",
                SummaryLanguage.EN, context(), contextMessages(), AskDeadline.start(5_000));

        assertThat(outcome.status()).isEqualTo(RagLlmOutcome.Status.ANSWER);
        assertThat(outcome.answer().answer()).isEqualTo(quote);
        assertThat(outcome.answer().citationIds()).containsExactly(messageId);
        assertThat(primary.requestCount()).isEqualTo(1);
        assertThat(messagesOf(primary.requests().getFirst().body()))
                .contains("verbatim", "U1").doesNotContain("0912 345 678", "\"priorTurns\":");
        assertThat(fallback.requestCount()).isZero();
    }

    @Test
    public void primaryAnsweringGarbageOpensTheBreakerAndCountsFailures() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("not the expected answer json")));

        for (int index = 0; index < 5; index++) {
            RagLlmAnswer answer = answer("When is the migration?");
            assertThat(answer).isNull();
        }

        assertThat(circuitBreaker.allowRequest())
                .as("a responding-but-broken primary must open the breaker")
                .isFalse();
        assertThat(stats.snapshot().llmFailures())
                .as("an unusable primary answer is a provider failure")
                .isEqualTo(5);
    }

    @Test
    public void validPrimaryAbstentionDoesNotCountAsProviderFailure() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":null,\"citations\":[]}")));

        for (int index = 0; index < 5; index++) {
            RagLlmOutcome outcome = detailedAnswer("What unrelated fact was never mentioned?");
            assertThat(outcome.status()).isEqualTo(RagLlmOutcome.Status.ABSTAIN);
            assertThat(outcome.llmAttempted()).isTrue();
            assertThat(outcome.answer()).isNull();
        }

        assertThat(circuitBreaker.allowRequest())
                .as("a valid abstention is healthy provider behavior")
                .isTrue();
        assertThat(stats.snapshot().llmFailures()).isZero();
        assertThat(primary.requestCount()).isEqualTo(5);
    }

    @Test
    public void primaryAuthFailureDoesNotFallBackAndReturnsNull() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 401, "bad key"));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNull();
        assertThat(fallback.requestCount()).isZero();
    }

    @Test
    public void primaryDownWithHealthyLocalTierOpensTheBreakerButKeepsAnsweringLocally() throws Exception {
        startServers();
        FakeOpenAiServer local = new FakeOpenAiServer();
        try {
            fallbackProperties.setEnabled(false);
            properties.setLocalEnabled(true);
            properties.setLocalModel("qwen2.5:3b");
            properties.setLocalBaseUrl(local.baseUrl());
            rebuildService();
            primary.handle((exchange, body, authorization) ->
                    FakeOpenAiServer.respond(exchange, 500, "primary down"));
            local.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                    FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

            for (int index = 0; index < 5; index++) {
                RagLlmAnswer answer = answer("When is the migration?");
                assertThat(answer).isNotNull();
                assertThat(answer.provider()).isNull();
            }

            assertThat(circuitBreaker.allowRequest()).isFalse();

            int primaryCallsBefore = primary.requestCount();
            RagLlmAnswer answer = answer("When is the migration?");

            assertThat(answer).isNotNull();
            assertThat(answer.provider()).isNull();
            assertThat(primary.requestCount()).isEqualTo(primaryCallsBefore);
            assertThat(local.requestCount()).isPositive();
        } finally {
            local.close();
        }
    }

    @Test
    public void openBreakerWithoutFallbackStillUsesTheLocalTier() throws Exception {
        startServers();
        FakeOpenAiServer local = new FakeOpenAiServer();
        try {
            fallbackProperties.setEnabled(false);
            properties.setLocalEnabled(true);
            properties.setLocalModel("qwen2.5:3b");
            properties.setLocalBaseUrl(local.baseUrl());
            rebuildService();
            for (int index = 0; index < 5; index++) {
                circuitBreaker.recordFailure();
            }
            primary.handle((exchange, body, authorization) ->
                    FakeOpenAiServer.respond(exchange, 500, "primary down"));
            local.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                    FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

            RagLlmAnswer answer = answer("When is the migration?");

            assertThat(answer).isNotNull();
            assertThat(answer.provider()).isNull();
            assertThat(primary.requestCount()).isZero();
            assertThat(local.requestCount()).isPositive();
        } finally {
            local.close();
        }
    }

    @Test
    public void openBreakerWithoutFallbackOrLocalReturnsNull() throws Exception {
        startServers();
        fallbackProperties.setEnabled(false);
        rebuildService();
        for (int index = 0; index < 5; index++) {
            circuitBreaker.recordFailure();
        }
        primary.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 500, "primary down"));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNull();
        assertThat(primary.requestCount()).isZero();
    }

    @Test
    public void bothProvidersFailingReturnsNull() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "primary down"));
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 503, "fallback down"));

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertThat(outcome.status()).isEqualTo(RagLlmOutcome.Status.PROVIDER_ERROR);
        assertThat(outcome.llmAttempted()).isTrue();
        assertThat(outcome.answer()).isNull();
        assertThat(fallback.requestCount()).isPositive();
    }

    @Test
    public void disabledFallbackReturnsNull() throws Exception {
        startServers();
        fallbackProperties.setEnabled(false);
        rebuildService();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "primary down"));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNull();
        assertThat(fallback.requestCount()).isZero();
    }

    @Test
    public void openCircuitUsesTheFallbackWithoutCallingThePrimary() throws Exception {
        startServers();
        for (int index = 0; index < 5; index++) {
            circuitBreaker.recordFailure();
        }
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "primary down"));
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNotNull();
        assertThat(answer.provider()).isEqualTo("fallback");
        assertThat(primary.requestCount()).isZero();
        assertThat(fallback.requestCount()).isPositive();
    }

    @Test
    public void secondaryLocalTierAnsweringIsNotLabelledPrimaryOrFallback() throws Exception {
        startServers();
        FakeOpenAiServer local = new FakeOpenAiServer();
        try {
            properties.setLocalEnabled(true);
            properties.setLocalModel("qwen2.5:3b");
            properties.setLocalBaseUrl(local.baseUrl());
            rebuildService();
            primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 401, "bad key"));
            local.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                    FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

            RagLlmAnswer answer = answer("When is the migration?");

            assertThat(answer).isNotNull();
            assertThat(answer.provider()).isNull();
            assertThat(local.requestCount()).isPositive();
        } finally {
            local.close();
        }
    }

    @Test
    public void localTierStillAnswersWhenTheCloudPrimaryIsNotConfigured() throws Exception {
        startServers();
        properties.setEnabled(false);
        properties.setLocalEnabled(true);
        properties.setLocalModel("qwen2.5:3b");
        properties.setLocalBaseUrl(primary.baseUrl());
        rebuildService();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        RagLlmAnswer answer = answer("When is the migration?");

        assertThat(answer).isNotNull();
        assertThat(answer.provider()).isNull();
        assertThat(primary.requestCount()).isPositive();
    }

    @Test
    public void revokedConsentReturnsNullWithoutAnyProviderCall() throws Exception {        startServers();
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenReturn(false);
        service = new RagLlmAnswerService(client, new RagPromptBuilder(new ObjectMapper(), new com.nexachat.summary.llm.support.Redactor()),
                new RagOutputValidator(new ObjectMapper()), circuitBreaker, consentRepository, stats);

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertThat(outcome.status()).isEqualTo(RagLlmOutcome.Status.PROVIDER_ERROR);
        assertThat(outcome.consentRequired()).isTrue();
        assertThat(outcome.llmAttempted()).isFalse();
        assertThat(primary.requestCount()).isZero();
        assertThat(fallback.requestCount()).isZero();
    }

    @Test
    public void fallbackReceivesTheSameRedactedPrompt() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "primary down"));
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        answer("When is the migration? Call 0912 345 678.");

        String primaryBody = primary.requests().get(0).body();
        String fallbackBody = fallback.requests().get(0).body();
        assertThat(primaryBody).doesNotContain("0912 345 678");
        assertThat(fallbackBody).doesNotContain("0912 345 678");
        assertThat(primaryBody).contains("[REDACTED_PHONE]");
        assertThat(fallbackBody).contains("[REDACTED_PHONE]");
        assertThat(messagesOf(primaryBody)).isEqualTo(messagesOf(fallbackBody));
    }

    @ParameterizedTest(name = "revoke caller consent: {0} (otherwise disable author sharing)")
    @ValueSource(booleans = {true, false})
    public void stopsRetryAndOtherTiersAfterPermissionChanges(boolean revokeConsent) throws Exception {
        startServers();
        AtomicBoolean allowed = new AtomicBoolean(true);
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenAnswer(ignored -> !revokeConsent || allowed.get());
        ConversationAiOptOuts optOuts = mock(ConversationAiOptOuts.class);
        when(optOuts.optedOutUserIds(conversationId))
                .thenAnswer(ignored -> revokeConsent || allowed.get() ? Set.of() : Set.of(senderId));
        service = new RagLlmAnswerService(client, new RagPromptBuilder(new ObjectMapper(), new com.nexachat.summary.llm.support.Redactor()),
                new RagOutputValidator(new ObjectMapper()), circuitBreaker, consentRepository, stats, optOuts);
        putPrimaryOneFailureFromOpening();
        primary.handle((exchange, body, authorization) -> {
            allowed.set(false);
            FakeOpenAiServer.respond(exchange, 500, "provider fixture unavailable");
        });
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is on March 14.\",\"citations\":[1]}")));

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertSoftly(softly -> {
            softly.assertThat(primary.requestCount()).as("initial request only").isEqualTo(1);
            softly.assertThat(fallback.requestCount()).as("no external fallback").isZero();
            softly.assertThat(outcome.answer()).isNull();
            softly.assertThat(outcome.llmAttempted()).isTrue();
            softly.assertThat(outcome.consentRequired()).isEqualTo(revokeConsent);
            softly.assertThat(outcome.contextSuppressed()).isEqualTo(!revokeConsent);
            softly.assertThat(stats.snapshot().llmFailures()).as("policy block is not provider failure").isZero();
            softly.assertThat(circuitBreaker.allowRequest()).isTrue();
        });
    }

    @Test
    public void rechecksConsentAfterPromptConstructionAndBeforeFirstSend() throws Exception {
        startServers();
        AtomicBoolean allowed = new AtomicBoolean(true);
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenAnswer(ignored -> allowed.get());
        ObjectMapper mapper = new ObjectMapper();
        RagPromptBuilder realBuilder = new RagPromptBuilder(mapper, new com.nexachat.summary.llm.support.Redactor());
        RagPromptBuilder promptBuilder = mock(RagPromptBuilder.class);
        when(promptBuilder.build(anyString(), any(SummaryLanguage.class), anyList(), anyList(), anyMap()))
                .thenAnswer(invocation -> {
                    RagPrompt prompt = realBuilder.build(invocation.getArgument(0), invocation.getArgument(1),
                            invocation.getArgument(2), invocation.getArgument(3), invocation.getArgument(4));
                    allowed.set(false);
                    return prompt;
                });
        service = new RagLlmAnswerService(client, promptBuilder, new RagOutputValidator(mapper),
                circuitBreaker, consentRepository, stats);
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is on March 14.\",\"citations\":[1]}")));

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertSoftly(softly -> {
            softly.assertThat(primary.requestCount()).isZero();
            softly.assertThat(fallback.requestCount()).isZero();
            softly.assertThat(outcome.llmAttempted()).isFalse();
            softly.assertThat(outcome.consentRequired()).isTrue();
            softly.assertThat(outcome.answer()).isNull();
            softly.assertThat(stats.snapshot().llmFailures()).isZero();
        });
    }

    @Test
    public void verifiedHistoryIsRecheckedBeforeProviderRetry() throws Exception {
        startServers();
        AtomicBoolean historyCurrent = new AtomicBoolean(true);
        primary.handle((exchange, body, authorization) -> {
            historyCurrent.set(false);
            FakeOpenAiServer.respond(exchange, 503, "fixture unavailable");
        });
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is on March 14.\",\"citations\":[1]}")));

        RagLlmOutcome outcome = service.answerVerifiedHistory(userId, conversationId, "When is the migration?",
                SummaryLanguage.EN, context(), contextMessages(),
                List.of(new AskPriorTurn("Which project?", "The migration.")), AskDeadline.start(5_000),
                historyCurrent::get);

        assertSoftly(softly -> {
            softly.assertThat(outcome.contextSuppressed()).isTrue();
            softly.assertThat(outcome.llmAttempted()).isTrue();
            softly.assertThat(outcome.answer()).isNull();
            softly.assertThat(primary.requestCount()).isEqualTo(1);
            softly.assertThat(fallback.requestCount()).isZero();
            softly.assertThat(stats.snapshot().llmFailures()).isZero();
        });
    }

    @ParameterizedTest(name = "missing verified-history check: {0}")
    @ValueSource(booleans = {true, false})
    public void unverifiedHistoryCannotReachAnyProvider(boolean checkMissing) throws Exception {
        startServers();
        putPrimaryOneFailureFromOpening();
        RagLlmOutcome outcome = service.answerVerifiedHistory(userId, conversationId, "When is the migration?",
                SummaryLanguage.EN, context(), contextMessages(),
                List.of(new AskPriorTurn("Which project?", "The migration.")), AskDeadline.start(5_000),
                checkMissing ? null : () -> false);

        assertSoftly(softly -> {
            softly.assertThat(outcome.contextSuppressed()).isTrue();
            softly.assertThat(outcome.llmAttempted()).isFalse();
            softly.assertThat(primary.requestCount()).isZero();
            softly.assertThat(fallback.requestCount()).isZero();
            softly.assertThat(stats.snapshot().llmFailures()).isZero();
            softly.assertThat(circuitBreaker.allowRequest()).isTrue();
        });
    }

    @ParameterizedTest(name = "primary response before the history check becomes unavailable: HTTP {0}")
    @ValueSource(ints = {429, 503})
    public void failedHistoryCheckStopsRetriesAndFallbackWithoutChargingProvider(int initialStatus) throws Exception {
        startServers();
        properties.setLocalEnabled(true);
        properties.setLocalModel("local-model");
        properties.setLocalBaseUrl(fallback.baseUrl());
        putPrimaryOneFailureFromOpening();
        AtomicBoolean initialResponseSent = new AtomicBoolean();
        AtomicInteger historyChecks = new AtomicInteger();
        primary.handle((exchange, body, authorization) -> {
            initialResponseSent.set(true);
            FakeOpenAiServer.respond(exchange, initialStatus, "fixture unavailable");
        });
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":null,\"citations\":[]}")));

        RagLlmOutcome outcome = service.answerVerifiedHistory(userId, conversationId, "When is the migration?",
                SummaryLanguage.EN, context(), contextMessages(),
                List.of(new AskPriorTurn("Which project?", "The migration.")), AskDeadline.start(5_000), () -> {
                    historyChecks.incrementAndGet();
                    if (initialResponseSent.get()) {
                        throw new IllegalStateException("history fixture unavailable");
                    }
                    return true;
                });

        assertSoftly(softly -> {
            softly.assertThat(historyChecks.get()).isEqualTo(2);
            softly.assertThat(outcome.contextSuppressed()).isTrue();
            softly.assertThat(outcome.consentRequired()).isFalse();
            softly.assertThat(outcome.llmAttempted()).isTrue();
            softly.assertThat(primary.requestCount()).isEqualTo(1);
            softly.assertThat(fallback.requestCount()).isZero();
            softly.assertThat(stats.snapshot().llmFailures()).isZero();
            softly.assertThat(circuitBreaker.allowRequest()).isTrue();
        });
    }

    @Test
    public void slowOutboundPolicyCannotStartAnHttpRequestAfterItsTransportBudget() throws Exception {
        startServers();
        fallbackProperties.setEnabled(false);
        AtomicInteger consentChecks = delayFirstOutboundCheck();
        putPrimaryOneFailureFromOpening();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":null,\"citations\":[]}")));

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertThat(consentChecks.get()).isEqualTo(3);
        assertThat(primary.requestCount()).isZero();
        assertThat(outcome.llmAttempted()).isFalse();
        assertThat(stats.snapshot().llmFailures()).isZero();
        assertThat(circuitBreaker.allowRequest()).isTrue();
    }

    @Test
    public void timeoutBeforePrimaryDispatchStillAllowsFallbackWithoutChargingThePrimaryBreaker() throws Exception {
        startServers();
        AtomicInteger consentChecks = delayFirstOutboundCheck();
        putPrimaryOneFailureFromOpening();
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        RagLlmOutcome outcome = detailedAnswer("When is the migration?");

        assertThat(consentChecks.get()).isEqualTo(4);
        assertThat(primary.requestCount()).isZero();
        assertThat(fallback.requestCount()).isEqualTo(1);
        assertThat(outcome.llmAttempted()).isTrue();
        assertThat(outcome.answer().provider()).isEqualTo("fallback");
        assertThat(stats.snapshot().llmFailures()).isZero();
        assertThat(circuitBreaker.allowRequest()).isTrue();
    }

    @Test
    public void timeoutAfterPrimaryDispatchCountsAsAProviderFailure() throws Exception {
        startServers();
        properties.setTimeoutMs(1_000);
        fallbackProperties.setEnabled(false);
        putPrimaryOneFailureFromOpening();
        CountDownLatch releasePrimary = new CountDownLatch(1);
        primary.handle((exchange, body, authorization) -> {
            try {
                releasePrimary.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(exception);
            }
        });

        try {
            RagLlmOutcome outcome = detailedAnswer("When is the migration?");

            assertThat(primary.requestCount()).isEqualTo(1);
            assertThat(outcome.llmAttempted()).isTrue();
            assertThat(stats.snapshot().llmFailures()).isEqualTo(1);
            assertThat(circuitBreaker.allowRequest()).isFalse();
        } finally {
            releasePrimary.countDown();
        }
    }

    private void putPrimaryOneFailureFromOpening() {
        for (int failures = 0; failures < 4; failures++) {
            circuitBreaker.recordFailure();
        }
    }

    private AtomicInteger delayFirstOutboundCheck() {
        properties.setTimeoutMs(500);
        AtomicInteger consentChecks = new AtomicInteger();
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenAnswer(invocation -> {
            if (consentChecks.incrementAndGet() == 3) {
                TimeUnit.MILLISECONDS.sleep(650);
            }
            return true;
        });
        service = new RagLlmAnswerService(client, new RagPromptBuilder(new ObjectMapper(), new com.nexachat.summary.llm.support.Redactor()),
                new RagOutputValidator(new ObjectMapper()), circuitBreaker, consentRepository, stats);
        return consentChecks;
    }

    @Test
    public void concurrentFallbackCallsAllSucceed() throws Exception {
        startServers();
        primary.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 500, "primary down"));
        fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}")));

        int calls = 8;
        ExecutorService executor = Executors.newFixedThreadPool(calls);
        try {
            List<Future<RagLlmAnswer>> results = new java.util.ArrayList<>();
            for (int index = 0; index < calls; index++) {
                results.add(executor.submit(() ->
                        answer("When is the migration?")));
            }
            for (Future<RagLlmAnswer> result : results) {
                RagLlmAnswer answer = result.get(15, TimeUnit.SECONDS);
                assertThat(answer).isNotNull();
                assertThat(answer.provider()).isEqualTo("fallback");
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(fallback.requestCount()).isPositive();
    }

    @Test
    public void bulkheadRejectsSaturationWithoutCountingProviderFailure() throws Exception {
        startServers();
        CountDownLatch primaryEntered = new CountDownLatch(1);
        CountDownLatch releasePrimary = new CountDownLatch(1);
        primary.handle((exchange, body, authorization) -> {
            primaryEntered.countDown();
            try {
                if (!releasePrimary.await(5, TimeUnit.SECONDS)) {
                    throw new java.io.IOException("timed out waiting for test release");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(exception);
            }
            FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse(
                    "{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}"));
        });
        RagProperties ragProperties = new RagProperties();
        ragProperties.getLlm().setMaxConcurrent(1);
        ragProperties.getLlm().setBulkheadWaitMs(25);
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenReturn(true);
        service = new RagLlmAnswerService(client, new RagPromptBuilder(new ObjectMapper(), new com.nexachat.summary.llm.support.Redactor()),
                new RagOutputValidator(new ObjectMapper()), circuitBreaker, consentRepository, stats,
                ConversationAiOptOuts.none(), ragProperties);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<RagLlmAnswer> first = executor.submit(() -> answer("When is the migration?"));
            assertThat(primaryEntered.await(5, TimeUnit.SECONDS)).isTrue();

            RagLlmOutcome rejected = detailedAnswer("When is the migration?");

            assertThat(rejected.status()).isEqualTo(RagLlmOutcome.Status.BULKHEAD_REJECTED);
            assertThat(rejected.llmAttempted()).isFalse();
            assertThat(stats.snapshot().llmBulkheadRejections()).isEqualTo(1);
            assertThat(stats.snapshot().llmFailures()).isZero();
            releasePrimary.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isNotNull();
        } finally {
            releasePrimary.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void promptBuilderFailurePropagatesReleasesThePermitAndDoesNotCountProviderFailure() throws Exception {
        startServers();
        RagProperties ragProperties = new RagProperties();
        ragProperties.getLlm().setMaxConcurrent(1);
        ragProperties.getLlm().setBulkheadWaitMs(25);
        RagPromptBuilder throwingPromptBuilder = mock(RagPromptBuilder.class);
        when(throwingPromptBuilder.build(anyString(), any(SummaryLanguage.class), anyList(), anyList(), anyMap()))
                .thenThrow(new IllegalStateException("prompt boom"));
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenReturn(true);
        service = new RagLlmAnswerService(client, throwingPromptBuilder,
                new RagOutputValidator(new ObjectMapper()), circuitBreaker, consentRepository, stats,
                ConversationAiOptOuts.none(), ragProperties);

        assertThatThrownBy(() -> answer("When is the migration?"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("prompt boom");
        assertThatThrownBy(() -> answer("When is the migration?"))
                .as("a second call must not block behind a leaked permit")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("prompt boom");

        assertThat(stats.snapshot().llmBulkheadRejections()).isZero();
        assertThat(stats.snapshot().llmFailures()).isZero();
    }

    private void startServers() throws Exception {
        primary = new FakeOpenAiServer();
        fallback = new FakeOpenAiServer();
        properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("primary-key");
        properties.setModel("primary-model");
        properties.setBaseUrl(primary.baseUrl());
        properties.setTimeoutMs(5_000);
        fallbackProperties = new LlmFallbackProperties();
        fallbackProperties.setEnabled(true);
        fallbackProperties.setApiKey("fallback-key");
        fallbackProperties.setModel("fallback-model");
        fallbackProperties.setBaseUrl(fallback.baseUrl());
        fallbackProperties.setTimeoutMs(5_000);
        stats = new RagStats();
        circuitBreaker = new CircuitBreaker(Clock.systemUTC());
        userId = UUID.randomUUID();
        messageId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        senderId = UUID.randomUUID();
        rebuildService();
    }

    private void rebuildService() {
        if (client != null) {
            client.close();
        }
        client = new LlmClient(properties, fallbackProperties, new ObjectMapper());
        SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
        when(consentRepository.isConsented(userId)).thenReturn(true);
        service = new RagLlmAnswerService(client, new RagPromptBuilder(new ObjectMapper(), new com.nexachat.summary.llm.support.Redactor()),
                new RagOutputValidator(new ObjectMapper()), circuitBreaker, consentRepository, stats);
    }

    private static String messagesOf(String requestBody) throws Exception {
        return new ObjectMapper().readTree(requestBody).path("messages").toString();
    }

    private List<RagContextItem> context() {
        return List.of(new RagContextItem(1, List.of(messageId), 1, "U1",
                "The server migration is scheduled for March 14 at 02:00. Call 0912 345 678."));
    }

    private RagLlmAnswer answer(String question) {
        return service.answer(userId, conversationId, question, SummaryLanguage.EN, context(), contextMessages());
    }

    private RagLlmOutcome detailedAnswer(String question) {
        return service.answerDetailed(userId, conversationId, question, SummaryLanguage.EN,
                context(), contextMessages(), List.of());
    }

    private java.util.Map<UUID, RagMessage> contextMessages() {
        return java.util.Map.of(messageId, new RagMessage(messageId, conversationId, 1, senderId,
                "User", "The server migration is scheduled for March 14 at 02:00. Call 0912 345 678.",
                java.time.Instant.EPOCH, null, null));
    }
}
