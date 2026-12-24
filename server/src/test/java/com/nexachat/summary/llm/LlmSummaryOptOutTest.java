package com.nexachat.summary.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.model.ProviderResult;
import com.nexachat.summary.support.SummaryComplexityAssessor;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryContent;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.model.SummaryItem;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.model.SummaryParticipant;
import com.nexachat.summary.service.SummaryProvider;
import com.nexachat.summary.exception.SummaryProviderException;
import com.nexachat.summary.service.SummaryProviderSelector;
import com.nexachat.summary.model.SummaryWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.service.LlmSummaryProvider;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.LlmOutputValidator;
import com.nexachat.summary.llm.support.PromptBuilder;
import com.nexachat.summary.llm.support.Redactor;
public class LlmSummaryOptOutTest {

    private FakeOpenAiServer server;
    private LlmClient client;

    @AfterEach
    public void closeResources() {
        SecurityContextHolder.clearContext();
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void externalPromptOmitsMessagesFromAnOptedOutAuthor(boolean useRequestSnapshot) throws Exception {
        startServer();
        UUID caller = UUID.randomUUID();
        UUID optedOutSender = UUID.randomUUID();
        UUID safeSender = UUID.randomUUID();
        setPrincipal(caller);
        List<SummaryMessage> messages = new ArrayList<>();
        messages.add(new SummaryMessage(UUID.randomUUID(), 1, optedOutSender, "Opted out",
                "The private detail is alpha-bravo.", Instant.EPOCH, null));
        messages.add(new SummaryMessage(UUID.randomUUID(), 2, safeSender, "Safe",
                "The team agreed to ship on Friday.", Instant.EPOCH, null));
        messages.add(new SummaryMessage(UUID.randomUUID(), 3, safeSender, "Safe",
                "The release notes are ready.", Instant.EPOCH, null));
        messages.add(new SummaryMessage(UUID.randomUUID(), 4, safeSender, "Safe",
                "The demo is scheduled.", Instant.EPOCH, null));
        messages.add(new SummaryMessage(UUID.randomUUID(), 5, safeSender, "Safe",
                "The review is complete.", Instant.EPOCH, null));
        SummaryWindow window = new SummaryWindow(UUID.randomUUID(), 0, 0, messages);
        Set<UUID> requestExclusions = Set.of(optedOutSender);
        ConversationAiOptOuts optOuts = optOuts(caller, useRequestSnapshot ? Set.of() : requestExclusions);
        LlmSummaryProvider provider = provider(optOuts, consent(caller, true));

        ProviderResult result = useRequestSnapshot
                ? provider.summarize(window, SummaryLanguage.EN, () -> {}, requestExclusions)
                : provider.summarize(window, SummaryLanguage.EN);

        String body = server.requests().get(0).body();
        assertThat(body).doesNotContain("alpha-bravo");
        assertThat(body).contains("ship on Friday");
        assertThat(result.content().keyPoints().get(0).messageIds())
                .containsExactly(messages.get(1).id());
        assertThat(result.content().participants()).extracting(SummaryParticipant::userId)
                .containsExactly(safeSender);
    }

    @Test
    public void allOptedOutMessagesFallBackToLocalWithoutAnExternalCall() throws Exception {
        startServer();
        UUID caller = UUID.randomUUID();
        UUID optedOutSender = UUID.randomUUID();
        setPrincipal(caller);
        SummaryWindow window = new SummaryWindow(UUID.randomUUID(), 0, 0, List.of(
                message(1, optedOutSender, "The private detail is alpha-bravo."),
                message(2, optedOutSender, "Another private detail."),
                message(3, optedOutSender, "Third private detail."),
                message(4, optedOutSender, "Fourth private detail."),
                message(5, optedOutSender, "Fifth private detail.")));
        LlmProperties properties = properties();
        client = new LlmClient(properties, new ObjectMapper());
        LlmSummaryProvider llm = provider(properties, optOuts(caller, Set.of(optedOutSender)),
                consent(caller, true));
        StubLocalProvider local = new StubLocalProvider();
        SummaryProviderSelector selector = new SummaryProviderSelector(
                List.of(local, llm), "auto", true, "test-key");

        var result = selector.generate(selector.prepare(true), window, SummaryLanguage.EN);

        assertThat(result.generatedBy()).isEqualTo("LOCAL");
        assertThat(result.fallbackReason()).isEqualTo(SummaryFallbackReason.NO_EXTERNAL_CONTEXT);
        assertThat(server.requestCount()).isZero();
    }

    @Test
    public void revokedConsentAtPromptBuildPreventsTheCall() throws Exception {
        startServer();
        UUID caller = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        setPrincipal(caller);
        SummaryWindow window = new SummaryWindow(UUID.randomUUID(), 0, 0, List.of(
                message(1, sender, "The team agreed on the plan."),
                message(2, sender, "The release notes are ready."),
                message(3, sender, "The demo is scheduled."),
                message(4, sender, "The review is complete."),
                message(5, sender, "The next step is the rollout.")));
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.isConsented(caller)).thenReturn(true, false);
        LlmSummaryProvider provider = provider(optOuts(caller, Set.of()), consent);

        assertThatThrownBy(() -> provider.summarize(window, SummaryLanguage.EN))
                .isInstanceOf(SummaryProviderException.class)
                .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.NO_CONSENT);
        assertThat(server.requestCount()).isZero();
    }

    @Test
    public void revokedConsentBeforeTheNextModelSendsNoFurtherRequest() throws Exception {
        startServer();
        FakeOpenAiServer fallback = new FakeOpenAiServer();
        FakeOpenAiServer local = new FakeOpenAiServer();
        try {
            server.handle((exchange, body, authorization) ->
                    FakeOpenAiServer.respond(exchange, 500, "primary down"));
            fallback.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                    FakeOpenAiServer.jsonResponse("{\"overview\":\"unused\"}")));
            local.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                    FakeOpenAiServer.jsonResponse("{\"overview\":\"unused\"}")));
            UUID caller = UUID.randomUUID();
            setPrincipal(caller);
            AtomicInteger checks = new AtomicInteger();
            SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
            when(consent.isConsented(caller)).thenAnswer(invocation -> checks.getAndIncrement() < 4);
            LlmProperties properties = properties();
            properties.setLocalEnabled(true);
            properties.setLocalModel("qwen2.5:3b");
            properties.setLocalBaseUrl(local.baseUrl());
            LlmFallbackProperties fallbackProperties = new LlmFallbackProperties();
            fallbackProperties.setEnabled(true);
            fallbackProperties.setApiKey("test-key");
            fallbackProperties.setModel("fallback-model");
            fallbackProperties.setBaseUrl(fallback.baseUrl());
            client = new LlmClient(properties, fallbackProperties, new ObjectMapper());
            SummaryWindow window = new SummaryWindow(UUID.randomUUID(), 0, 0, List.of(
                    message(1, caller, "The team agreed on the plan."),
                    message(2, caller, "The release notes are ready."),
                    message(3, caller, "The demo is scheduled."),
                    message(4, caller, "The review is complete."),
                    message(5, caller, "The next step is the rollout.")));
            LlmSummaryProvider provider = provider(properties, optOuts(caller, Set.of()), consent);

            assertThatThrownBy(() -> provider.summarize(window, SummaryLanguage.EN))
                    .isInstanceOf(SummaryProviderException.class)
                    .extracting("fallbackReason").isEqualTo(SummaryFallbackReason.NO_CONSENT);
            assertThat(server.requestCount()).isPositive();
            assertThat(fallback.requestCount()).isZero();
            assertThat(local.requestCount()).isZero();
        } finally {
            fallback.close();
            local.close();
        }
    }

    private LlmSummaryProvider provider(
            ConversationAiOptOuts optOuts, SummaryConsentRepository consent) {
        LlmProperties properties = properties();
        client = new LlmClient(properties, new ObjectMapper());
        return provider(properties, optOuts, consent);
    }

    private LlmSummaryProvider provider(
            LlmProperties properties, ConversationAiOptOuts optOuts, SummaryConsentRepository consent) {
        return new LlmSummaryProvider(properties, client, new PromptBuilder(new ObjectMapper(), new Redactor()),
                new LlmOutputValidator(), new CircuitBreaker(Clock.systemUTC()), consent,
                new SummaryComplexityAssessor(1, 1, 1), optOuts);
    }

    private LlmProperties properties() {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-key");
        properties.setModel("test-model");
        properties.setBaseUrl(server.baseUrl());
        properties.setTimeoutMs(5_000);
        return properties;
    }

    private void startServer() throws Exception {
        server = new FakeOpenAiServer();
        server.handle((exchange, body, authorization) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse(
                        "{\"overview\":\"The group agreed on the next steps.\","
                                + "\"keyPoints\":[{\"text\":\"The team agreed.\",\"citations\":[1]}],"
                                + "\"decisions\":[],\"actionItems\":[],\"questions\":[],\"topics\":[\"Next steps\"]}")));
    }

    private static void setPrincipal(UUID caller) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(caller), null, List.of()));
    }

    private static SummaryConsentRepository consent(UUID caller, boolean value) {
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        when(consent.isConsented(caller)).thenReturn(value);
        return consent;
    }

    private static ConversationAiOptOuts optOuts(UUID caller, Set<UUID> optedOut) {
        return new ConversationAiOptOuts() {
            @Override
            public Set<UUID> optedOutUserIds(UUID conversationId) {
                return Set.copyOf(optedOut);
            }

            @Override
            public Set<UUID> optedOutConversationIds(UUID userId) {
                return userId.equals(caller) && !optedOut.isEmpty() ? Set.of(UUID.randomUUID()) : Set.of();
            }

            @Override
            public boolean hasOptedOutMessages(UUID conversationId) {
                return !optedOut.isEmpty();
            }

            @Override
            public boolean isOptedOut(UUID conversationId, UUID userId) {
                return optedOut.contains(userId);
            }
        };
    }

    private static SummaryMessage message(long seq, UUID sender, String text) {
        return new SummaryMessage(UUID.randomUUID(), seq, sender, "Sender", text, Instant.EPOCH, null);
    }

    private static final class StubLocalProvider implements SummaryProvider {

        @Override
        public ProviderResult summarize(SummaryWindow window, SummaryLanguage language) {
            return new ProviderResult(
                    new SummaryContent("Local summary", List.of(), List.of(), List.of(), List.of(),
                            List.of(), List.of()),
                    SummaryLanguage.EN,
                    null);
        }

        @Override
        public String id() {
            return "LOCAL";
        }
    }
}
