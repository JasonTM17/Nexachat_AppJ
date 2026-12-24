package com.nexachat.summary.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.config.HardeningP2Properties;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.service.RagLlmAnswerService;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.support.RagOutputValidator;
import com.nexachat.rag.support.RagPromptBuilder;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.support.RagStats;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.support.SummaryComplexityAssessor;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.model.SummaryWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.service.LlmSummaryProvider;
import com.nexachat.summary.llm.support.AiTokenBudgetTracker;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.LlmBulkhead;
import com.nexachat.summary.llm.support.LlmOutputValidator;
import com.nexachat.summary.llm.support.PromptBuilder;
import com.nexachat.summary.llm.support.Redactor;
public class DailyTokenBudgetTest {

    private FakeOpenAiServer server;
    private LlmClient client;

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @Test
    public void tokenUsagePropagatesToRagStatsAndEnforcesPerUserDailyCapAcrossUtcWindow() throws Exception {
        server = new FakeOpenAiServer();
        server.handle((exchange, body, auth) -> {
            String json = body.contains("keyPoints")
                    ? "{\"overview\":\"Summary overview.\",\"keyPoints\":[],"
                            + "\"decisions\":[],\"actionItems\":[],\"questions\":[],\"topics\":[]}"
                    : "{\"answer\":\"The migration is scheduled for March 14.\",\"citations\":[1]}";
            FakeOpenAiServer.respond(exchange, 200,
                    "{\"choices\":[{\"message\":{\"content\":"
                            + FakeOpenAiServer.quote(json)
                            + "}}],"
                            + "\"usage\":{\"prompt_tokens\":60,\"completion_tokens\":45}}");
        });

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-10T23:55:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        ObjectMapper objectMapper = new ObjectMapper();
        LlmProperties llmProps = new LlmProperties();
        llmProps.setEnabled(true);
        llmProps.setApiKey("test-key");
        llmProps.setModel("gemini-3.1-flash-lite");
        llmProps.setBaseUrl(server.baseUrl());
        client = new LlmClient(llmProps, objectMapper);

        HardeningP6Properties p6 = new HardeningP6Properties();
        p6.setDailyUserTokenBudget(100L);
        RagStats stats = new RagStats();
        QuotaStore quotaStore = new QuotaStore(
                new RateLimitService(), null, new HardeningP2Properties(), mutableClock);
        AiTokenBudgetTracker tracker = new AiTokenBudgetTracker(quotaStore, p6, stats);

        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.isConsented(any())).thenReturn(true);

        RagLlmAnswerService askService = new RagLlmAnswerService(
                client, new RagPromptBuilder(objectMapper, new Redactor()), new RagOutputValidator(objectMapper),
                new CircuitBreaker(mutableClock), consent, stats, ConversationAiOptOuts.none(),
                new RagProperties(), new LlmBulkhead(p6, stats), tracker);

        LlmSummaryProvider summaryProvider = new LlmSummaryProvider(
                llmProps, client, new PromptBuilder(objectMapper, new Redactor()), new LlmOutputValidator(),
                new CircuitBreaker(mutableClock), new CircuitBreaker(mutableClock), consent,
                new SummaryComplexityAssessor(1, 1, 1), ConversationAiOptOuts.none(),
                new LlmBulkhead(p6, stats), tracker);

        UUID user1 = UUID.randomUUID();
        UUID user2 = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        UUID msgId = UUID.randomUUID();

        List<RagContextItem> ragContext = List.of(
                new RagContextItem(1, List.of(msgId), 1, "U1", "Migration is scheduled on March 14."));
        Map<UUID, RagMessage> msgMap = Map.of(msgId, new RagMessage(
                msgId, convId, 1, user1, "U1", "Migration is scheduled on March 14.", Instant.EPOCH, null, null));
        SummaryWindow summaryWindow = new SummaryWindow(convId, 1, 1, List.of(new SummaryMessage(
                msgId, 1, user1, "U1", "Migration is scheduled on March 14.", Instant.EPOCH, null)));

        // First call consumes 60 + 45 = 105 tokens (>= 100 budget).
        RagLlmAnswer first = askService.answer(
                user1, convId, "When is the migration?", SummaryLanguage.EN, ragContext, msgMap);
        assertThat(first).isNotNull();
        assertThat(stats.snapshot().promptTokens()).isEqualTo(60L);
        assertThat(stats.snapshot().completionTokens()).isEqualTo(45L);
        assertThat(stats.snapshot().totalTokens()).isEqualTo(105L);

        // User 1 is blocked before issuing another outbound HTTP call across both Ask and Summary.
        int requestsAfterFirst = server.requestCount();
        assertThatThrownBy(() -> askService.answer(
                user1, convId, "When is the migration?", SummaryLanguage.EN, ragContext, msgMap))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(ex.getHttpStatus()).isEqualTo(429);
                    assertThat((Long) ex.getDetails().get("retryAfterSeconds")).isPositive();
                });

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(user1), null, List.of()));
        assertThatThrownBy(() -> summaryProvider.summarize(summaryWindow, SummaryLanguage.EN))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(ex.getHttpStatus()).isEqualTo(429);
                });
        assertThat(server.requestCount()).isEqualTo(requestsAfterFirst);

        // User 2 retains independent daily allowance.
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(user2), null, List.of()));
        var user2Summary = summaryProvider.summarize(summaryWindow, SummaryLanguage.EN);
        assertThat(user2Summary.content().overview()).contains("Summary overview.");
        assertThat(stats.snapshot().promptTokens()).isEqualTo(120L);
        assertThat(stats.snapshot().completionTokens()).isEqualTo(90L);
        assertThat(stats.snapshot().totalTokens()).isEqualTo(210L);

        // Advancing past UTC midnight resets user 1's daily token budget.
        now.set(Instant.parse("2026-12-11T00:05:00Z"));
        RagLlmAnswer nextDay = askService.answer(
                user1, convId, "When is the migration?", SummaryLanguage.EN, ragContext, msgMap);
        assertThat(nextDay).isNotNull();
        assertThat(stats.snapshot().totalTokens()).isEqualTo(315L);
    }
}
