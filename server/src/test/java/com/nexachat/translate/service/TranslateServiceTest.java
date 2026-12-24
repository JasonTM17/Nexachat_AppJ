package com.nexachat.translate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.observability.metrics.ObservabilityMetrics;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.llm.support.Redactor;
import com.nexachat.translate.repository.TranslationContextRepository.TargetRow;
import com.nexachat.translate.repository.TranslationGlossaryRepository.GlossaryTerm;
import com.nexachat.translate.dto.GlossaryTermDto;
import com.nexachat.translate.dto.TranslateBatchItem;
import com.nexachat.translate.dto.TranslateResponse;
import com.nexachat.translate.dto.TranslationGlossaryResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.exception.TranslationUnavailableException;
import com.nexachat.translate.model.TranslationLanguage;
import com.nexachat.translate.model.TranslationMessage;
import com.nexachat.translate.model.TranslationPrompt;
import com.nexachat.translate.repository.ConversationTranslatePrefsRepository;
import com.nexachat.translate.repository.TranslationCacheRepository;
import com.nexachat.translate.repository.TranslationContextRepository;
import com.nexachat.translate.repository.TranslationGlossaryRepository;
import com.nexachat.translate.support.GlossaryHasher;
import com.nexachat.translate.support.TranslationOutputValidator;
import com.nexachat.translate.support.TranslationPromptBuilder;
public class TranslateServiceTest {

    private static final Instant JOINED_AT = Instant.parse("2026-11-01T00:00:00Z");

    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
    private final MessageRepository messageRepository = mock(MessageRepository.class);
    private final TranslationContextRepository contextRepository = mock(TranslationContextRepository.class);
    private final TranslationGlossaryRepository glossaryRepository = mock(TranslationGlossaryRepository.class);
    private final TranslationCacheRepository cacheRepository = mock(TranslationCacheRepository.class);
    private final ConversationTranslatePrefsRepository prefsRepository =
            mock(ConversationTranslatePrefsRepository.class);
    private final ConversationAiOptOuts optOuts = mock(ConversationAiOptOuts.class);
    private final SummaryConsentRepository consentRepository = mock(SummaryConsentRepository.class);
    private final TranslateRateLimiter rateLimiter = mock(TranslateRateLimiter.class);
    private final TranslationPromptBuilder promptBuilder =
            new TranslationPromptBuilder(new ObjectMapper(), new Redactor());
    private final TranslationOutputValidator outputValidator =
            new TranslationOutputValidator(new ObjectMapper());
    private final TranslationProvider provider = mock(TranslationProvider.class);
    private final ObservabilityMetrics metrics = mock(ObservabilityMetrics.class);
    private final TranslateProperties properties = new TranslateProperties();
    private final AtomicReference<Instant> clockNow =
            new AtomicReference<>(Instant.parse("2026-11-16T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override public Instant instant() {
            return clockNow.get();
        }
    };

    private final TranslateService service = new TranslateService(
            conversationRepository, memberRepository, messageRepository, contextRepository,
            glossaryRepository, cacheRepository, prefsRepository, optOuts, consentRepository,
            rateLimiter, promptBuilder, outputValidator, provider, metrics, properties, clock);

    private UUID userId;
    private TranslateRateLimiter.Charge charge;
    private UUID senderId;
    private UUID conversationId;
    private UUID messageId;
    private Conversation conversation;
    private ConversationMember member;

    @BeforeEach
    public void setUp() {
        userId = UUID.randomUUID();
        charge = new TranslateRateLimiter.Charge(userId,
                Instant.parse("2026-11-16T10:00:00Z"), Instant.parse("2026-11-16T00:00:00Z"));
        lenient().when(rateLimiter.consumeOne(userId)).thenReturn(charge);
        senderId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        messageId = UUID.randomUUID();

        conversation = mock(Conversation.class);
        lenient().when(conversation.isE2eeEnabled()).thenReturn(false);
        member = mock(ConversationMember.class);
        lenient().when(member.getJoinedAt()).thenReturn(JOINED_AT);

        lenient().when(messageRepository.findConversationIdById(messageId))
                .thenReturn(Optional.of(conversationId));
        lenient().when(conversationRepository.findById(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(conversationRepository.existsById(conversationId)).thenReturn(true);
        lenient().when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member));
        lenient().when(optOuts.optedOutUserIds(conversationId)).thenReturn(Set.of());
        lenient().when(consentRepository.isConsented(userId)).thenReturn(true);
        lenient().when(glossaryRepository.findTerms(conversationId, userId)).thenReturn(List.of());
        lenient().when(cacheRepository.find(any(), anyLong(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        lenient().when(cacheRepository.save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong()))
                .thenReturn(true);
        lenient().when(contextRepository.findContextBefore(any(), anyLong(), any(), anyInt(), anyInt()))
                .thenReturn(List.of());
    }

    private TargetRow row(String content) {
        return new TargetRow(messageId, 42L, senderId, "Lan", content, 0L,
                Instant.parse("2026-11-16T09:00:00Z"), "TEXT", null, null, false);
    }

    private void stubTarget(TargetRow row) {
        when(contextRepository.findTargets(conversationId, List.of(messageId)))
                .thenReturn(row == null ? List.of() : List.of(row));
    }

    private TranslationProvider.ProviderCompletion completion(String text, String sourceLang) {
        return new TranslationProvider.ProviderCompletion(
                "{\"text\":\"" + text.replace("\"", "\\\"") + "\",\"source_lang\":\""
                        + sourceLang + "\"}", "gemini-flash", "cloud");
    }

    private String scopedHash(String content) {
        TranslationPrompt prompt = promptBuilder.build(row(content).toMessage(),
                TranslationLanguage.of("en").orElseThrow(), List.of(), List.of(), properties.getContextMaxChars());
        return GlossaryHasher.scopedHash(userId, JOINED_AT, prompt);
    }

    // ------------------------------------------------------------- authz

    @Test
    public void nonMemberIsRejectedWithProbeSafeNotFound() {
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());
        stubTarget(row("xin chào"));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND));
    }

    @Test
    public void unknownMessageIsNotFound() {
        when(messageRepository.findConversationIdById(messageId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND));
    }

    @Test
    public void messageBeforeAdmissionIsNotFound() {
        stubTarget(new TargetRow(messageId, 1L, senderId, "Lan", "hi", 0L,
                Instant.parse("2025-01-01T00:00:00Z"), "TEXT", null, null, false));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND));
    }

    @Test
    public void deletedMessageIsRejected() {
        stubTarget(new TargetRow(messageId, 1L, senderId, "Lan", "hi", 0L,
                Instant.parse("2026-11-16T09:00:00Z"), "TEXT",
                Instant.parse("2026-11-16T09:30:00Z"), null, false));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.MESSAGE_DELETED));
    }

    @Test
    public void encryptedMessageIsRefused() {
        stubTarget(new TargetRow(messageId, 1L, senderId, "Lan", "hi", 0L,
                Instant.parse("2026-11-16T09:00:00Z"), "TEXT", null, "SIGNAL", false));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.E2EE_AI_UNAVAILABLE));
    }

    @Test
    public void e2eeConversationIsRefused() {
        when(conversation.isE2eeEnabled()).thenReturn(true);
        stubTarget(row("xin chào"));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.E2EE_AI_UNAVAILABLE));
        verify(provider, never()).translate(any(), any());
    }

    @Test
    public void nonTextMessageIsRejected() {
        stubTarget(new TargetRow(messageId, 1L, senderId, "Lan", null, 0L,
                Instant.parse("2026-11-16T09:00:00Z"), "IMAGE", null, null, false));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNSUPPORTED));
    }

    @Test
    public void optedOutSenderIsRefused() {
        stubTarget(row("xin chào"));
        when(optOuts.optedOutUserIds(conversationId)).thenReturn(Set.of(senderId));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.AI_OPTED_OUT));
        verify(provider, never()).translate(any(), any());
    }

    @Test
    public void peerSuppressedMessageIsNotFoundForNonSender() {
        stubTarget(new TargetRow(messageId, 1L, senderId, "Lan", "blocked secret text", 0L,
                Instant.parse("2026-11-16T09:00:00Z"), "TEXT", null, null, true));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND));
        verify(provider, never()).translate(any(), any());
        verify(rateLimiter, never()).consumeOne(any());
    }

    @Test
    public void senderCanStillTranslateOwnSuppressedMessage() {
        stubTarget(new TargetRow(messageId, 1L, userId, "Me", "my own suppressed text", 0L,
                Instant.parse("2026-11-16T09:00:00Z"), "TEXT", null, null, true));
        when(provider.translate(any(), any())).thenReturn(completion("bản dịch của riêng tôi", "en"));

        TranslateResponse response = service.translate(userId, messageId, "vi");

        assertThat(response.text()).isEqualTo("bản dịch của riêng tôi");
        verify(provider).translate(any(), any());
    }

    @Test
    public void contextWindowStartsAtTheRequestingViewersAdmission() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));

        service.translate(userId, messageId, "en");

        verify(contextRepository, times(3)).findContextBefore(eq(conversationId), eq(42L),
                eq(JOINED_AT), anyInt(), anyInt());
    }

    @Test
    public void unsupportedTargetIsRejected() {
        assertThatThrownBy(() -> service.translate(userId, messageId, "xx"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNSUPPORTED));
    }

    // ------------------------------------------------------------- cache

    @Test
    public void cacheHitReturnsStoredTranslationWithoutProvider() {
        stubTarget(row("xin chào"));
        when(cacheRepository.find(eq(messageId), eq(0L), eq("en"), eq(scopedHash("xin chào"))))
                .thenReturn(Optional.of(new TranslationCacheRepository.CacheEntry(
                        "hello", "vi", "gemini-flash", "cloud")));

        TranslateResponse response = service.translate(userId, messageId, "en");

        assertThat(response.text()).isEqualTo("hello");
        assertThat(response.sourceLang()).isEqualTo("vi");
        assertThat(response.cached()).isTrue();
        verify(provider, never()).translate(any(), any());
        verify(rateLimiter, never()).consumeOne(any());
    }

    @Test
    public void generateCachesWithMessageVersionAndGlossaryHash() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));

        TranslateResponse response = service.translate(userId, messageId, "en");

        assertThat(response.text()).isEqualTo("hello");
        assertThat(response.cached()).isFalse();
        verify(cacheRepository).save(eq(messageId), eq(0L), eq("en"),
                eq(scopedHash("xin chào")), any(), any(), anyInt(), eq(userId), eq(0L));
    }

    @Test
    public void cacheKeysSeparateViewersAdmissionsAndEffectiveContext() {
        TranslationMessage message = row("xin chào").toMessage();
        TranslationLanguage target = TranslationLanguage.of("en").orElseThrow();
        TranslationMessage neighbor = new TranslationMessage(UUID.randomUUID(), 1L, senderId, "Lan",
                "hẹn ngày mai", 0L, JOINED_AT);
        TranslationMessage identicalTextFromDifferentRow = new TranslationMessage(UUID.randomUUID(), 2L,
                senderId, "Lan", neighbor.content(), 0L, JOINED_AT);
        TranslationPrompt original = promptBuilder.build(message, target, List.of(neighbor), List.of(), 500);
        TranslationPrompt replacement = promptBuilder.build(message, target,
                List.of(identicalTextFromDifferentRow), List.of(), 500);
        String key = GlossaryHasher.scopedHash(userId, JOINED_AT, original);

        assertThat(original.userMessage()).isEqualTo(replacement.userMessage());
        assertThat(key).isNotEqualTo(GlossaryHasher.EMPTY_HASH)
                .isNotEqualTo(GlossaryHasher.scopedHash(userId, JOINED_AT, replacement))
                .isNotEqualTo(GlossaryHasher.scopedHash(senderId, JOINED_AT, original))
                .isNotEqualTo(GlossaryHasher.scopedHash(userId, JOINED_AT.plusSeconds(1), original));
    }

    @Test
    void cacheKeyChangesWithTargetLanguageAndGlossaryTerms() {
        TranslationMessage message = row("xin chào").toMessage();
        TranslationLanguage english = TranslationLanguage.of("en").orElseThrow();
        TranslationLanguage french = TranslationLanguage.of("fr").orElseThrow();
        TranslationPrompt englishPrompt = promptBuilder.build(message, english, List.of(), List.of(),
                properties.getContextMaxChars());
        TranslationPrompt frenchPrompt = promptBuilder.build(message, french, List.of(), List.of(),
                properties.getContextMaxChars());
        TranslationPrompt glossaryPrompt = promptBuilder.build(message, english, List.of(),
                List.of(new GlossaryTerm("NexaChat", null)), properties.getContextMaxChars());

        String englishKey = GlossaryHasher.scopedHash(userId, JOINED_AT, 0L, englishPrompt);
        String frenchKey = GlossaryHasher.scopedHash(userId, JOINED_AT, 0L, frenchPrompt);
        String glossaryKey = GlossaryHasher.scopedHash(userId, JOINED_AT, 0L, glossaryPrompt);

        assertThat(englishKey)
                .isNotEqualTo(frenchKey)
                .isNotEqualTo(glossaryKey);
        assertThat(glossaryKey).isNotEqualTo(GlossaryHasher.EMPTY_HASH);
    }

    @Test
    void cacheLookupAndSaveUseTheRowChangeVersion() {
        TargetRow versioned = new TargetRow(messageId, 42L, senderId, "Lan", "xin chào", 9L,
                Instant.parse("2026-11-16T09:00:00Z"), "TEXT", null, null, false);
        stubTarget(versioned);
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));

        service.translate(userId, messageId, "en");

        verify(cacheRepository).find(messageId, 9L, "en", scopedHash("xin chào"));
        verify(cacheRepository).save(eq(messageId), eq(9L), eq("en"),
                eq(scopedHash("xin chào")), any(), any(), anyInt(), eq(userId), eq(0L));
    }

    @Test
    public void aLegacyContextualCacheEntryCannotSatisfyTheNewRead() {
        stubTarget(row("xin chào"));
        when(cacheRepository.find(eq(messageId), eq(0L), eq("en"), anyString()))
                .thenAnswer(invocation -> GlossaryHasher.EMPTY_HASH.equals(invocation.getArgument(3))
                        ? Optional.of(new TranslationCacheRepository.CacheEntry("previous result", "vi", "m", "local"))
                        : Optional.empty());
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));

        TranslateResponse response = service.translate(userId, messageId, "en");

        assertThat(response.text()).isEqualTo("hello");
        assertThat(response.cached()).isFalse();
        verify(cacheRepository, never()).find(messageId, 0L, "en", GlossaryHasher.EMPTY_HASH);
    }

    @Test
    public void changedSourceIsRefusedAfterGenerationAndRefunded() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));
        when(cacheRepository.save(eq(messageId), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong()))
                .thenReturn(false);

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .isInstanceOfSatisfying(ApiException.class, error ->
                        assertThat(error.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND));
        verify(rateLimiter).refundOne(charge);
    }

    @Test
    public void resultIsRefusedWhenConsentChangesDuringTheCacheWrite() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));
        when(cacheRepository.save(eq(messageId), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong()))
                .thenAnswer(ignored -> {
                    when(consentRepository.isConsented(userId)).thenReturn(false);
                    return true;
                });

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED));
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository).delete(messageId, 0L, "en", scopedHash("xin chào"));
    }

    // ------------------------------------------------- provider & guards

    @Test
    public void consentRevokedDuringGenerationIsRefusedAndNotCached() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));
        // The entry check consents; the post-generation re-check sees the revoke.
        when(consentRepository.isConsented(userId)).thenReturn(true).thenReturn(false);

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED));
        verify(provider).translate(any(), any());
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
        // The revoke, not the caller's budget, pays for the refused generation.
        verify(rateLimiter).refundOne(charge);
    }

    @Test
    public void outboundPermissionRechecksSenderOptOutAndStopsLaterAttempts() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenAnswer(invocation -> {
            BooleanSupplier permitted = invocation.getArgument(1);
            assertThat(permitted.getAsBoolean()).isTrue();
            when(optOuts.optedOutUserIds(conversationId)).thenReturn(Set.of(senderId));
            assertThat(permitted.getAsBoolean()).isFalse();
            throw new TranslationUnavailableException("permission denied");
        });

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ApiErrorCode.AI_OPTED_OUT));
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(), any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    public void batchRejectsAContextThatChangedAfterItsProviderCall() {
        stubTarget(row("xin chào"));
        TranslationMessage neighbor = new TranslationMessage(UUID.randomUUID(), 1L, senderId, "Lan",
                "hẹn ngày mai", 0L, JOINED_AT);
        when(contextRepository.findContextBefore(eq(conversationId), eq(42L), eq(JOINED_AT), anyInt(), anyInt()))
                .thenReturn(List.of(neighbor));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge);
        when(provider.translate(any(), any())).thenAnswer(invocation -> {
            BooleanSupplier permitted = invocation.getArgument(1);
            assertThat(permitted.getAsBoolean()).isTrue();
            when(contextRepository.findContextBefore(eq(conversationId), eq(42L), eq(JOINED_AT), anyInt(), anyInt()))
                    .thenReturn(List.of());
            return completion("hello", "vi");
        });

        assertThat(service.translateBatch(userId, conversationId, List.of(messageId), "en"))
                .singleElement().satisfies(item -> {
                    assertThat(item.error()).isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE.getCode());
                    assertThat(item.text()).isNull();
                });
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(), any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    public void missingConsentIsRefused() {
        stubTarget(row("xin chào"));
        when(consentRepository.isConsented(userId)).thenReturn(false);

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED));
        verify(provider, never()).translate(any(), any());
        verify(rateLimiter, never()).consumeOne(any());
        verify(rateLimiter, never()).refundOne(any());
    }

    @Test
    public void rateLimitExceededRejectsBeforeProvider() {
        stubTarget(row("xin chào"));
        doThrow(ApiException.of(ApiErrorCode.RATE_LIMITED, "limited"))
                .when(rateLimiter).consumeOne(userId);

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.RATE_LIMITED));
        verify(provider, never()).translate(any(), any());
        // A refused consume spends nothing, so there is nothing to refund.
        verify(rateLimiter, never()).refundOne(any());
    }

    @Test
    public void providerFailureMapsToUnavailableAndRefundsTheToken() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenThrow(new TranslationUnavailableException("down"));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE));
        // The token bought no generation, so it goes back to the budget.
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    public void unusableProviderOutputMapsToUnavailableAndRefundsTheToken() {
        stubTarget(row("xin chào các bạn"));
        when(provider.translate(any(), any())).thenReturn(
                new TranslationProvider.ProviderCompletion("not json", "m", "cloud"));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE));
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    public void blankCompletionIsUnavailableRefundedAndNotCached() {
        stubTarget(row("xin chào các bạn"));
        when(provider.translate(any(), any())).thenReturn(
                new TranslationProvider.ProviderCompletion("   \t\n", "m", "cloud"));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE));
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    public void whitespaceOnlyTranslationTextIsNeverCached() {
        stubTarget(row("xin chào"));
        // Non-breaking spaces slip past String.isBlank(); the validator must
        // still refuse to return or cache a translation that carries no text.
        when(provider.translate(any(), any())).thenReturn(
                new TranslationProvider.ProviderCompletion(
                        "{\"text\":\"\\u00A0\",\"source_lang\":\"vi\"}", "m", "cloud"));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE));
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    void sameLanguageShortcutStillRefusesOptedOutSender() {
        stubTarget(row("Xin chào các bạn, hôm nay đẹp trời"));
        when(optOuts.optedOutUserIds(conversationId)).thenReturn(Set.of(senderId));

        assertThatThrownBy(() -> service.translate(userId, messageId, "vi"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.AI_OPTED_OUT));
        verify(provider, never()).translate(any(), any());
    }

    @Test
    public void sameLanguageSkipsProviderAndRateLimit() {
        stubTarget(row("Xin chào các bạn, hôm nay đẹp trời"));

        TranslateResponse response = service.translate(userId, messageId, "vi");

        assertThat(response.text()).isEqualTo("Xin chào các bạn, hôm nay đẹp trời");
        assertThat(response.sourceLang()).isEqualTo("vi");
        verify(provider, never()).translate(any(), any());
        verify(rateLimiter, never()).consumeOne(any());
    }

    @Test
    public void emojiOnlyContentShortCircuits() {
        stubTarget(row("🎉🎊✨"));

        TranslateResponse response = service.translate(userId, messageId, "fr");

        assertThat(response.text()).isEqualTo("🎉🎊✨");
        verify(provider, never()).translate(any(), any());
    }

    @Test
    public void vietnameseSourceTranslatedToEnglish() {
        stubTarget(row("tối nay ăn gì"));
        when(provider.translate(any(), any())).thenReturn(completion("what's for dinner", "vi"));

        TranslateResponse response = service.translate(userId, messageId, "en");

        assertThat(response.text()).isEqualTo("what's for dinner");
        assertThat(response.sourceLang()).isEqualTo("vi");
        verify(rateLimiter).consumeOne(userId);
    }

    // ------------------------------------------------------------- batch

    @Test
    public void batchMixesHitsRefusalsAndGenerations() {
        UUID cached = UUID.randomUUID();
        UUID deleted = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        when(contextRepository.findTargets(eq(conversationId), any()))
                .thenReturn(List.of(
                        new TargetRow(cached, 1L, senderId, "A", "xin chào", 0L, created, "TEXT", null, null, false),
                        new TargetRow(deleted, 2L, senderId, "A", "bye", 0L, created, "TEXT",
                                Instant.parse("2026-11-16T09:30:00Z"), null, false),
                        new TargetRow(fresh, 3L, senderId, "A", "tối nay", 0L, created, "TEXT", null, null, false)));
        when(cacheRepository.find(eq(cached), anyLong(), eq("en"), anyString()))
                .thenReturn(Optional.of(new TranslationCacheRepository.CacheEntry(
                        "hello", "vi", "m", "cloud")));
        when(provider.translate(any(), any())).thenReturn(completion("tonight", "vi"));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge);

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(cached, deleted, fresh), "en");

        assertThat(results).hasSize(3);
        assertThat(results.get(0).messageId()).isEqualTo(cached);
        assertThat(results.get(0).cached()).isTrue();
        assertThat(results.get(1).error()).isEqualTo(ApiErrorCode.MESSAGE_DELETED.getCode());
        assertThat(results.get(2).text()).isEqualTo("tonight");
        verify(provider).translate(any(), any());
    }

    @Test
    public void batchDoesNotReturnGeneratedTextForAnObsoleteSource() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge);
        when(cacheRepository.save(eq(messageId), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong()))
                .thenReturn(false);

        assertThat(service.translateBatch(userId, conversationId, List.of(messageId), "en"))
                .singleElement().satisfies(item -> {
                    assertThat(item.messageId()).isEqualTo(messageId);
                    assertThat(item.error()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND.getCode());
                    assertThat(item.text()).isNull();
                });
        verify(rateLimiter).refundOne(charge);
    }

    @Test
    public void batchRechecksShortcutsBeforeAndAfterItsSlowItem() {
        UUID staleEarlier = UUID.randomUUID();
        UUID stillVisible = UUID.randomUUID();
        UUID staleLater = UUID.randomUUID();
        Instant createdAt = JOINED_AT.plusSeconds(1);
        List<TargetRow> rows = List.of(
                new TargetRow(staleEarlier, 1L, senderId, "Lan", "42", 0L, createdAt, "TEXT", null, null, false),
                new TargetRow(stillVisible, 2L, senderId, "Lan", "43", 0L, createdAt, "TEXT", null, null, false),
                row("xin chào"),
                new TargetRow(staleLater, 43L, senderId, "Lan", "44", 0L, createdAt, "TEXT", null, null, false));
        AtomicReference<Set<UUID>> removed = new AtomicReference<>(Set.of());
        when(contextRepository.findTargets(eq(conversationId), any())).thenAnswer(invocation -> {
            List<UUID> requested = invocation.getArgument(1);
            return rows.stream().filter(target -> requested.contains(target.id())
                    && !removed.get().contains(target.id())).toList();
        });
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge);
        when(provider.translate(any(), any())).thenAnswer(invocation -> {
            removed.set(Set.of(staleEarlier, staleLater));
            return completion("hello", "vi");
        });

        List<TranslateBatchItem> result = service.translateBatch(
                userId, conversationId, List.of(staleEarlier, stillVisible, messageId, staleLater), "en");

        assertThat(result).extracting(TranslateBatchItem::text).containsExactly(null, "43", "hello", null);
        assertThat(result).extracting(TranslateBatchItem::error).containsExactly(
                ApiErrorCode.MESSAGE_NOT_FOUND.getCode(), null, null, ApiErrorCode.MESSAGE_NOT_FOUND.getCode());
        verify(provider).translate(any(), any());
        verify(rateLimiter, never()).refundOne(charge);
    }

    @Test
    void batchDeduplicatesRepeatedIdsInFirstSeenOrder() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        List<TargetRow> rows = List.of(
                new TargetRow(first, 1L, senderId, "A", "42", 0L, created, "TEXT", null, null, false),
                new TargetRow(second, 2L, senderId, "A", "43", 0L, created, "TEXT", null, null, false));
        when(contextRepository.findTargets(eq(conversationId), any())).thenAnswer(invocation -> {
            List<UUID> requested = invocation.getArgument(1);
            return rows.stream().filter(target -> requested.contains(target.id())).toList();
        });

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(first, second, first), "en");

        assertThat(results).extracting(TranslateBatchItem::messageId).containsExactly(first, second);
        assertThat(results).extracting(TranslateBatchItem::text).containsExactly("42", "43");
        verify(contextRepository).findTargets(conversationId, List.of(first, second));
        verify(provider, never()).translate(any(), any());
        verify(rateLimiter, never()).consumeOne(any());
        verify(rateLimiter, never()).tryConsumeOne(any());
    }

    @Test
    void batchReportsEncryptedAndOptedOutItemsWithTypedErrors() {
        UUID encrypted = UUID.randomUUID();
        UUID optedOut = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        List<TargetRow> rows = List.of(
                new TargetRow(encrypted, 1L, senderId, "A", "secret", 0L, created, "TEXT", null, "SIGNAL", false),
                new TargetRow(optedOut, 2L, senderId, "A", "hello", 0L, created, "TEXT", null, null, false));
        when(contextRepository.findTargets(eq(conversationId), any())).thenAnswer(invocation -> {
            List<UUID> requested = invocation.getArgument(1);
            return rows.stream().filter(target -> requested.contains(target.id())).toList();
        });
        when(optOuts.optedOutUserIds(conversationId)).thenReturn(Set.of(senderId));

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(encrypted, optedOut), "en");

        assertThat(results).hasSize(2);
        assertThat(results.get(0).error()).isEqualTo(ApiErrorCode.E2EE_AI_UNAVAILABLE.getCode());
        assertThat(results.get(1).error()).isEqualTo(ApiErrorCode.AI_OPTED_OUT.getCode());
        verify(provider, never()).translate(any(), any());
        verify(rateLimiter, never()).tryConsumeOne(any());
    }

    @Test
    public void batchStopsConsumingAfterRateLimit() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        when(contextRepository.findTargets(eq(conversationId), any()))
                .thenReturn(List.of(
                        new TargetRow(a, 1L, senderId, "A", "tối nay", 0L, created, "TEXT", null, null, false),
                        new TargetRow(b, 2L, senderId, "A", "mai nhé", 0L, created, "TEXT", null, null, false)));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(null);
        lenient().when(provider.translate(any(), any())).thenReturn(completion("x", "vi"));

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(a, b), "en");
        verify(rateLimiter, times(1)).tryConsumeOne(userId);

        assertThat(results).allSatisfy(item -> assertThat(item.error())
                .isEqualTo(ApiErrorCode.RATE_LIMITED.getCode()));
        verify(provider, never()).translate(any(), any());
        // A refused consume spends nothing, so there is nothing to refund.
        verify(rateLimiter, never()).refundOne(any());
    }

    @Test
    public void batchRefusesSuppressedItemForNonSender() {
        UUID suppressed = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        when(contextRepository.findTargets(eq(conversationId), any()))
                .thenReturn(List.of(new TargetRow(suppressed, 1L, senderId, "A", "blocked secret", 0L,
                        created, "TEXT", null, null, true)));

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(suppressed), "en");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).messageId()).isEqualTo(suppressed);
        assertThat(results.get(0).error()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND.getCode());
        verify(provider, never()).translate(any(), any());
    }

    @Test
    public void batchWithoutConsentReturnsConsentErrorPerItem() {
        UUID a = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        when(contextRepository.findTargets(eq(conversationId), any()))
                .thenReturn(List.of(
                        new TargetRow(a, 1L, senderId, "A", "tối nay", 0L, created, "TEXT", null, null, false)));
        when(consentRepository.isConsented(userId)).thenReturn(false);

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(a), "en");

        assertThat(results.get(0).error()).isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED.getCode());
        verify(rateLimiter, never()).tryConsumeOne(any());
        verify(rateLimiter, never()).refundOne(any());
    }

    @Test
    public void batchConsentRevokedDuringGenerationRefusesSkipsCacheAndStopsTheBatch() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        when(contextRepository.findTargets(eq(conversationId), any()))
                .thenReturn(List.of(
                        new TargetRow(a, 1L, senderId, "A", "tối nay", 0L, created, "TEXT", null, null, false),
                        new TargetRow(b, 2L, senderId, "A", "mai nhé", 0L, created, "TEXT", null, null, false)));
        when(provider.translate(any(), any())).thenReturn(completion("tonight", "vi"));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge);
        // Item a's entry check consents and its post-generation re-check sees
        // the revoke; item b's own per-item entry check then refuses without
        // consuming a token or contacting the provider.
        when(consentRepository.isConsented(userId)).thenReturn(true).thenReturn(false);

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(a, b), "en");

        assertThat(results).allSatisfy(item -> assertThat(item.error())
                .isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED.getCode()));
        verify(provider, times(1)).translate(any(), any());
        verify(rateLimiter, times(1)).tryConsumeOne(userId);
        // Only item a consumed; its token is refunded because the revoke won.
        verify(rateLimiter, times(1)).refundOne(charge);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    void batchPostSaveConsentRefusalDeletesTheJustSavedRowAndRefunds() {
        stubTarget(row("xin chào"));
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge);
        when(cacheRepository.save(eq(messageId), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong()))
                .thenAnswer(ignored -> {
                    // The per-item pre-save check consented; the batch-final check sees the revoke.
                    when(consentRepository.isConsented(userId)).thenReturn(false);
                    return true;
                });

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(messageId), "en");

        assertThat(results).singleElement().satisfies(item -> {
            assertThat(item.error()).isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED.getCode());
            assertThat(item.text()).isNull();
        });
        verify(rateLimiter).refundOne(charge);
        verify(cacheRepository).delete(messageId, 0L, "en", scopedHash("xin chào"));
    }

    @Test
    public void batchProviderFailureRefundsEveryConsumedToken() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-16T09:00:00Z");
        when(contextRepository.findTargets(eq(conversationId), any()))
                .thenReturn(List.of(
                        new TargetRow(a, 1L, senderId, "A", "tối nay", 0L, created, "TEXT", null, null, false),
                        new TargetRow(b, 2L, senderId, "A", "mai nhé", 0L, created, "TEXT", null, null, false)));
        TranslateRateLimiter.Charge later = new TranslateRateLimiter.Charge(userId,
                Instant.parse("2026-11-16T10:01:00Z"), Instant.parse("2026-11-16T00:00:00Z"));
        when(rateLimiter.tryConsumeOne(userId)).thenReturn(charge, later);
        when(provider.translate(any(), any())).thenThrow(new TranslationUnavailableException("down"));

        List<TranslateBatchItem> results = service.translateBatch(
                userId, conversationId, List.of(a, b), "en");

        assertThat(results).allSatisfy(item -> assertThat(item.error())
                .isEqualTo(ApiErrorCode.TRANSLATION_UNAVAILABLE.getCode()));
        verify(provider, times(2)).translate(any(), any());
        // Every consumed token is returned: a failed generation bills no one.
        verify(rateLimiter).refundOne(charge);
        verify(rateLimiter).refundOne(later);
        verify(cacheRepository, never()).save(any(), anyLong(), anyString(), anyString(),
                any(), any(), anyInt(), any(), anyLong());
    }

    @Test
    public void batchRejectsNonMember() {
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.translateBatch(userId, conversationId,
                List.of(messageId), "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.NOT_MEMBER));
    }

    @Test
    public void batchRefusesE2eeConversation() {
        when(conversation.isE2eeEnabled()).thenReturn(true);

        assertThatThrownBy(() -> service.translateBatch(userId, conversationId,
                List.of(messageId), "en"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.E2EE_AI_UNAVAILABLE));
    }

    // ---------------------------------------------------------- glossary

    @Test
    public void glossaryReplaceDedupesAndTrims() {
        TranslationGlossaryResponse response = service.replaceGlossary(userId, conversationId,
                List.of(new GlossaryTermDto("  NexaChat  ", null),
                        new GlossaryTermDto("nexachat", "NexaChat"),
                        new GlossaryTermDto("sếp", "boss")));

        assertThat(response.terms()).hasSize(2);
        // Case-insensitive dedupe, last entry wins (position kept).
        verify(glossaryRepository).replaceTerms(eq(conversationId), eq(userId),
                eq(List.of(new GlossaryTerm("nexachat", "NexaChat"),
                        new GlossaryTerm("sếp", "boss"))));
    }

    @Test
    public void glossaryRejectsBlankTerm() {
        assertThatThrownBy(() -> service.replaceGlossary(userId, conversationId,
                List.of(new GlossaryTermDto("   ", "x"))))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));
    }

    @Test
    public void glossaryHashChangesWithTerms() {
        String a = GlossaryHasher.hash(List.of(new GlossaryTerm("a", "b")));
        String b = GlossaryHasher.hash(List.of(new GlossaryTerm("a", "c")));
        assertThat(a).isNotEqualTo(b);
        assertThat(GlossaryHasher.hash(List.of())).isEqualTo(GlossaryHasher.EMPTY_HASH);
    }

    @Test
    public void glossaryRequiresMembership() {
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getGlossary(userId, conversationId))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.NOT_MEMBER));
    }

    // -------------------------------------------------------------- prefs

    @Test
    public void prefsDefaultWhenUnset() {
        when(prefsRepository.find(conversationId, userId)).thenReturn(Optional.empty());

        var response = service.getPrefs(userId, conversationId);

        assertThat(response.autoTranslate()).isFalse();
        assertThat(response.targetLang()).isNull();
    }

    @Test
    public void prefsUpdateValidatesLanguage() {
        assertThatThrownBy(() -> service.updatePrefs(userId, conversationId, true, "klingon"))
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCode.TRANSLATION_UNSUPPORTED));
    }

    @Test
    public void prefsUpdatePersists() {
        var response = service.updatePrefs(userId, conversationId, true, "EN");

        assertThat(response.autoTranslate()).isTrue();
        assertThat(response.targetLang()).isEqualTo("en");
        verify(prefsRepository).upsert(conversationId, userId, true, "en");
    }

    // --------------------------------------------------------- script detection

    @Test
    public void looksLikeLanguageDistinguishesVietnameseFromWesternLatinAndRejectsMixedScripts() {
        assertThat(TranslateService.looksLikeLanguage("Xin chào bạn", "vi")).isTrue();
        assertThat(TranslateService.looksLikeLanguage("Hôm nay họp lúc 5h", "vi")).isTrue();
        assertThat(TranslateService.looksLikeLanguage("Được rồi", "vi")).isTrue();
        // Foreign text carrying Vietnamese proper nouns must NOT short-circuit Vietnamese translation (AI-4).
        assertThat(TranslateService.looksLikeLanguage("Meet Dũng at 5pm", "vi")).isFalse();
        assertThat(TranslateService.looksLikeLanguage("Send the report to Thảo in Đà Nẵng", "vi")).isFalse();
        // Shared French/Spanish/Portuguese accents must NOT short-circuit Vietnamese.
        assertThat(TranslateService.looksLikeLanguage("café crème naïve", "vi")).isFalse();
        assertThat(TranslateService.looksLikeLanguage("¿Cómo estás?", "vi")).isFalse();
        // Pure English words inside mixed Vietnamese fall back when non-Latin or unaccented check applies:
        assertThat(TranslateService.looksLikeLanguage("你好 Hello", "zh")).isFalse();
        assertThat(TranslateService.looksLikeLanguage("Xin chào 你好", "vi")).isFalse();
        assertThat(TranslateService.looksLikeLanguage("안녕하세요 Hello", "ko")).isFalse();
    }

    @Test
    public void revokedConsentCannotReadCachedLlmTranslationAndEpochBumpMissesOldCache() {
        stubTarget(row("xin chào"));
        TranslationPrompt prompt = promptBuilder.build(row("xin chào").toMessage(),
                TranslationLanguage.of("en").orElseThrow(), List.of(), List.of(), properties.getContextMaxChars());
        String epoch1Key = GlossaryHasher.scopedHash(userId, JOINED_AT, 1L, prompt);
        String epoch2Key = GlossaryHasher.scopedHash(userId, JOINED_AT, 2L, prompt);
        assertThat(epoch1Key).isNotEqualTo(epoch2Key);

        when(consentRepository.snapshot(userId))
                .thenReturn(new SummaryConsentRepository.ConsentSnapshot(false, 1L));
        when(cacheRepository.find(eq(messageId), eq(0L), eq("en"), eq(epoch1Key)))
                .thenReturn(Optional.of(new TranslationCacheRepository.CacheEntry(
                        "hello", "vi", "gemini-flash", "cloud")));

        assertThatThrownBy(() -> service.translate(userId, messageId, "en"))
                .isInstanceOfSatisfying(ApiException.class,
                        err -> assertThat(err.getCode()).isEqualTo(ApiErrorCode.AI_CONSENT_REQUIRED));

        when(consentRepository.snapshot(userId))
                .thenReturn(new SummaryConsentRepository.ConsentSnapshot(true, 2L));
        when(cacheRepository.find(eq(messageId), eq(0L), eq("en"), eq(epoch2Key)))
                .thenReturn(Optional.empty());
        when(provider.translate(any(), any())).thenReturn(completion("hello", "vi"));

        TranslateResponse regenerated = service.translate(userId, messageId, "en");
        assertThat(regenerated.cached()).isFalse();
        verify(cacheRepository).save(eq(messageId), eq(0L), eq("en"), eq(epoch2Key),
                any(), any(), anyInt(), eq(userId), eq(2L));
    }

    @Test
    public void validatingProviderPassesValidatorPredicateThroughRunProvider() {
        ValidatingTranslationProvider validatingProvider = mock(ValidatingTranslationProvider.class);
        TranslateService validatingService = new TranslateService(
                conversationRepository, memberRepository, messageRepository, contextRepository,
                glossaryRepository, cacheRepository, prefsRepository, optOuts, consentRepository,
                rateLimiter, promptBuilder, outputValidator, validatingProvider, metrics, properties, clock);
        stubTarget(row("xin chào"));
        when(validatingProvider.translate(any(), any(), any())).thenAnswer(invocation -> {
            java.util.function.Predicate<String> validCheck = invocation.getArgument(2);
            assertThat(validCheck.test("not json")).isFalse();
            assertThat(validCheck.test("{\"text\":\"hello\",\"source_lang\":\"vi\"}")).isTrue();
            return completion("hello", "vi");
        });

        TranslateResponse response = validatingService.translate(userId, messageId, "en");
        assertThat(response.text()).isEqualTo("hello");
    }
}

