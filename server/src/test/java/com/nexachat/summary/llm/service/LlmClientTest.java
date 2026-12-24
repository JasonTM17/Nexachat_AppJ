package com.nexachat.summary.llm.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.exception.SummaryProviderException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.model.Prompt;
@ExtendWith(OutputCaptureExtension.class)
public class LlmClientTest {

    private HttpServer server;
    private LlmClient client;

    @AfterEach
    public void closeResources() {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void sendsJsonModeRequestAndIgnoresReasoningContent() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> authHeader = new AtomicReference<>();
        startServer(exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"choices\":[{\"message\":{\"content\":\"{\\\"ok\\\":true}\","
                    + "\"reasoning_content\":\"must-not-be-returned\"}}]}");
        });
        client = new LlmClient(properties(5_000), new ObjectMapper());

        String content = client.complete(prompt());

        assertThat(content).isEqualTo("{\"ok\":true}");
        assertThat(content).doesNotContain("must-not-be-returned");
        assertThat(authHeader.get()).isEqualTo("Bearer test-only-key");
        assertThat(requestBody.get()).contains("\"model\":\"test-model\"", "\"max_tokens\":4000",
                "\"response_format\":{\"type\":\"json_schema\"", "\"json_schema\"", "\"role\":\"system\"");
        assertThat(requestBody.get()).doesNotContain("test-only-key");
    }

    @Test
    public void retriesOneServerErrorWithinTheRequestBudget() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> {
            if (requests.incrementAndGet() == 1) {
                respond(exchange, 500, "ignored");
            } else {
                respond(exchange, 200, response("{\"ok\":true}"));
            }
        });
        client = new LlmClient(properties(5_000), new ObjectMapper());

        assertThat(client.complete(prompt())).isEqualTo("{\"ok\":true}");
        assertThat(requests).hasValue(2);
    }

    @Test
    public void retriesOneServerErrorOnlyAfterABoundedBackoff() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> {
            if (requests.incrementAndGet() == 1) {
                respond(exchange, 500, "ignored");
            } else {
                respond(exchange, 200, response("{\"ok\":true}"));
            }
        });
        client = new LlmClient(properties(5_000), new ObjectMapper());

        long startedAt = System.nanoTime();
        assertThat(client.complete(prompt())).isEqualTo("{\"ok\":true}");
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;

        assertThat(requests).hasValue(2);
        // The retry waits out the backoff instead of hammering the provider
        // immediately; the lower bound is safe because Thread.sleep never
        // returns early, and CI slowness only increases the elapsed time.
        assertThat(elapsedMs).isGreaterThanOrEqualTo(200);
    }

    @Test
    public void skipsTheServerErrorRetryWhenTheDeadlineLeavesNoRoomForBackoff() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> {
            requests.incrementAndGet();
            try {
                // Consume almost the whole budget so the 5xx arrives with no
                // room left for the backoff plus a second request.
                Thread.sleep(350);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 503, "ignored");
        });
        client = new LlmClient(properties(400), new ObjectMapper());

        assertThatThrownBy(() -> client.complete(prompt()))
                .isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.LLM_TIMEOUT);
        assertThat(requests).hasValue(1);
    }

    @Test
    public void consentRevokedDuringFirstResponseBlocksRetryAndFallback() throws Exception {
        AtomicBoolean consented = new AtomicBoolean(true);
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger authorizationChecks = new AtomicInteger();
        startServer(exchange -> {
            requests.incrementAndGet();
            consented.set(false);
            respond(exchange, 503, "fixture failure after revocation");
        });
        LlmProperties settings = properties(5_000);
        client = new LlmClient(settings, new ObjectMapper());
        var target = new LlmClient.TargetConfig(URI.create(settings.getBaseUrl() + "/chat/completions"),
                settings.getApiKey(), settings.getModel(), settings.getTimeoutMs(), 128);

        assertThatThrownBy(() -> client.completeWithFallback(prompt(), target, target, () -> {
            authorizationChecks.incrementAndGet();
            return consented.get();
        })).isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.NO_CONSENT);
        assertThat(authorizationChecks).hasValue(2);
        assertThat(requests).hasValue(1);
    }

    @Test
    public void slowPermissionCheckConsumesTheOutboundTimeBudget() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> {
            requests.incrementAndGet();
            respond(exchange, 200, response("{\"ok\":true}"));
        });
        client = new LlmClient(properties(500), new ObjectMapper());

        assertThatThrownBy(() -> client.completeWithTarget(prompt(), client.cloudTarget(), () -> {
            try {
                Thread.sleep(650);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return true;
        })).isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.LLM_TIMEOUT);
        assertThat(requests).hasValue(0);
    }

    @Test
    public void doesNotRetryClientErrors() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> {
            requests.incrementAndGet();
            respond(exchange, 429, "ignored");
        });
        client = new LlmClient(properties(5_000), new ObjectMapper());

        assertThatThrownBy(() -> client.complete(prompt()))
                .isInstanceOf(SummaryProviderException.class)
                .satisfies(error -> {
                    assertThat(((SummaryProviderException) error).fallbackReason())
                            .isEqualTo(SummaryFallbackReason.LLM_HTTP_ERROR);
                    assertThat(error.getMessage()).doesNotContain("test-only-key");
                });
        assertThat(requests).hasValue(1);
    }

    @Test
    public void boundsResponseBodyAndMapsSlowServerToTimeoutWithoutLeakingSecrets(CapturedOutput output) throws Exception {
        startServer(exchange -> respond(exchange, 200, response("x".repeat(256 * 1024 + 1))));
        client = new LlmClient(properties(5_000), new ObjectMapper());
        assertBadOutput(() -> client.complete(prompt()));

        client.close();
        client = null;
        server.stop(0);
        startServer(exchange -> {
            // Deliberate fake-server delay: the slow response is what must
            // exceed the client timeout.
            try {
                Thread.sleep(1_000);
                respond(exchange, 200, response("{\"ok\":true}"));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        client = new LlmClient(properties(200), new ObjectMapper());

        assertThatThrownBy(() -> client.complete(prompt()))
                .isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.LLM_TIMEOUT);
        assertThat(output.getAll()).contains("tier=PRIMARY kind=body_too_large", "tier=PRIMARY kind=response_timeout")
                .doesNotContain("test-only-key", "test-model", "user prompt", "127.0.0.1");
    }

    @Test
    public void mapsAResponseBodyHeldPastTheDeadlineToTimeout() throws Exception {
        assertHeldBodyOutcome(200, 1_000, SummaryFallbackReason.LLM_TIMEOUT);
    }

    @Test
    public void readsRateLimitedStatusWithoutWaitingForTheErrorBody() throws Exception {
        assertHeldBodyOutcome(429, 5_000, SummaryFallbackReason.LLM_HTTP_ERROR);
    }

    @Test
    public void restoresInterruptWhenInterruptedWhileWaitingForResponseBody() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch releaseBody = new CountDownLatch(1);
        startServer(exchange -> holdBody(exchange, 200, started, releaseBody));
        client = new LlmClient(properties(10_000), new ObjectMapper());

        AtomicReference<SummaryFallbackReason> reason = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread caller = Thread.ofVirtual().start(() -> {
            try {
                client.complete(prompt());
            } catch (SummaryProviderException failure) {
                reason.set(failure.fallbackReason());
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(3_000);
            assertThat(caller.isAlive()).isFalse();
            assertThat(reason.get()).isEqualTo(SummaryFallbackReason.LLM_TIMEOUT);
            assertThat(interrupted).isTrue();
        } finally {
            releaseBody.countDown();
            caller.join(3_000);
        }
    }

    @Test
    public void interruptedCallerDoesNotDispatchARequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicBoolean dispatched = new AtomicBoolean();
        startServer(exchange -> {
            requests.incrementAndGet();
            respond(exchange, 200, response("{\"ok\":true}"));
        });
        client = new LlmClient(properties(5_000), new ObjectMapper());
        var target = client.cloudTarget();

        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> client.completeTextWithTargetResult(
                    "system prompt", "user prompt", target, () -> true, () -> dispatched.set(true)))
                    .isInstanceOf(SummaryProviderException.class)
                    .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.LLM_TIMEOUT);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(dispatched).isFalse();
        assertThat(requests).hasValue(0);
    }

    @Test
    public void reportsUsageTokensAndStillIgnoresReasoningContent() throws Exception {
        startServer(exchange -> respond(exchange, 200,
                "{\"usage\":{\"prompt_tokens\":123,\"completion_tokens\":45},"
                        + "\"choices\":[{\"message\":{\"content\":\"{\\\"ok\\\":true}\","
                        + "\"reasoning_content\":\"must-not-be-returned\"}}]}"));
        client = new LlmClient(properties(5_000), new ObjectMapper());

        LlmClient.LlmCompletion completion = client.completeWithUsage(prompt());

        assertThat(completion.content()).isEqualTo("{\"ok\":true}");
        assertThat(completion.promptTokens()).isEqualTo(123);
        assertThat(completion.completionTokens()).isEqualTo(45);
    }

    @Test
    public void malformedContentMapsToBadOutput(CapturedOutput output) throws Exception {
        startServer(exchange -> respond(exchange, 200,
                "{\"choices\":[{\"message\":{\"content\":42}}]}"));
        client = new LlmClient(properties(5_000), new ObjectMapper());

        assertBadOutput(() -> client.complete(prompt()));
        assertThat(output.getAll()).contains("tier=PRIMARY kind=missing_content");
    }

    @Test
    public void reportsMalformedEnvelopeWithoutLoggingBody(CapturedOutput output) throws Exception {
        startServer(exchange -> respond(exchange, 200, "{\"choices\":[fixture-private-body"));
        client = new LlmClient(properties(5_000), new ObjectMapper());

        assertBadOutput(() -> client.complete(prompt()));
        assertThat(output.getAll()).contains("tier=PRIMARY kind=envelope_json")
                .doesNotContain("fixture-private-body", "JsonParseException");
    }

    @Test
    public void reportsRequestSetupFailureWithoutLoggingEndpointOrException(CapturedOutput output) {
        client = new LlmClient(new LlmProperties(), new ObjectMapper());
        var invalid = new LlmClient.TargetConfig(URI.create("fixture-relative-uri"), "fixture-key", "fixture-model",
                5_000, 128);

        assertThatThrownBy(() -> client.completeWithTarget(prompt(), invalid))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(output.getAll()).contains("tier=UNSPECIFIED kind=request_setup")
                .doesNotContain("fixture-relative-uri", "fixture-key", "fixture-model", "IllegalArgumentException");
    }

    @Test
    public void distinguishesPrimaryAndFallbackHttpFailuresWithoutLoggingRequestData(CapturedOutput output) throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> respond(exchange, requests.incrementAndGet() == 1 ? 429 : 403,
                "fixture-private-provider-body"));
        LlmProperties primary = properties(5_000);
        LlmFallbackProperties fallback = new LlmFallbackProperties();
        fallback.setEnabled(true);
        fallback.setApiKey("fixture-fallback-key");
        fallback.setModel("fixture-fallback-model");
        fallback.setBaseUrl(primary.getBaseUrl());
        client = new LlmClient(primary, fallback, new ObjectMapper());

        assertThatThrownBy(() -> client.completeWithFallback(prompt(), client.cloudTarget(), client.fallbackTarget()))
                .isInstanceOfSatisfying(SummaryProviderException.class, exception -> {
                    assertThat(exception.fallbackReason()).isEqualTo(SummaryFallbackReason.LLM_HTTP_ERROR);
                    assertThat(exception.isRetryable()).isFalse();
                });
        assertThat(requests).hasValue(2);
        assertThat(output.getAll()).contains("tier=PRIMARY kind=http_status status=429", "tier=FALLBACK kind=http_status status=403")
                .doesNotContain("fixture-private-provider-body", "fixture-fallback-key", "fixture-fallback-model",
                        "test-only-key", "test-model", "user prompt", "127.0.0.1");
    }

    @Test
    public void retriesOneServerErrorAndStopsAfterTwoAttempts() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer(exchange -> {
            requests.incrementAndGet();
            respond(exchange, 503, "unavailable");
        });
        client = new LlmClient(properties(5_000), new ObjectMapper());

        assertThatThrownBy(() -> client.complete(prompt()))
                .isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.LLM_HTTP_ERROR);
        assertThat(requests).hasValue(2);
    }

    private void startServer(ExchangeHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> handler.handle(exchange));
        server.start();
    }

    private void assertHeldBodyOutcome(int status, int timeoutMs, SummaryFallbackReason reason) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch releaseBody = new CountDownLatch(1);
        startServer(exchange -> holdBody(exchange, status, started, releaseBody));
        client = new LlmClient(properties(timeoutMs), new ObjectMapper());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var completion = executor.submit(() -> client.complete(prompt()));
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> completion.get(3, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .hasCauseInstanceOf(SummaryProviderException.class)
                        .satisfies(error -> assertThat(((SummaryProviderException) error.getCause()).fallbackReason())
                                .isEqualTo(reason));
            } finally {
                releaseBody.countDown();
            }
        }
    }

    private static void holdBody(HttpExchange exchange, int status, CountDownLatch started, CountDownLatch releaseBody)
            throws IOException {
        byte[] bytes = response("{\"ok\":true}").getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            var body = exchange.getResponseBody();
            body.write(bytes, 0, 1);
            body.flush();
            started.countDown();
            if (releaseBody.await(8, TimeUnit.SECONDS)) {
                body.write(bytes, 1, bytes.length - 1);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private LlmProperties properties(int timeoutMs) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-only-key");
        properties.setModel("test-model");
        properties.setTimeoutMs(timeoutMs);
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        return properties;
    }

    private static Prompt prompt() {
        UUID id = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        return new Prompt("system prompt", "user prompt", java.util.Map.of(1, id), java.util.Map.of("U1", sender),
                List.of(new com.nexachat.summary.model.SummaryParticipant(sender, "Name", 1)), SummaryLanguage.EN, true);
    }

    private static String response(String content) {
        return "{\"choices\":[{\"message\":{\"content\":" + quote(content) + "}}]}";
    }

    private static String quote(String value) {
        try {
            return new ObjectMapper().writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void assertBadOutput(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.LLM_BAD_OUTPUT);
    }

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
