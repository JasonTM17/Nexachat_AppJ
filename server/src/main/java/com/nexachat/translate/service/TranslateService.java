package com.nexachat.translate.service;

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
import com.nexachat.summary.llm.support.AiTokenBudgetTracker;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import com.nexachat.translate.repository.TranslationContextRepository.TargetRow;
import com.nexachat.translate.repository.TranslationGlossaryRepository.GlossaryTerm;
import com.nexachat.translate.dto.GlossaryTermDto;
import com.nexachat.translate.dto.TranslateBatchItem;
import com.nexachat.translate.dto.TranslateBatchResult;
import com.nexachat.translate.dto.TranslatePrefsResponse;
import com.nexachat.translate.dto.TranslateResponse;
import com.nexachat.translate.dto.TranslationGlossaryResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.exception.TranslationUnavailableException;
import com.nexachat.translate.model.TranslationLanguage;
import com.nexachat.translate.model.TranslationMessage;
import com.nexachat.translate.model.TranslationOutput;
import com.nexachat.translate.model.TranslationPrompt;
import com.nexachat.translate.repository.ConversationTranslatePrefsRepository;
import com.nexachat.translate.repository.TranslationCacheRepository;
import com.nexachat.translate.repository.TranslationContextRepository;
import com.nexachat.translate.repository.TranslationGlossaryRepository;
import com.nexachat.translate.support.GlossaryHasher;
import com.nexachat.translate.support.TranslationOutputValidator;
import com.nexachat.translate.support.TranslationPromptBuilder;
/**
 * Message translation use cases: membership-checked single and batch
 * translation grounded in recent conversation context and the caller's
 * glossary, plus the glossary and auto-translate preference endpoints.
 *
 * <p>Privacy contract: a message reaches an external provider only when the
 * caller is a member with AI consent, the sender has not opted out of AI for
 * the conversation, and the message is plain text that predates neither the
 * member's admission nor encryption. Cache hits never consume rate-limit
 * tokens and never contact a provider. A token spent on a request that
 * produced no translation — a provider failure, a rejected output, or a
 * consent revoke that wins the post-generation race — is refunded.
 */
@Service
@Profile("!test")
public class TranslateService {

    private static final Logger log = LoggerFactory.getLogger(TranslateService.class);

    private static final Pattern NO_LETTERS = Pattern.compile("^[^\\p{L}]*$");
    private static final Pattern LETTER_WORD = Pattern.compile("\\p{L}+");
    // Uniquely Vietnamese glyphs (đ/ă/ơ/ư and stacked/hook/dot-below tone vowels) — excludes accents
    // shared by French, Spanish, or Portuguese (áàéèíìóòúùâêîôûãõç) so those texts still translate.
    private static final Pattern VIETNAMESE_UNIQUE = Pattern.compile(
            "[ăđơưĂĐƠƯảãạấầẩẫậắằẳẵặẻẽẹếềểễệỉĩịỏõọốồổỗộớờởỡợủũụứừửữựỳỷỹỵ"
                    + "ẢÃẠẤẦẨẪẬẮẰẲẴẶẺẼẸẾỀỂỄỆỈĨỊỎÕỌỐỒỔỖỘỚỜỞỠỢỦŨỤỨỪỬỮỰỲỶỸỴ]"
                    .replace("ã", "").replace("Ã", "").replace("õ", "").replace("Õ", ""));
    private static final Pattern LATIN_LETTER = Pattern.compile("\\p{IsLatin}");
    private static final Pattern HANGUL = Pattern.compile("\\p{IsHangul}");
    private static final Pattern CYRILLIC = Pattern.compile("\\p{IsCyrillic}");
    private static final Pattern ARABIC = Pattern.compile("\\p{IsArabic}");
    private static final Pattern THAI = Pattern.compile("\\p{IsThai}");
    private static final Pattern DEVANAGARI = Pattern.compile("\\p{IsDevanagari}");
    private static final Pattern KANA = Pattern.compile("[\\p{IsHiragana}\\p{IsKatakana}]");
    private static final Pattern CJK = Pattern.compile("\\p{IsHan}");
    private static final Pattern NON_LATIN_SCRIPT = Pattern.compile(
            "[\\p{IsHangul}\\p{IsCyrillic}\\p{IsArabic}\\p{IsThai}\\p{IsDevanagari}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHan}]");

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final TranslationContextRepository contextRepository;
    private final TranslationGlossaryRepository glossaryRepository;
    private final TranslationCacheRepository cacheRepository;
    private final ConversationTranslatePrefsRepository prefsRepository;
    private final ConversationAiOptOuts aiOptOuts;
    private final SummaryConsentRepository consentRepository;
    private final TranslateRateLimiter rateLimiter;
    private final TranslationPromptBuilder promptBuilder;
    private final TranslationOutputValidator outputValidator;
    private final TranslationProvider provider;
    private final ObservabilityMetrics metrics;
    private final TranslateProperties properties;
    private final Clock clock;
    private final HardeningP6Properties p6Properties;
    private final AiTokenBudgetTracker tokenBudget;

    public TranslateService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            MessageRepository messageRepository,
            TranslationContextRepository contextRepository,
            TranslationGlossaryRepository glossaryRepository,
            TranslationCacheRepository cacheRepository,
            ConversationTranslatePrefsRepository prefsRepository,
            ConversationAiOptOuts aiOptOuts,
            SummaryConsentRepository consentRepository,
            TranslateRateLimiter rateLimiter,
            TranslationPromptBuilder promptBuilder,
            TranslationOutputValidator outputValidator,
            TranslationProvider provider,
            ObservabilityMetrics metrics,
            TranslateProperties properties,
            Clock clock) {
        this(conversationRepository, memberRepository, messageRepository, contextRepository,
                glossaryRepository, cacheRepository, prefsRepository, aiOptOuts, consentRepository,
                rateLimiter, promptBuilder, outputValidator, provider, metrics, properties, clock,
                new HardeningP6Properties(), null);
    }

    @Autowired
    public TranslateService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            MessageRepository messageRepository,
            TranslationContextRepository contextRepository,
            TranslationGlossaryRepository glossaryRepository,
            TranslationCacheRepository cacheRepository,
            ConversationTranslatePrefsRepository prefsRepository,
            ConversationAiOptOuts aiOptOuts,
            SummaryConsentRepository consentRepository,
            TranslateRateLimiter rateLimiter,
            TranslationPromptBuilder promptBuilder,
            TranslationOutputValidator outputValidator,
            TranslationProvider provider,
            ObservabilityMetrics metrics,
            TranslateProperties properties,
            Clock clock,
            ObjectProvider<HardeningP6Properties> p6PropertiesProvider,
            ObjectProvider<AiTokenBudgetTracker> tokenBudgetProvider) {
        this(conversationRepository, memberRepository, messageRepository, contextRepository,
                glossaryRepository, cacheRepository, prefsRepository, aiOptOuts, consentRepository,
                rateLimiter, promptBuilder, outputValidator, provider, metrics, properties, clock,
                p6PropertiesProvider != null ? p6PropertiesProvider.getIfAvailable(HardeningP6Properties::new) : new HardeningP6Properties(),
                tokenBudgetProvider != null ? tokenBudgetProvider.getIfAvailable() : null);
    }

    public TranslateService(
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            MessageRepository messageRepository,
            TranslationContextRepository contextRepository,
            TranslationGlossaryRepository glossaryRepository,
            TranslationCacheRepository cacheRepository,
            ConversationTranslatePrefsRepository prefsRepository,
            ConversationAiOptOuts aiOptOuts,
            SummaryConsentRepository consentRepository,
            TranslateRateLimiter rateLimiter,
            TranslationPromptBuilder promptBuilder,
            TranslationOutputValidator outputValidator,
            TranslationProvider provider,
            ObservabilityMetrics metrics,
            TranslateProperties properties,
            Clock clock,
            HardeningP6Properties p6Properties,
            AiTokenBudgetTracker tokenBudget) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.contextRepository = contextRepository;
        this.glossaryRepository = glossaryRepository;
        this.cacheRepository = cacheRepository;
        this.prefsRepository = prefsRepository;
        this.aiOptOuts = aiOptOuts;
        this.consentRepository = consentRepository;
        this.rateLimiter = rateLimiter;
        this.promptBuilder = promptBuilder;
        this.outputValidator = outputValidator;
        this.provider = provider;
        this.metrics = metrics;
        this.properties = properties;
        this.clock = clock;
        this.p6Properties = p6Properties == null ? new HardeningP6Properties() : p6Properties;
        this.tokenBudget = tokenBudget;
    }

    // ------------------------------------------------------------------
    // Single-message translate
    // ------------------------------------------------------------------

    // Deliberately NOT @Transactional, like the summary lane: the provider
    // chain is a blocking external HTTP call, and a transaction here would pin
    // a pooled connection (10 in prod, 5 on Render) for up to the combined
    // LLM timeouts. Reads run per-statement under READ COMMITTED exactly as
    // they did inside one transaction; the cache write is atomic in its own
    // transaction on TranslationCacheRepository.save.
    public TranslateResponse translate(UUID userId, UUID messageId, String targetLangCode) {
        TranslationLanguage target = requireTargetLanguage(targetLangCode);
        UUID conversationId = messageRepository.findConversationIdById(messageId).orElse(null);
        Conversation conversation = conversationId == null
                ? null
                : conversationRepository.findById(conversationId).orElse(null);
        ConversationMember member = conversation == null
                ? null
                : memberRepository.findByConversation_IdAndUser_Id(conversationId, userId).orElse(null);
        // Probe-safe 404 before membership/E2EE differences so callers outside a
        // conversation cannot enumerate valid foreign message UUIDs (AI-13).
        if (member == null) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }
        refuseE2ee(conversation);

        List<TargetRow> rows = contextRepository.findTargets(conversationId, List.of(messageId));
        TargetRow row = rows.isEmpty() ? null : rows.get(0);
        Set<UUID> optedOut = aiOptOuts.optedOutUserIds(conversationId);
        ApiErrorCode refusal = refusalFor(row, member, optedOut, userId);
        if (refusal != null) {
            metrics.recordTranslateRequest("REFUSED", "none");
            throw ApiException.of(refusal, refusalMessage(refusal));
        }
        TranslationMessage message = row.toMessage();
        String content = message.content();
        Optional<String> shortcut = sameLanguageShortcut(content, target);
        if (shortcut.isPresent()) {
            metrics.recordTranslateRequest("SHORT_CIRCUIT", "none");
            return new TranslateResponse(shortcut.get(), target.code(), target.code(), false, null);
        }
        SummaryConsentRepository.ConsentSnapshot consent = consentState(userId);
        SourceScope scope = new SourceScope(conversationId, userId, member.getJoinedAt(), message, target);
        TranslationPrompt prompt = loadPrompt(scope);
        String scopeHash = GlossaryHasher.scopedHash(userId, scope.joinedAt(), consent.epoch(), prompt);
        Optional<TranslationCacheRepository.CacheEntry> cached = cacheRepository.find(
                messageId, row.changeVersion(), target.code(), scopeHash);
        if (cached.isPresent()) {
            ApiErrorCode denial = currentRefusal(scope, prompt, true);
            if (denial != null) {
                metrics.recordTranslateRequest("REFUSED", "none");
                throw translationFailure(denial);
            }
            metrics.recordTranslateRequest("CACHE", "none");
            return new TranslateResponse(cached.get().translatedText(),
                    cached.get().sourceLang(), target.code(), true, cached.get().model());
        }
        if (!consent.consented()) {
            metrics.recordTranslateRequest("REFUSED", "none");
            throw ApiException.of(ApiErrorCode.AI_CONSENT_REQUIRED,
                    "External AI consent is required to translate messages");
        }
        if (tokenBudget != null) {
            tokenBudget.checkBudget(userId);
        }
        TranslateRateLimiter.Charge charge = rateLimiter.consumeOne(userId);
        Generation generation = runProvider(scope, prompt, charge);
        String text = target.code().equals(generation.output().sourceLang())
                ? content : generation.output().text();
        ApiErrorCode preSaveDenial = currentRefusal(scope, prompt, true);
        if (preSaveDenial != null) {
            rateLimiter.refundOne(charge);
            metrics.recordTranslateRequest("REFUSED", "none");
            throw translationFailure(preSaveDenial);
        }
        boolean saved = cacheRepository.save(messageId, row.changeVersion(), target.code(), scopeHash,
                new TranslationCacheRepository.CacheEntry(text, generation.output().sourceLang(),
                        generation.model(), generation.providerLabel()),
                expiresAt(), properties.getCacheMaxLangsPerMessage(), userId, consent.epoch());
        if (!saved) {
            rateLimiter.refundOne(charge);
            metrics.recordTranslateRequest("REFUSED", "none");
            ApiErrorCode postDenial = currentRefusal(scope, prompt, true);
            if (postDenial != null) {
                throw translationFailure(postDenial);
            }
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message changed or is no longer available");
        }
        ApiErrorCode denial = currentRefusal(scope, prompt, true);
        if (denial != null) {
            rateLimiter.refundOne(charge);
            discardCachedTranslation(messageId, row.changeVersion(), target.code(), scopeHash);
            metrics.recordTranslateRequest("REFUSED", "none");
            throw translationFailure(denial);
        }
        metrics.recordTranslateRequest("GENERATE", generation.providerLabel());
        return new TranslateResponse(text, generation.output().sourceLang(), target.code(),
                false, generation.model());
    }

    // ------------------------------------------------------------------
    // Batch translate (auto-translate)
    // ------------------------------------------------------------------

    // Not @Transactional for the same reason as translate: one batch can make
    // up to batchMaxMessages sequential provider calls, so a transaction here
    // would pin a pooled connection for the whole chain. Each cache write is
    // atomic in its own transaction on TranslationCacheRepository.save.
    public List<TranslateBatchItem> translateBatch(
            UUID userId, UUID conversationId, List<UUID> messageIds, String targetLangCode) {
        return translateBatchResult(userId, conversationId, messageIds, targetLangCode).results();
    }

    public TranslateBatchResult translateBatchResult(
            UUID userId, UUID conversationId, List<UUID> messageIds, String targetLangCode) {
        return translateBatchResult(userId, conversationId, messageIds, targetLangCode,
                p6Properties.getTranslateBatchDeadlineMs());
    }

    public TranslateBatchResult translateBatchResult(
            UUID userId, UUID conversationId, List<UUID> messageIds, String targetLangCode, long deadlineMs) {
        TranslationLanguage target = requireTargetLanguage(targetLangCode);
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND,
                        "Conversation not found"));
        ConversationMember member = requireMember(conversationId, userId);
        refuseE2ee(conversation);

        // Distinct ids, request order preserved; callers may repeat ids.
        List<UUID> ids = new ArrayList<>(new LinkedHashSet<>(messageIds));
        int maxItems = Math.min(properties.getBatchMaxMessages(), Math.max(1, p6Properties.getTranslateBatchMaxItems()));
        if (ids.size() > maxItems) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "At most " + maxItems + " messages per batch");
        }
        Map<UUID, TargetRow> rows = new LinkedHashMap<>();
        for (TargetRow row : contextRepository.findTargets(conversationId, ids)) {
            rows.put(row.id(), row);
        }
        Set<UUID> optedOut = aiOptOuts.optedOutUserIds(conversationId);
        boolean rateLimited = false;
        boolean partial = false;
        long startedNanos = System.nanoTime();
        long deadlineBudgetNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(Math.max(1L, deadlineMs));

        List<TranslateBatchItem> items = new ArrayList<>(ids.size());
        Map<UUID, BatchSuccess> successes = new LinkedHashMap<>();
        for (int position = 0; position < ids.size(); position++) {
            UUID id = ids.get(position);
            if (System.nanoTime() - startedNanos >= deadlineBudgetNanos) {
                partial = true;
                // One item per requested id: ids the deadline cut off still get
                // an explicit typed failure instead of disappearing from the
                // response. No provider call is made for them.
                for (UUID remaining : ids.subList(position, ids.size())) {
                    items.add(TranslateBatchItem.failed(remaining, target.code(),
                            ApiErrorCode.TRANSLATION_UNAVAILABLE.getCode()));
                }
                break;
            }
            TargetRow row = rows.get(id);
            ApiErrorCode refusal = refusalFor(row, member, optedOut, userId);
            if (refusal != null) {
                metrics.recordTranslateRequest("REFUSED", "none");
                items.add(TranslateBatchItem.failed(id, target.code(), refusal.getCode()));
                continue;
            }
            TranslationMessage message = row.toMessage();
            SourceScope scope = new SourceScope(conversationId, userId, member.getJoinedAt(), message, target);
            Optional<String> shortcut = sameLanguageShortcut(message.content(), target);
            if (shortcut.isPresent()) {
                successes.put(id, new BatchSuccess(scope, null, null, null, false, 0L, null));
                items.add(TranslateBatchItem.translated(id, shortcut.get(),
                        target.code(), target.code(), false, null));
                continue;
            }
            SummaryConsentRepository.ConsentSnapshot consent = consentState(userId);
            TranslationPrompt prompt = loadPrompt(scope);
            String scopeHash = GlossaryHasher.scopedHash(userId, scope.joinedAt(), consent.epoch(), prompt);
            Optional<TranslationCacheRepository.CacheEntry> cached = cacheRepository.find(
                    id, message.changeVersion(), target.code(), scopeHash);
            if (cached.isPresent()) {
                successes.put(id, new BatchSuccess(scope, prompt, null, null, true, 0L, null));
                items.add(TranslateBatchItem.translated(id, cached.get().translatedText(),
                        cached.get().sourceLang(), target.code(), true, cached.get().model()));
                continue;
            }
            // Consent is re-read per item, never cached for the batch: a
            // revoke committed mid-batch must stop later items from reaching
            // the provider, mirroring the post-generation gate below.
            if (!consent.consented()) {
                items.add(TranslateBatchItem.failed(id, target.code(),
                        ApiErrorCode.AI_CONSENT_REQUIRED.getCode()));
                continue;
            }
            if (tokenBudget != null) {
                try {
                    tokenBudget.checkBudget(userId);
                } catch (ApiException budgetExceeded) {
                    items.add(TranslateBatchItem.failed(id, target.code(),
                            budgetExceeded.getCode().getCode()));
                    continue;
                }
            }
            if (rateLimited) {
                items.add(TranslateBatchItem.failed(id, target.code(),
                        ApiErrorCode.RATE_LIMITED.getCode()));
                continue;
            }
            TranslateRateLimiter.Charge charge = rateLimiter.tryConsumeOne(userId);
            if (charge == null) {
                rateLimited = true;
                items.add(TranslateBatchItem.failed(id, target.code(),
                        ApiErrorCode.RATE_LIMITED.getCode()));
                continue;
            }
            Generation generation;
            try {
                generation = runProvider(scope, prompt, charge);
            } catch (ApiException exception) {
                items.add(TranslateBatchItem.failed(id, target.code(), exception.getCode().getCode()));
                continue;
            }
            String text = target.code().equals(generation.output().sourceLang())
                    ? message.content() : generation.output().text();
            ApiErrorCode preSaveDenial = currentRefusal(scope, prompt, true);
            if (preSaveDenial != null) {
                rateLimiter.refundOne(charge);
                metrics.recordTranslateRequest("REFUSED", "none");
                items.add(TranslateBatchItem.failed(id, target.code(), preSaveDenial.getCode()));
                continue;
            }
            boolean saved = cacheRepository.save(id, message.changeVersion(), target.code(), scopeHash,
                    new TranslationCacheRepository.CacheEntry(text, generation.output().sourceLang(),
                            generation.model(), generation.providerLabel()),
                    expiresAt(), properties.getCacheMaxLangsPerMessage(), userId, consent.epoch());
            if (!saved) {
                rateLimiter.refundOne(charge);
                metrics.recordTranslateRequest("REFUSED", "none");
                ApiErrorCode postDenial = currentRefusal(scope, prompt, true);
                items.add(TranslateBatchItem.failed(id, target.code(),
                        (postDenial != null ? postDenial : ApiErrorCode.MESSAGE_NOT_FOUND).getCode()));
                continue;
            }
            successes.put(id, new BatchSuccess(scope, prompt, generation, charge, true,
                    message.changeVersion(), scopeHash));
            items.add(TranslateBatchItem.translated(id, text, generation.output().sourceLang(),
                    target.code(), false, generation.model()));
        }
        // A later item's provider call may block while an earlier result is already
        // queued. Check all successful results as close to the batch response as possible.
        for (int index = 0; index < items.size(); index++) {
            TranslateBatchItem item = items.get(index);
            BatchSuccess success = successes.get(item.messageId());
            if (success == null) {
                continue;
            }
            Generation generation = success.generation();
            ApiErrorCode denial = currentRefusal(success.scope(), success.prompt(), success.requiresConsent());
            if (denial != null) {
                if (generation != null) {
                    rateLimiter.refundOne(success.charge());
                    discardCachedTranslation(item.messageId(), success.changeVersion(), target.code(),
                            success.scopeHash());
                }
                metrics.recordTranslateRequest("REFUSED", "none");
                items.set(index, TranslateBatchItem.failed(item.messageId(), target.code(), denial.getCode()));
            } else if (generation != null) {
                metrics.recordTranslateRequest("GENERATE", generation.providerLabel());
            } else {
                metrics.recordTranslateRequest(item.cached() ? "CACHE" : "SHORT_CIRCUIT", "none");
            }
        }
        return new TranslateBatchResult(items, partial);
    }

    // ------------------------------------------------------------------
    // Glossary
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public TranslationGlossaryResponse getGlossary(UUID userId, UUID conversationId) {
        requireMemberConversation(conversationId, userId);
        List<GlossaryTerm> terms = glossaryRepository.findTerms(conversationId, userId);
        return new TranslationGlossaryResponse(conversationId,
                terms.stream().map(term -> new GlossaryTermDto(term.term(), term.replacement())).toList());
    }

    /**
     * Replaces the caller's glossary atomically. Terms are trimmed, blank
     * terms rejected, duplicates folded by case-insensitive source (last
     * wins) and caps enforced by the request DTO plus the DB columns.
     */
    @Transactional
    public TranslationGlossaryResponse replaceGlossary(
            UUID userId, UUID conversationId, List<GlossaryTermDto> requested) {
        requireMemberConversation(conversationId, userId);
        List<GlossaryTermDto> safe = requested == null ? List.of() : requested;
        if (safe.size() > properties.getGlossaryMaxTerms()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "At most " + properties.getGlossaryMaxTerms() + " glossary terms");
        }
        Map<String, GlossaryTerm> deduped = new LinkedHashMap<>();
        for (GlossaryTermDto dto : safe) {
            if (dto == null || dto.term() == null || dto.term().isBlank()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Glossary terms must not be blank");
            }
            String term = dto.term().trim();
            String replacement = dto.replacement() == null || dto.replacement().isBlank()
                    ? null : dto.replacement().trim();
            if (term.codePointCount(0, term.length()) > properties.getGlossaryMaxTermChars()
                    || (replacement != null
                            && replacement.codePointCount(0, replacement.length())
                                    > properties.getGlossaryMaxTermChars())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Glossary terms are limited to " + properties.getGlossaryMaxTermChars() + " characters");
            }
            deduped.put(term.toLowerCase(Locale.ROOT), new GlossaryTerm(term, replacement));
        }
        List<GlossaryTerm> terms = List.copyOf(deduped.values());
        glossaryRepository.replaceTerms(conversationId, userId, terms);
        return new TranslationGlossaryResponse(conversationId,
                terms.stream().map(term -> new GlossaryTermDto(term.term(), term.replacement())).toList());
    }

    // ------------------------------------------------------------------
    // Auto-translate preferences
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public TranslatePrefsResponse getPrefs(UUID userId, UUID conversationId) {
        requireMemberConversation(conversationId, userId);
        return prefsRepository.find(conversationId, userId)
                .map(prefs -> new TranslatePrefsResponse(conversationId,
                        prefs.autoTranslate(), prefs.targetLang()))
                .orElse(new TranslatePrefsResponse(conversationId, false, null));
    }

    @Transactional
    public TranslatePrefsResponse updatePrefs(
            UUID userId, UUID conversationId, Boolean autoTranslate, String targetLangCode) {
        requireMemberConversation(conversationId, userId);
        String targetLang = null;
        if (targetLangCode != null && !targetLangCode.isBlank()) {
            targetLang = requireTargetLanguage(targetLangCode).code();
        }
        prefsRepository.upsert(conversationId, userId,
                Boolean.TRUE.equals(autoTranslate), targetLang);
        return new TranslatePrefsResponse(conversationId, Boolean.TRUE.equals(autoTranslate), targetLang);
    }

    // ------------------------------------------------------------------
    // Generation pipeline
    // ------------------------------------------------------------------

    /** A validated provider output plus the provenance cached beside it. */
    private record Generation(TranslationOutput output, String model, String providerLabel) {
    }

    private record SourceScope(UUID conversationId, UUID viewerId, Instant joinedAt,
                               TranslationMessage message, TranslationLanguage target) {
    }

    private record BatchSuccess(SourceScope scope, TranslationPrompt prompt, Generation generation,
                                TranslateRateLimiter.Charge charge, boolean requiresConsent,
                                long changeVersion, String scopeHash) {
    }

    /**
     * Best-effort removal of a cache row written by this request when a
     * post-save authorization or context check refuses the result. The row is
     * keyed by viewer and prompt scope, so only this request could have
     * produced it; a cleanup failure must not mask the typed refusal.
     */
    private void discardCachedTranslation(UUID messageId, long changeVersion,
                                          String targetLang, String scopeHash) {
        try {
            cacheRepository.delete(messageId, changeVersion, targetLang, scopeHash);
        } catch (RuntimeException exception) {
            log.warn("translate_cache_cleanup_failed");
        }
    }

    private SummaryConsentRepository.ConsentSnapshot consentState(UUID userId) {
        SummaryConsentRepository.ConsentSnapshot snapshot = consentRepository.snapshot(userId);
        if (snapshot != null) {
            return snapshot;
        }
        return new SummaryConsentRepository.ConsentSnapshot(consentRepository.isConsented(userId), 0L);
    }

    private TranslationPrompt loadPrompt(SourceScope scope) {
        List<TranslationMessage> context = contextRepository.findContextBefore(
                scope.conversationId(), scope.message().seq(), scope.joinedAt(),
                properties.getContextMessages(), properties.getContextMessageMaxChars());
        List<GlossaryTerm> glossary = glossaryRepository.findTerms(scope.conversationId(), scope.viewerId());
        return promptBuilder.build(scope.message(), scope.target(), context, glossary,
                properties.getContextMaxChars());
    }

    private Generation runProvider(SourceScope scope, TranslationPrompt prompt,
                                   TranslateRateLimiter.Charge charge) {
        class SendPermission implements BooleanSupplier {
            private ApiErrorCode denied;

            @Override
            public boolean getAsBoolean() {
                if (denied == null) {
                    denied = currentRefusal(scope, prompt, true);
                }
                return denied == null;
            }
        }
        SendPermission permission = new SendPermission();
        try {
            TranslationProvider.ProviderCompletion completion;
            try {
                if (provider instanceof ValidatingTranslationProvider validating) {
                    completion = validating.translate(prompt, permission, raw ->
                            outputValidator.validate(raw, prompt, scope.message().content(), scope.target()) != null);
                } else {
                    completion = provider.translate(prompt, permission);
                }
                if (tokenBudget != null) {
                    tokenBudget.recordUsage(scope.viewerId(), completion.promptTokens(), completion.completionTokens());
                }
            } catch (TranslationUnavailableException exception) {
                throw translationFailure(permission.denied == null
                        ? ApiErrorCode.TRANSLATION_UNAVAILABLE : permission.denied);
            }
            if (permission.denied != null) {
                throw translationFailure(permission.denied);
            }
            TranslationOutput output = outputValidator.validate(
                    completion.content(), prompt, scope.message().content(), scope.target());
            if (output == null) {
                throw translationFailure(ApiErrorCode.TRANSLATION_UNAVAILABLE);
            }
            return new Generation(output, completion.model(), completion.provider());
        } catch (ApiException exception) {
            rateLimiter.refundOne(charge);
            metrics.recordTranslateRequest(
                    exception.getCode() == ApiErrorCode.TRANSLATION_UNAVAILABLE ? "FAILURE" : "REFUSED", "none");
            throw exception;
        }
    }

    private ApiErrorCode currentRefusal(SourceScope scope, TranslationPrompt prompt, boolean needsConsent) {
        UUID conversationId = scope.conversationId();
        UUID viewerId = scope.viewerId();
        Conversation conversation = conversationRepository.findById(conversationId).orElse(null);
        if (conversation == null) {
            return ApiErrorCode.CONVERSATION_NOT_FOUND;
        }
        ConversationMember member = memberRepository.findByConversation_IdAndUser_Id(conversationId, viewerId)
                .orElse(null);
        if (member == null) {
            return ApiErrorCode.NOT_MEMBER;
        }
        if (conversation.isE2eeEnabled()) {
            return ApiErrorCode.E2EE_AI_UNAVAILABLE;
        }
        if (!scope.joinedAt().equals(member.getJoinedAt())) {
            return ApiErrorCode.MESSAGE_NOT_FOUND;
        }
        UUID messageId = scope.message().id();
        TargetRow row = contextRepository.findTargets(conversationId, List.of(messageId)).stream()
                .filter(candidate -> messageId.equals(candidate.id())).findFirst().orElse(null);
        ApiErrorCode refusal = refusalFor(row, member, aiOptOuts.optedOutUserIds(conversationId), viewerId);
        if (refusal != null) {
            return refusal;
        }
        if (!scope.message().equals(row.toMessage())) {
            return ApiErrorCode.MESSAGE_NOT_FOUND;
        }
        if (needsConsent && !consentState(viewerId).consented()) {
            return ApiErrorCode.AI_CONSENT_REQUIRED;
        }
        // Compare source IDs and the exact serialized prompt. An edit, a visibility
        // change, a context expiry or a glossary edit must retire this payload.
        return prompt == null || prompt.equals(loadPrompt(scope)) ? null : ApiErrorCode.TRANSLATION_UNAVAILABLE;
    }

    private static ApiException translationFailure(ApiErrorCode code) {
        String message = switch (code) {
            case AI_CONSENT_REQUIRED -> "External AI consent is required to translate messages";
            case NOT_MEMBER -> "Conversation membership required";
            case CONVERSATION_NOT_FOUND -> "Conversation not found";
            case TRANSLATION_UNAVAILABLE -> "Translation is temporarily unavailable";
            default -> refusalMessage(code);
        };
        return ApiException.of(code, message);
    }

    private Instant expiresAt() {
        return clock.instant().plus(properties.getCacheTtlHours(), ChronoUnit.HOURS);
    }

    // ------------------------------------------------------------------
    // Guards and helpers
    // ------------------------------------------------------------------

    private ConversationMember requireMember(UUID conversationId, UUID userId) {
        return memberRepository.findByConversation_IdAndUser_Id(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER,
                        "Conversation membership required"));
    }

    private void requireMemberConversation(UUID conversationId, UUID userId) {
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        requireMember(conversationId, userId);
    }

    private static void refuseE2ee(Conversation conversation) {
        if (conversation.isE2eeEnabled()) {
            throw ApiException.of(ApiErrorCode.E2EE_AI_UNAVAILABLE,
                    "AI features are unavailable in encrypted conversations");
        }
    }

    /**
     * The typed refusal for one message, in probe-safe order: rows a member
     * cannot see (missing, sent before their admission, or peer-suppressed
     * and not authored by them) are {@code MESSAGE_NOT_FOUND}; deleted,
     * encrypted, non-text and opted-out rows get their own codes.
     */
    private ApiErrorCode refusalFor(TargetRow row, ConversationMember member, Set<UUID> optedOut,
                                    UUID viewerId) {
        if (row == null || row.createdAt().isBefore(member.getJoinedAt())
                || (row.peerSuppressed() && !row.senderId().equals(viewerId))) {
            return ApiErrorCode.MESSAGE_NOT_FOUND;
        }
        if (row.deletedAt() != null) {
            return ApiErrorCode.MESSAGE_DELETED;
        }
        if (row.encryption() != null) {
            return ApiErrorCode.E2EE_AI_UNAVAILABLE;
        }
        if (!"TEXT".equals(row.type()) || row.content() == null || row.content().isBlank()) {
            return ApiErrorCode.TRANSLATION_UNSUPPORTED;
        }
        if (optedOut != null && optedOut.contains(row.senderId())) {
            return ApiErrorCode.AI_OPTED_OUT;
        }
        return null;
    }

    private static String refusalMessage(ApiErrorCode code) {
        return switch (code) {
            case MESSAGE_NOT_FOUND -> "Message not found";
            case MESSAGE_DELETED -> "Message was deleted";
            case E2EE_AI_UNAVAILABLE -> "Encrypted messages cannot be translated";
            case TRANSLATION_UNSUPPORTED -> "Only text messages can be translated";
            case AI_OPTED_OUT -> "A participant opted out of AI processing";
            default -> code.getCode();
        };
    }

    private TranslationLanguage requireTargetLanguage(String code) {
        return TranslationLanguage.of(code)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.TRANSLATION_UNSUPPORTED,
                        "Unsupported target language"));
    }

    /**
     * Cheap deterministic cases that never need a provider: text without
     * letters is identical in every language, and text already carrying the
     * target's distinctive script needs no translation. Returns the text to
     * serve when confident.
     */
    private static Optional<String> sameLanguageShortcut(String content, TranslationLanguage target) {
        if (NO_LETTERS.matcher(content).matches() || looksLikeLanguage(content, target.code())) {
            return Optional.of(content);
        }
        return Optional.empty();
    }

    /**
     * Script-signature detection: true only when the text carries a script
     * that is unambiguous for the target language. Latin-script targets and
     * mixed/ambiguous scripts return false — the provider's detection stays
     * authoritative there.
     */
    public static boolean looksLikeLanguage(String text, String code) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return switch (code) {
            case "vi" -> looksLikeVietnamese(text);
            case "ko" -> HANGUL.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find()
                    && !KANA.matcher(text).find();
            case "ru" -> CYRILLIC.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find();
            case "ar" -> ARABIC.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find();
            case "th" -> THAI.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find();
            case "hi" -> DEVANAGARI.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find();
            case "ja" -> KANA.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find()
                    && !HANGUL.matcher(text).find();
            case "zh" -> CJK.matcher(text).find()
                    && !KANA.matcher(text).find()
                    && !HANGUL.matcher(text).find()
                    && !LATIN_LETTER.matcher(text).find();
            default -> false;
        };
    }

    private static boolean looksLikeVietnamese(String text) {
        if (NON_LATIN_SCRIPT.matcher(text).find() || !VIETNAMESE_UNIQUE.matcher(text).find()) {
            return false;
        }
        int totalWords = 0;
        int viWords = 0;
        int lowercaseViWords = 0;
        var matcher = LETTER_WORD.matcher(text);
        while (matcher.find()) {
            totalWords++;
            String word = matcher.group();
            if (VIETNAMESE_UNIQUE.matcher(word).find()) {
                viWords++;
                if (!Character.isUpperCase(word.codePointAt(0))) {
                    lowercaseViWords++;
                }
            }
        }
        if (totalWords == 0 || viWords == 0) {
            return false;
        }
        if (totalWords == 1) {
            return true;
        }
        return lowercaseViWords >= 1 && (double) viWords / totalWords >= 0.20;
    }
}

