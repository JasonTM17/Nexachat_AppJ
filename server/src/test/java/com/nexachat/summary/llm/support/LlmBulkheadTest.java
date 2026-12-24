package com.nexachat.summary.llm.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.rag.exception.EmbeddingProviderException;
import com.nexachat.rag.service.OpenAiCompatibleEmbeddingProvider;
import com.nexachat.rag.model.RagContextItem;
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
import com.nexachat.translate.service.LlmTranslationProvider;
import com.nexachat.translate.model.TranslationLanguage;
import com.nexachat.translate.model.TranslationMessage;
import com.nexachat.translate.model.TranslationPrompt;
import com.nexachat.translate.support.TranslationPromptBuilder;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.service.LlmSummaryProvider;
public class LlmBulkheadTest {

    private HttpServer chatServer;
    private HttpServer embeddingServer;
    private LlmClient client;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final ExecutorService serverExecutor = Executors.newFixedThreadPool(4);

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
        executor.shutdownNow();
        serverExecutor.shutdownNow();
        if (client != null) {
            client.close();
        }
        if (chatServer != null) {
            chatServer.stop(0);
        }
        if (embeddingServer != null) {
            embeddingServer.stop(0);
        }
    }

    @Test
    public void sharedTwoPermitBulkheadIsolatesAskSummaryTranslateAndEmbeddingsWith503RetryAfter() throws Exception {
        CountDownLatch twoPermitsHeld = new CountDownLatch(2);
        CountDownLatch releasePermits = new CountDownLatch(1);
        ObjectMapper objectMapper = new ObjectMapper();
        chatServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        chatServer.setExecutor(serverExecutor);
        chatServer.createContext("/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            twoPermitsHeld.countDown();
            try {
                if (!releasePermits.await(5, TimeUnit.SECONDS)) {
                    throw new java.io.IOException("Timed out waiting to release bulkhead test permits");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(ex);
            }
            String content = body.contains("keyPoints")
                    ? "{\"overview\":\"Summary overview.\",\"keyPoints\":[],"
                            + "\"decisions\":[],\"actionItems\":[],\"questions\":[],\"topics\":[]}"
                    : "{\"answer\":\"The deployment is tomorrow.\",\"citations\":[1]}";
            String payload = objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of("message", Map.of("content", content)))));
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        chatServer.start();

        embeddingServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        embeddingServer.createContext("/embeddings", exchange -> {
            byte[] bytes = "{\"data\":[{\"embedding\":[0.1,0.2,0.3,0.4,0.5,0.6,0.7,0.8]}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        embeddingServer.start();

        LlmProperties llmProps = new LlmProperties();
        llmProps.setEnabled(true);
        llmProps.setApiKey("test-key");
        llmProps.setModel("gemini-3.1-flash-lite");
        llmProps.setBaseUrl("http://127.0.0.1:" + chatServer.getAddress().getPort());
        client = new LlmClient(llmProps, objectMapper);

        HardeningP6Properties p6 = new HardeningP6Properties();
        p6.setSharedBulkhead(true);
        p6.setLlmPermits(2);
        p6.setBulkheadAcquireTimeoutMs(30L);

        RagStats stats = new RagStats();
        LlmBulkhead bulkhead = new LlmBulkhead(p6, stats);

        UUID userId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        UUID msgId = UUID.randomUUID();
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.isConsented(any())).thenReturn(true);

        CircuitBreaker askBreaker = new CircuitBreaker(Clock.systemUTC());
        CircuitBreaker summaryBreaker = new CircuitBreaker(Clock.systemUTC());
        CircuitBreaker translateBreaker = new CircuitBreaker(Clock.systemUTC());

        RagLlmAnswerService askService = new RagLlmAnswerService(
                client, new RagPromptBuilder(objectMapper, new Redactor()), new RagOutputValidator(objectMapper),
                askBreaker, consent, stats, ConversationAiOptOuts.none(), new RagProperties(), bulkhead, null);

        LlmSummaryProvider summaryProvider = new LlmSummaryProvider(
                llmProps, client, new PromptBuilder(objectMapper, new Redactor()), new LlmOutputValidator(),
                summaryBreaker, new CircuitBreaker(Clock.systemUTC()), consent,
                new SummaryComplexityAssessor(1, 1, 1), ConversationAiOptOuts.none(), bulkhead, null);

        LlmTranslationProvider translateProvider = new LlmTranslationProvider(client, translateBreaker, bulkhead);

        OpenAiCompatibleEmbeddingProvider embeddingProvider = new OpenAiCompatibleEmbeddingProvider(
                "http://127.0.0.1:" + embeddingServer.getAddress().getPort(),
                "test-emb", "emb-key", 8, 2_000, false, 32, bulkhead);

        List<RagContextItem> ragContext = List.of(new RagContextItem(1, List.of(msgId), 1, "U1", "The team will review tomorrow."));
        Map<UUID, RagMessage> msgMap = Map.of(msgId, new RagMessage(msgId, convId, 1, userId, "U1",
                "The team will review tomorrow.", Instant.EPOCH, null, null));
        SummaryWindow summaryWindow = new SummaryWindow(convId, 1, 1, List.of(
                new SummaryMessage(msgId, 1, userId, "U1", "The team will review tomorrow.", Instant.EPOCH, null)));
        TranslationPrompt transPrompt = new TranslationPromptBuilder(objectMapper, new Redactor()).build(
                new TranslationMessage(msgId, 1L, userId, "U1", "Hello", 1L, Instant.EPOCH),
                TranslationLanguage.of("vi").orElseThrow(), List.of(), List.of(), 1000);

        Future<?> askHolder = executor.submit(() ->
                askService.answer(userId, convId, "When is the review?", SummaryLanguage.EN, ragContext, msgMap));
        Future<?> summaryHolder = executor.submit(() -> {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));
            try {
                return summaryProvider.summarize(summaryWindow, SummaryLanguage.EN);
            } finally {
                SecurityContextHolder.clearContext();
            }
        });

        assertThat(twoPermitsHeld.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(bulkhead.availablePermits()).isZero();

        long startMs = System.currentTimeMillis();
        assertThatThrownBy(() -> askService.answer(
                userId, convId, "When is the review?", SummaryLanguage.EN, ragContext, msgMap))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ApiErrorCode.AI_BUSY);
                    assertThat(ex.getHttpStatus()).isEqualTo(503);
                    assertThat(ex.getDetails()).containsEntry("retryAfterSeconds", 1L);
                    var response = new GlobalExceptionHandler().handleApi(ex);
                    assertThat(response.getStatusCode().value()).isEqualTo(503);
                    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
                });

        assertThatThrownBy(() -> translateProvider.translate(transPrompt, () -> true))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ApiErrorCode.AI_BUSY);
                    assertThat(ex.getHttpStatus()).isEqualTo(503);
                });

        assertThatThrownBy(() -> embeddingProvider.embed("saturation probe"))
                .isInstanceOfSatisfying(EmbeddingProviderException.class, ex ->
                        assertThat(ex.statusCode()).isEqualTo(503));

        assertThat(System.currentTimeMillis() - startMs).isLessThan(1_000L);
        assertThat(stats.snapshot().llmBulkheadRejections()).isEqualTo(3L);
        assertThat(askBreaker.allowRequest()).isTrue();
        assertThat(summaryBreaker.allowRequest()).isTrue();
        assertThat(translateBreaker.allowRequest()).isTrue();

        releasePermits.countDown();
        askHolder.get(5, TimeUnit.SECONDS);
        summaryHolder.get(5, TimeUnit.SECONDS);
        assertThat(bulkhead.availablePermits()).isEqualTo(2);
    }
}
