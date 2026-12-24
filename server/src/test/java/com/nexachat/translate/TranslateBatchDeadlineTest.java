package com.nexachat.translate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.observability.metrics.ObservabilityMetrics;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import com.nexachat.summary.llm.support.Redactor;
import com.nexachat.translate.repository.TranslationContextRepository.TargetRow;
import com.nexachat.translate.dto.TranslateBatchItem;
import com.nexachat.translate.dto.TranslateBatchResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.controller.TranslateController;
import com.nexachat.translate.repository.ConversationTranslatePrefsRepository;
import com.nexachat.translate.repository.TranslationCacheRepository;
import com.nexachat.translate.repository.TranslationContextRepository;
import com.nexachat.translate.repository.TranslationGlossaryRepository;
import com.nexachat.translate.service.TranslateRateLimiter;
import com.nexachat.translate.service.TranslateService;
import com.nexachat.translate.service.TranslationProvider;
import com.nexachat.translate.support.TranslationOutputValidator;
import com.nexachat.translate.support.TranslationPromptBuilder;
public class TranslateBatchDeadlineTest {

    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
    private final MessageRepository messageRepository = mock(MessageRepository.class);
    private final TranslationContextRepository contextRepository = mock(TranslationContextRepository.class);
    private final TranslationGlossaryRepository glossaryRepository = mock(TranslationGlossaryRepository.class);
    private final TranslationCacheRepository cacheRepository = mock(TranslationCacheRepository.class);
    private final ConversationTranslatePrefsRepository prefsRepository = mock(ConversationTranslatePrefsRepository.class);
    private final ConversationAiOptOuts optOuts = mock(ConversationAiOptOuts.class);
    private final SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
    private final TranslateRateLimiter rateLimiter = mock(TranslateRateLimiter.class);
    private final TranslationProvider provider = mock(TranslationProvider.class);
    private final ObservabilityMetrics metrics = mock(ObservabilityMetrics.class);
    private final TranslateProperties properties = new TranslateProperties();
    private final HardeningP6Properties p6Properties = new HardeningP6Properties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);

    private TranslateService service;
    private UUID userId;
    private UUID conversationId;
    private UUID senderId;

    @BeforeEach
    public void setUp() {
        p6Properties.setTranslateBatchMaxItems(10);
        p6Properties.setTranslateBatchDeadlineMs(25L);

        service = new TranslateService(
                conversationRepository, memberRepository, messageRepository, contextRepository,
                glossaryRepository, cacheRepository, prefsRepository, optOuts, consentRepository,
                rateLimiter, new TranslationPromptBuilder(new ObjectMapper(), new Redactor()),
                new TranslationOutputValidator(new ObjectMapper()), provider, metrics,
                properties, clock, p6Properties, null);

        userId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        senderId = UUID.randomUUID();

        Conversation conversation = mock(Conversation.class);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));

        ConversationMember member = mock(ConversationMember.class);
        when(member.getJoinedAt()).thenReturn(Instant.parse("2026-12-01T00:00:00Z"));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member));
        when(optOuts.optedOutUserIds(conversationId)).thenReturn(Set.of());
        when(consentRepository.snapshot(userId)).thenReturn(new SummaryConsentRepository.ConsentSnapshot(true, 1L));
        when(glossaryRepository.findTerms(conversationId, userId)).thenReturn(List.of());
        when(cacheRepository.find(any(), anyLong(), anyString(), anyString())).thenReturn(Optional.empty());
        when(cacheRepository.save(any(), anyLong(), anyString(), anyString(), any(), any(), anyInt(), any(), anyLong()))
                .thenReturn(true);
        when(rateLimiter.tryConsumeOne(userId))
                .thenReturn(new TranslateRateLimiter.Charge(userId, Instant.now(), Instant.now()));
    }

    @Test
    public void batchRejectsMoreThanTenItems() {
        List<UUID> elevenIds = IntStream.range(0, 11).mapToObj(i -> UUID.randomUUID()).toList();
        assertThatThrownBy(() -> service.translateBatchResult(userId, conversationId, elevenIds, "vi"))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));
    }

    @Test
    public void batchRejectsUnsupportedTargetLanguageWithDocumentedErrorCode() {
        assertThatThrownBy(() -> service.translateBatchResult(
                userId, conversationId, List.of(UUID.randomUUID()), "xx"))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.TRANSLATION_UNSUPPORTED));
    }

    @Test
    public void batchStopsAtDeadlineWithOneTypedItemPerRequestedIdAndPartialFlag() throws Exception {
        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        UUID m3 = UUID.randomUUID();
        TargetRow row1 = new TargetRow(m1, 1L, senderId, "Peer", "First message", 1L,
                Instant.parse("2026-12-05T00:00:00Z"), "TEXT", null, null, false);
        TargetRow row2 = new TargetRow(m2, 2L, senderId, "Peer", "Second message", 1L,
                Instant.parse("2026-12-05T00:01:00Z"), "TEXT", null, null, false);
        TargetRow row3 = new TargetRow(m3, 3L, senderId, "Peer", "Third message", 1L,
                Instant.parse("2026-12-05T00:02:00Z"), "TEXT", null, null, false);
        List<TargetRow> allRows = List.of(row1, row2, row3);
        when(contextRepository.findTargets(eq(conversationId), anyList())).thenAnswer(invocation -> {
            List<UUID> requested = invocation.getArgument(1);
            return allRows.stream().filter(r -> requested.contains(r.id())).toList();
        });

        AtomicInteger providerCalls = new AtomicInteger();
        when(provider.translate(any(), any())).thenAnswer(invocation -> {
            providerCalls.incrementAndGet();
            Thread.sleep(60L);
            return new TranslationProvider.ProviderCompletion(
                    "{\"source_lang\":\"en\",\"text\":\"Tin nhắn đầu tiên\"}", "gemini-3.1-flash-lite", "primary", 12, 8);
        });

        TranslateBatchResult result = service.translateBatchResult(
                userId, conversationId, List.of(m1, m2, m3), "vi");

        assertThat(result.partial()).isTrue();
        assertThat(result.results()).hasSize(3);
        assertThat(result.results()).extracting(TranslateBatchItem::messageId)
                .containsExactly(m1, m2, m3);
        assertThat(result.results().get(0).text()).isEqualTo("Tin nhắn đầu tiên");
        assertThat(result.results().get(0).error()).isNull();
        for (TranslateBatchItem trailing : result.results().subList(1, 3)) {
            assertThat(trailing.text()).isNull();
            assertThat(trailing.sourceLang()).isNull();
            assertThat(trailing.targetLang()).isEqualTo("vi");
            assertThat(trailing.error()).isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE.getCode());
        }
        assertThat(providerCalls.get()).isEqualTo(1);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new TranslateController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();
        String body = "{\"messageIds\":[\"" + m1 + "\",\"" + m2 + "\",\"" + m3 + "\"],\"targetLang\":\"vi\"}";
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));
        try {
            mvc.perform(post("/api/v1/conversations/" + conversationId + "/translate-batch")
                            .accept(MediaType.APPLICATION_JSON)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.partial").value(true))
                    .andExpect(jsonPath("$.results.length()").value(3))
                    .andExpect(jsonPath("$.results[0].messageId").value(m1.toString()))
                    .andExpect(jsonPath("$.results[0].error").doesNotExist())
                    .andExpect(jsonPath("$.results[1].messageId").value(m2.toString()))
                    .andExpect(jsonPath("$.results[1].error").value("TRANSLATION_UNAVAILABLE"))
                    .andExpect(jsonPath("$.results[2].messageId").value(m3.toString()))
                    .andExpect(jsonPath("$.results[2].error").value("TRANSLATION_UNAVAILABLE"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
