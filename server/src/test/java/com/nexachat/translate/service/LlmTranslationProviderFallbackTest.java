package com.nexachat.translate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.exception.SummaryProviderException;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.translate.exception.TranslationUnavailableException;
import com.nexachat.translate.model.TranslationLanguage;
import com.nexachat.translate.model.TranslationPrompt;
import com.nexachat.translate.support.TranslationOutputValidator;
/**
 * Breaker accounting on the translate provider chain: one primary attempt
 * records at most one breaker outcome. A primary failure whose local tier
 * then returns a blank completion used to record two failures for one
 * attempt, opening the breaker after three requests instead of five, and a
 * local-only run (no cloud target) used to record failures even though the
 * breaker gates the primary tier only. A blank or whitespace-only primary
 * completion is a breaker failure, never a success.
 */
public class LlmTranslationProviderFallbackTest {

    private FakeOpenAiServer primary;
    private FakeOpenAiServer local;
    private LlmProperties properties;
    private LlmFallbackProperties fallbackProperties;
    private LlmClient client;
    private LlmTranslationProvider provider;
    private CircuitBreaker circuitBreaker;

    @AfterEach
    public void closeResources() {
        if (client != null) {
            client.close();
        }
        if (primary != null) {
            primary.close();
        }
        if (local != null) {
            local.close();
        }
    }

    @Test
    public void blankLocalCompletionAfterPrimaryFailureCountsOneBreakerFailure() throws Exception {
        startServers(true);
        primary.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 500, "primary down"));
        local.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse("")));

        // Four attempts of one recorded failure each keep the breaker closed;
        // with double counting it would already be open here.
        for (int attempt = 0; attempt < 4; attempt++) {
            assertThatThrownBy(() -> provider.translate(prompt(), () -> true))
                    .isInstanceOf(TranslationUnavailableException.class);
            assertThat(circuitBreaker.allowRequest())
                    .as("breaker still closed after %d attempt(s)", attempt + 1)
                    .isTrue();
        }

        // The fifth attempt records the fifth failure and opens the breaker.
        assertThatThrownBy(() -> provider.translate(prompt(), () -> true))
                .isInstanceOf(TranslationUnavailableException.class);

        assertThat(circuitBreaker.allowRequest()).isFalse();
    }

    @Test
    public void blankLocalCompletionWithoutCloudNeverTouchesTheBreaker() throws Exception {
        startServers(false);
        local.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse("")));

        for (int attempt = 0; attempt < 10; attempt++) {
            assertThatThrownBy(() -> provider.translate(prompt(), () -> true))
                    .isInstanceOf(TranslationUnavailableException.class);
        }

        assertThat(circuitBreaker.allowRequest())
                .as("a local-only run never records a primary-tier breaker outcome")
                .isTrue();
    }

    @Test
    public void blankPrimaryCompletionOpensTheBreakerInsteadOfKeepingItHealthy() {
        // A mocked client is the only seam where a blank completion reaches
        // the provider: the real LlmClient already refuses to return one.
        LlmClient client = mock(LlmClient.class);
        when(client.cloudTarget()).thenReturn(new LlmClient.TargetConfig(
                URI.create("https://primary.example/v1"), "key", "primary-model", 1_000, 256));
        when(client.localTarget()).thenReturn(null);
        when(client.fallbackTarget()).thenReturn(null);
        when(client.completeTextWithFallback(any(), any(), any(), any(), any()))
                .thenReturn(new LlmClient.LlmCallResult("   ", "primary-model", 1, 1, false));
        CircuitBreaker breaker = new CircuitBreaker(Clock.systemUTC());
        LlmTranslationProvider blankProvider = new LlmTranslationProvider(client, breaker);

        // Before the fix each blank primary completion recorded a breaker
        // success, so the circuit never opened on a degenerate tier.
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThatThrownBy(() -> blankProvider.translate(prompt(), () -> true))
                    .as("blank attempt %d", attempt)
                    .isInstanceOf(TranslationUnavailableException.class);
        }

        assertThat(breaker.allowRequest())
                .as("blank primary completions must count as breaker failures")
                .isFalse();
    }

    @Test
    public void aDeniedSendDoesNotContactAnotherTierOrOpenTheCircuit() {
        LlmClient client = mock(LlmClient.class);
        when(client.cloudTarget()).thenReturn(new LlmClient.TargetConfig(
                URI.create("https://primary.example/v1"), "key", "primary-model", 1_000, 256));
        when(client.localTarget()).thenReturn(new LlmClient.TargetConfig(
                URI.create("https://local.example/v1"), "key", "local-model", 1_000, 256));
        when(client.completeTextWithFallback(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            BooleanSupplier permission = invocation.getArgument(4);
            assertThat(permission.getAsBoolean()).isFalse();
            throw new SummaryProviderException(SummaryFallbackReason.NO_CONSENT);
        });
        CircuitBreaker breaker = new CircuitBreaker(Clock.systemUTC());
        LlmTranslationProvider guardedProvider = new LlmTranslationProvider(client, breaker);

        for (int attempt = 0; attempt < 5; attempt++) {
            assertThatThrownBy(() -> guardedProvider.translate(prompt(), () -> false))
                    .isInstanceOf(TranslationUnavailableException.class);
        }

        verify(client, never()).completeTextWithTargetResult(any(), any(), any(), any());
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    public void whitespaceOnlyPrimaryCompletionIsABreakerFailureNotASuccess() throws Exception {
        startServers(true);
        // Non-breaking spaces pass the client-level blank guard, so only the
        // provider's whitespace check stands between them and the breaker.
        primary.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse("\u00A0\u202F\u3000")));
        local.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 500, "local down"));

        for (int attempt = 0; attempt < 5; attempt++) {
            assertThatThrownBy(() -> provider.translate(prompt(), () -> true))
                    .as("whitespace-only attempt %d", attempt)
                    .isInstanceOf(TranslationUnavailableException.class);
        }

        assertThat(circuitBreaker.allowRequest())
                .as("whitespace-only completions must open the breaker")
                .isFalse();
    }

    @Test
    public void whitespaceOnlyPrimaryCompletionFailsOverToLocalAndOpensPrimaryBreaker() throws Exception {
        startServers(true);
        primary.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse("\u00A0\u202F\u3000")));

        for (int attempt = 0; attempt < 5; attempt++) {
            TranslationProvider.ProviderCompletion result = provider.translate(prompt(), () -> true);
            assertThat(result.provider()).isEqualTo("local");
        }

        assertThat(circuitBreaker.allowRequest())
                .as("whitespace-only primary completions must open primary breaker even when local failover succeeds")
                .isFalse();
    }

    @Test
    public void malformedPrimaryCompletionTriggersSecondaryFailoverAndCountsBreakerFailure() throws Exception {
        startServers(true);
        primary.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse("not json")));
        local.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse("{\"text\":\"hello\",\"source_lang\":\"vi\"}")));

        TranslationOutputValidator validator = new TranslationOutputValidator(new ObjectMapper());
        TranslationPrompt testPrompt = prompt();
        java.util.function.Predicate<String> strictJsonCheck = raw -> raw.trim().startsWith("{");

        TranslationProvider.ProviderCompletion result =
                provider.translate(testPrompt, () -> true, strictJsonCheck);

        assertThat(result.provider()).isEqualTo("local");
        assertThat(validator.validate(result.content(), testPrompt, "xin chao",
                TranslationLanguage.of("en").orElseThrow()).text()).isEqualTo("hello");

        // Repeat 4 more times: 5 malformed primary responses must open the primary breaker.
        for (int i = 0; i < 4; i++) {
            TranslationProvider.ProviderCompletion retry =
                    provider.translate(testPrompt, () -> true, strictJsonCheck);
            assertThat(retry.provider()).isEqualTo("local");
        }
        assertThat(circuitBreaker.allowRequest()).isFalse();
    }

    private void startServers(boolean cloudEnabled) throws Exception {
        primary = new FakeOpenAiServer();
        local = new FakeOpenAiServer();
        properties = new LlmProperties();
        properties.setEnabled(cloudEnabled);
        properties.setApiKey("primary-key");
        properties.setModel("primary-model");
        properties.setBaseUrl(primary.baseUrl());
        properties.setTimeoutMs(5_000);
        fallbackProperties = new LlmFallbackProperties();
        fallbackProperties.setEnabled(false);
        properties.setLocalEnabled(true);
        properties.setLocalModel("qwen2.5:3b");
        properties.setLocalBaseUrl(local.baseUrl());
        circuitBreaker = new CircuitBreaker(Clock.systemUTC());
        client = new LlmClient(properties, fallbackProperties, new ObjectMapper());
        provider = new LlmTranslationProvider(client, circuitBreaker);
    }

    private static TranslationPrompt prompt() {
        return new TranslationPrompt("system", "user", "{}", Map.of(), List.of());
    }
}
