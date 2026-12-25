package com.nexachat.rag.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.rag.support.AskHistoryReceiptCodec.Scope;
import com.nexachat.rag.service.AskHistoryService.VerifiedHistory;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.CueDetector;
import com.nexachat.summary.engine.support.LanguageDetector;
import com.nexachat.summary.engine.model.SummaryMessage;
import com.nexachat.summary.engine.model.SummaryWindow;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.dto.AskRequest;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.exception.AskDeadlineExceededException;
import com.nexachat.rag.model.AskExecution;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskProvenance;
import com.nexachat.rag.model.AskReason;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.model.RagLlmOutcome;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RagNumberedSubject;
import com.nexachat.rag.model.RagRelationLookup;
import com.nexachat.rag.model.RagVietnameseDateLookup;
import com.nexachat.rag.model.RagVietnamesePlaceLookup;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.AskDeadline;
import com.nexachat.rag.support.AskGuidance;
import com.nexachat.rag.support.CitationSnippet;
import com.nexachat.rag.support.LocalLexicalEmbedding;
import com.nexachat.rag.support.RagExtractiveAnswerer;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagPromptInjectionGuard;
import com.nexachat.rag.support.RagProviderFirstGrounding;
import com.nexachat.rag.support.RagQueryRewriter;
import com.nexachat.rag.support.RagQuestionNormalizer;
import com.nexachat.rag.support.RagQuestionTerms;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCodec;
/**
 * The ask router: cache, answerability gate, precise extractive answer, then the
 * typed LLM tier only for the retrieved, budgeted context. Provider abstentions
 * are evidence-based NOT_FOUND results; only independent high-confidence
 * factoid extraction may degrade a provider failure to EXTRACTIVE.
 */
@Service
@Profile("!test")
public class AskService {

    private static final Logger log = LoggerFactory.getLogger(AskService.class);
    private static final int LOOKUP_QUESTION_MAX_CHARS = 120;
    private static final int EXTRACTIVE_ANSWER_MAX_CHARS = 1_000;
    private static final int RETRY_AFTER_TRANSIENT_SECONDS = 1;
    // Whole-token anonymized sender label (U1, U2, ...). Letter/digit/underscore/hyphen
    // neighbours disqualify the match so tokens like "UX" or "U23-team" never resolve.
    private static final Pattern SENDER_LABEL =
            Pattern.compile("(?<![\\p{L}\\p{N}_-])U(\\d+)(?![\\p{L}\\p{N}_-])");

    private final AskRateLimiter rateLimiter;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final SummaryConsentRepository consentRepository;
    private final RagEmbeddingService embeddingService;
    private final RagRetrievalService retrievalService;
    private final RagQuestionCache questionCache;
    private final RagLlmAnswerService llmAnswerService;
    private final RagProperties properties;
    private final RagStats stats;
    private final ConversationAiOptOuts aiOptOuts;
    private final Clock clock;
    private final AskHistoryService historyService;
    private final HardeningP5Properties p5Properties;
    private final HardeningP6Properties p6Properties;
    /** One cold-cache computation per identical ask and visibility snapshot. */
    private final ConcurrentHashMap<AskKey, CompletableFuture<AskResponse>> inFlight =
            new ConcurrentHashMap<>();

    public AskService(
            AskRateLimiter rateLimiter,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            RagEmbeddingService embeddingService,
            RagRetrievalService retrievalService,
            RagQuestionCache questionCache,
            RagLlmAnswerService llmAnswerService,
            RagProperties properties,
            RagStats stats,
            Clock clock) {
        this(rateLimiter, conversationRepository, memberRepository, consentRepository,
                embeddingService, retrievalService, questionCache, llmAnswerService,
                properties, stats, ConversationAiOptOuts.none(), clock);
    }

    public AskService(
            AskRateLimiter rateLimiter,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            RagEmbeddingService embeddingService,
            RagRetrievalService retrievalService,
            RagQuestionCache questionCache,
            RagLlmAnswerService llmAnswerService,
            RagProperties properties,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            Clock clock) {
        this(rateLimiter, conversationRepository, memberRepository, consentRepository, embeddingService,
                retrievalService, questionCache, llmAnswerService, properties, stats, aiOptOuts, clock, null, null);
    }

    public AskService(
            AskRateLimiter rateLimiter,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            RagEmbeddingService embeddingService,
            RagRetrievalService retrievalService,
            RagQuestionCache questionCache,
            RagLlmAnswerService llmAnswerService,
            RagProperties properties,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            Clock clock,
            AskHistoryService historyService) {
        this(rateLimiter, conversationRepository, memberRepository, consentRepository, embeddingService,
                retrievalService, questionCache, llmAnswerService, properties, stats, aiOptOuts, clock,
                historyService, null);
    }

    @Autowired
    public AskService(
            AskRateLimiter rateLimiter,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            RagEmbeddingService embeddingService,
            RagRetrievalService retrievalService,
            RagQuestionCache questionCache,
            RagLlmAnswerService llmAnswerService,
            RagProperties properties,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            Clock clock,
            AskHistoryService historyService,
            ObjectProvider<HardeningP5Properties> p5Properties,
            ObjectProvider<HardeningP6Properties> p6Properties) {
        this.rateLimiter = rateLimiter;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.consentRepository = consentRepository;
        this.embeddingService = embeddingService;
        this.retrievalService = retrievalService;
        this.questionCache = questionCache;
        this.llmAnswerService = llmAnswerService;
        this.properties = properties;
        this.stats = stats;
        this.aiOptOuts = aiOptOuts;
        this.clock = clock;
        this.historyService = historyService;
        this.p5Properties = p5Properties != null
                ? p5Properties.getIfAvailable(HardeningP5Properties::new)
                : new HardeningP5Properties();
        this.p6Properties = p6Properties != null
                ? p6Properties.getIfAvailable(HardeningP6Properties::new)
                : new HardeningP6Properties();
    }

    public AskService(
            AskRateLimiter rateLimiter,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            SummaryConsentRepository consentRepository,
            RagEmbeddingService embeddingService,
            RagRetrievalService retrievalService,
            RagQuestionCache questionCache,
            RagLlmAnswerService llmAnswerService,
            RagProperties properties,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            Clock clock,
            AskHistoryService historyService,
            ObjectProvider<HardeningP5Properties> p5Properties) {
        this(rateLimiter, conversationRepository, memberRepository, consentRepository, embeddingService,
                retrievalService, questionCache, llmAnswerService, properties, stats, aiOptOuts, clock,
                historyService, p5Properties, null);
    }

    public AskResponse ask(UUID conversationId, UUID userId, AskRequest request) {
        AskExecution execution = askForResponse(conversationId, userId, request);
        SummaryLanguage language = requestedLanguage(request, null);
        if (!execution.consentSnapshot().equals(consentRepository.snapshot(userId))) {
            stats.recordNotFound();
            boolean attempted = execution.response().provenance() != null
                    && execution.response().provenance().llmAttempted();
            return AskGuidance.apply(AskResponse.notFound(execution.response().contextOmitted(),
                    AskReason.CONSENT_REQUIRED, true, RETRY_AFTER_TRANSIENT_SECONDS,
                    execution.response().evidenceOmitted(), attempted), language);
        }
        if (execution.speaker() != null && (!memberRepository.findJoinedAt(execution.conversationId(), userId)
                .filter(execution.speaker().admittedFrom()::equals).isPresent()
                || !retrievalService.speakerUnchanged(execution.conversationId(), execution.speaker()))) {
            stats.recordNotFound();
            return AskGuidance.apply(contextChangedResponse(execution.response().contextOmitted(),
                    llmAttempted(execution.response())), language);
        }
        return execution.response();
    }

    private SummaryLanguage requestedLanguage(AskRequest request, Locale localeHint) {
        if (request.language() != null && request.language() != SummaryLanguage.AUTO) {
            return request.language();
        }
        String question = RagQuestionNormalizer.withoutConversationalLeadIn(
                request.question() == null ? "" : request.question().strip());
        return detectQuestionLanguage(question, localeHint);
    }

    public AskExecution askForResponse(UUID conversationId, UUID userId, AskRequest request) {
        return askForResponse(conversationId, userId, request, null);
    }

    public AskExecution askForResponse(UUID conversationId, UUID userId, AskRequest request, Locale localeHint) {
        long startNanos = System.nanoTime();
        AskDeadline deadline = AskDeadline.start(properties.getAsk().getDeadlineMs());
        String receivedQuestion = request.question();
        String question = RagQuestionNormalizer.withoutConversationalLeadIn(receivedQuestion.strip());
        SummaryLanguage language = requestedLanguage(request, localeHint);
        // Check enabled, existence, membership and E2EE state before consuming quota.
        if (!conversationRepository.existsById(conversationId)) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        Instant admittedFrom = memberRepository.findJoinedAt(conversationId, userId)
                .orElseThrow(() -> p6Properties.isNormalizeNotMemberOracle()
                        ? ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found")
                        : ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation membership required"));
        if (!properties.isEnabled()) {
            boolean contextOmitted = aiOptOuts.hasOptedOutMessages(conversationId);
            SummaryConsentRepository.ConsentSnapshot consentSnapshot = consentRepository.snapshot(userId);
            stats.recordRequest();
            stats.recordNotFound();
            return recordAskObservability(new AskExecution(consentSnapshot, AskResponse.notFound(
                    contextOmitted, AskReason.RAG_DISABLED, false, null, false, false)),
                    0, startNanos, language);
        }
        // Check E2EE before consuming quota, and capture contextSnapshot before
        // the guard so concurrent E2EE activation during snapshot capture still
        // aborts before any embedding, cache, or LLM call.
        RagQuestionCache.ContextSnapshot context = questionCache.contextSnapshot(conversationId);
        boolean e2ee = conversationRepository.findById(conversationId)
                .map(Conversation::isE2eeEnabled).orElse(false);
        if (e2ee) {
            throw ApiException.of(ApiErrorCode.E2EE_AI_UNAVAILABLE,
                    "AI features are unavailable in encrypted conversations");
        }
        boolean contextOmitted = aiOptOuts.hasOptedOutMessages(conversationId);
        SummaryConsentRepository.ConsentSnapshot consentSnapshot = consentRepository.snapshot(userId);
        int[] retrievedChunks = new int[1];
        stats.recordRequest();
        rateLimiter.consume(userId);

        if (context.revision() < 0 || consentSnapshot.epoch() < 0) {
            return recordAskObservability(
                    new AskExecution(consentSnapshot, contextChangedResponse(contextOmitted, false)),
                    retrievedChunks[0], startNanos, language);
        }
        if (RagPromptInjectionGuard.attemptsOverride(receivedQuestion)
                || RagPromptInjectionGuard.attemptsOverride(question)) {
            stats.recordPromptInjectionBlocked();
            stats.recordNotFound();
            return recordAskObservability(new AskExecution(consentSnapshot, AskResponse.notFound(
                    contextOmitted, AskReason.PROMPT_INJECTION, false, null, false, false),
                    conversationId, context), retrievedChunks[0], startNanos, language);
        }
        Scope scope = new Scope(userId, conversationId, admittedFrom, context, consentSnapshot);
        // Legacy clients can still ask a standalone question. Their raw prior answers
        // have no evidence of current permission and never enter the model or cache.
        VerifiedHistory history = request.verifiedPriorTurns().isEmpty() ? VerifiedHistory.NONE
                : historyService == null ? VerifiedHistory.INVALID
                : historyService.verifyTurns(scope, request.verifiedPriorTurns());
        if (!history.valid()) {
            stats.recordNotFound();
            return recordAskObservability(new AskExecution(consentSnapshot, contextChangedResponse(contextOmitted, false),
                    conversationId, context), retrievedChunks[0], startNanos, language);
        }
        AskExecution execution = computeForSnapshot(receivedQuestion, question, language, contextOmitted,
                scope, history, deadline, retrievedChunks);
        if (questionCache.contextUnchanged(conversationId, context)) {
            return recordAskObservability(execution, retrievedChunks[0], startNanos, language);
        }

        // A source mutation made the just-computed visibility snapshot obsolete. Cache and
        // local extractive work is cheap enough to recompute exactly once; once an LLM was
        // already invoked for the obsolete snapshot, avoid buying a duplicate completion and
        // return retryable CONTEXT_CHANGED rather than pretending there was no evidence.
        if (deadline.expired()) {
            return recordAskObservability(new AskExecution(consentSnapshot, timeoutResponse(contextOmitted,
                    llmAttempted(execution.response())), conversationId, context),
                    retrievedChunks[0], startNanos, language);
        }
        if (!history.isEmpty() || (!execution.response().usage().cached() && llmAttempted(execution.response()))) {
            // Do not purchase a duplicate provider completion for a source snapshot that is
            // already obsolete. The typed retryable result lets the client retry promptly.
            return recordAskObservability(new AskExecution(consentSnapshot, contextChangedResponse(
                    contextOmitted, llmAttempted(execution.response())), conversationId, context),
                    retrievedChunks[0], startNanos, language);
        }
        boolean encryptedNow = conversationRepository.findById(conversationId)
                .map(Conversation::isE2eeEnabled).orElse(false);
        if (encryptedNow) {
            throw ApiException.of(ApiErrorCode.E2EE_AI_UNAVAILABLE,
                    "AI features are unavailable in encrypted conversations");
        }
        RagQuestionCache.ContextSnapshot freshContext = questionCache.contextSnapshot(conversationId);
        if (freshContext.equals(context)) {
            return recordAskObservability(new AskExecution(consentSnapshot, contextChangedResponse(
                    contextOmitted, llmAttempted(execution.response())), conversationId, context),
                    retrievedChunks[0], startNanos, language);
        }
        SummaryConsentRepository.ConsentSnapshot freshConsent = consentRepository.snapshot(userId);
        boolean freshOmitted = aiOptOuts.hasOptedOutMessages(conversationId);
        Instant freshAdmission = memberRepository.findJoinedAt(conversationId, userId).orElse(null);
        if (freshContext.revision() < 0 || freshConsent.epoch() < 0 || !admittedFrom.equals(freshAdmission)) {
            return recordAskObservability(new AskExecution(freshConsent, contextChangedResponse(freshOmitted, false),
                    conversationId, freshContext), retrievedChunks[0], startNanos, language);
        }
        Scope freshScope = new Scope(userId, conversationId, freshAdmission, freshContext, freshConsent);
        AskExecution recomputed = computeForSnapshot(receivedQuestion, question, language, freshOmitted,
                freshScope, VerifiedHistory.NONE, deadline, retrievedChunks);
        if (!questionCache.contextUnchanged(conversationId, freshContext)) {
            stats.recordNotFound();
            return recordAskObservability(new AskExecution(freshConsent, contextChangedResponse(
                    freshOmitted, llmAttempted(recomputed.response())), conversationId, freshContext),
                    retrievedChunks[0], startNanos, language);
        }
        return recordAskObservability(recomputed, retrievedChunks[0], startNanos, language);
    }

    private AskExecution computeForSnapshot(
            String receivedQuestion,
            String question,
            SummaryLanguage language,
            boolean contextOmitted,
            Scope scope,
            VerifiedHistory history,
            AskDeadline deadline,
            int[] retrievedChunks) {
        UUID conversationId = scope.conversationId();
        Instant admittedFrom = scope.admittedFrom();
        var consentSnapshot = scope.consent();
        var context = scope.context();
        AskSpeakerLookup namedLookup = AskSpeakerLookup.parse(question);
        if (namedLookup == null) {
            AskSpeakerLookup mention = AskSpeakerLookup.parseMention(question);
            if (mention != null
                    && retrievalService.findSpeaker(conversationId, admittedFrom, mention.name()) != null) {
                namedLookup = mention;
            }
        }
        AskSpeakerLookup.Binding speaker = null;
        if (namedLookup != null) {
            if (deadline.expired()) {
                stats.recordNotFound();
                return new AskExecution(consentSnapshot, timeoutResponse(contextOmitted, false), conversationId, context);
            }
            UUID resolved = namedLookup.ambiguous() ? null
                    : retrievalService.findSpeaker(conversationId, admittedFrom, namedLookup.name());
            if (resolved == null && !namedLookup.ambiguous()) {
                // A leading title ("Bạn Đăng nói gì?") can make the strict parser read the
                // title as part of the name. When that full label is not an eligible speaker,
                // fall back to the soft title-stripped mention.
                AskSpeakerLookup mention = AskSpeakerLookup.parseMention(question);
                if (mention != null && !mention.ambiguous()
                        && !mention.name().equals(namedLookup.name())) {
                    UUID mentionResolved = retrievalService.findSpeaker(
                            conversationId, admittedFrom, mention.name());
                    if (mentionResolved != null) {
                        namedLookup = mention;
                        resolved = mentionResolved;
                    }
                }
            }
            if (deadline.expired() || resolved == null) {
                stats.recordNotFound();
                AskResponse response = deadline.expired() ? timeoutResponse(contextOmitted, false)
                        : AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE, false, null, false, false);
                return new AskExecution(consentSnapshot, response, conversationId, context);
            }
            speaker = new AskSpeakerLookup.Binding(namedLookup.name(), resolved, admittedFrom);
        }
        AskSpeakerLookup.Binding binding = speaker;
        String evidenceQuestion = namedLookup == null ? question : namedLookup.question();
        VerifiedHistory evidenceHistory = namedLookup == null ? history : VerifiedHistory.NONE;
        boolean speakerRecentSpeech = namedLookup != null && namedLookup.recentSpeech() && binding != null;
        String questionHash = answerQuestionHash(question, language);
        AskKey key = new AskKey(conversationId, scope.userId(), questionHash, language, consentSnapshot,
                admittedFrom, context, binding == null ? null : binding.senderId());
        Supplier<AskResponse> computation = () -> compute(scope, evidenceQuestion, language, questionHash,
                contextOmitted, evidenceHistory, deadline, binding, speakerRecentSpeech, retrievedChunks);
        AskResponse response = evidenceHistory.isEmpty()
                ? computeOnce(key, contextOmitted, deadline, computation) : computation.get();
        return new AskExecution(consentSnapshot, response, conversationId, context,
                response.mode() == AskMode.NOT_FOUND ? null : binding,
                new AskExecution.Publication(scope, receivedQuestion, evidenceHistory));
    }

    /** Single-flight: the first caller for a key computes and concurrent callers receive that result. */
    private AskResponse computeOnce(
            AskKey key,
            boolean contextOmitted,
            AskDeadline deadline,
            Supplier<AskResponse> computation) {
        CompletableFuture<AskResponse> leader = new CompletableFuture<>();
        CompletableFuture<AskResponse> pending = inFlight.putIfAbsent(key, leader);
        if (pending != null) {
            return await(key, pending, contextOmitted, deadline);
        }
        try {
            AskResponse response = computation.get();
            leader.complete(response);
            return response;
        } catch (RuntimeException | Error failure) {
            leader.completeExceptionally(failure);
            throw failure;
        } finally {
            leader.completeExceptionally(new IllegalStateException("ask computation did not complete"));
            inFlight.remove(key, leader);
        }
    }

    private AskResponse await(
            AskKey key,
            CompletableFuture<AskResponse> pending,
            boolean contextOmitted,
            AskDeadline deadline) {
        long followerCapMs = Math.max(1L, p6Properties.getSingleFlightFollowerWaitMs());
        long waitMs = Math.min(properties.getAsk().getSingleFlightWaitMs(), followerCapMs);
        if (deadline != null) {
            waitMs = Math.min(waitMs, Math.max(0, deadline.remainingMs()));
        }
        try {
            return pending.get(Math.max(1, waitMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            // Detach only the observed stalled leader. Its late finally must not remove a replacement.
            inFlight.remove(key, pending);
            stats.recordNotFound();
            if (deadline != null && deadline.expired()) {
                return timeoutResponse(contextOmitted, false);
            }
            return AskResponse.notFound(contextOmitted, AskReason.SINGLE_FLIGHT_TIMEOUT,
                    true, RETRY_AFTER_TRANSIENT_SECONDS, false, false);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Interrupted while waiting for an AI answer");
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("AI answer computation failed", cause);
        }
    }

    private AskResponse compute(
            Scope scope,
            String question,
            SummaryLanguage language,
            String questionHash,
            boolean contextOmitted,
            VerifiedHistory history,
            AskDeadline deadline,
            AskSpeakerLookup.Binding speaker,
            boolean speakerRecentSpeech,
            int[] retrievedChunks) {
        AskResponse completed = null;
        try {
            if (speakerRecentSpeech && speaker != null) {
                completed = computeSpeakerRecentSpeech(scope, question, language,
                        contextOmitted, deadline, speaker, retrievedChunks);
            } else {
                boolean providerFirst = properties.getAsk().isProviderFirstEnabled()
                        && scope.consent().consented() && speaker == null;
                completed = providerFirst
                        ? computeProviderFirst(scope, question, language, questionHash, contextOmitted,
                                history, deadline, retrievedChunks)
                        : computeWithin(scope, question, language, questionHash, contextOmitted,
                                history, deadline, speaker, retrievedChunks, true, null);
            }
            if (deadline != null) {
                deadline.check();
            }
            return completed;
        } catch (AskDeadlineExceededException exception) {
            stats.recordNotFound();
            return timeoutResponse(contextOmitted,
                    completed != null && completed.evidenceOmitted(), llmAttempted(completed));
        }
    }

    private AskResponse computeSpeakerRecentSpeech(
            Scope scope,
            String question,
            SummaryLanguage language,
            boolean contextOmitted,
            AskDeadline deadline,
            AskSpeakerLookup.Binding speaker,
            int[] retrievedChunks) {
        check(deadline);
        UUID conversationId = scope.conversationId();
        UUID userId = scope.userId();
        var consentSnapshot = scope.consent();
        var context = scope.context();
        RetrievalResult retrieval = retrievalService.retrieveRecentBySpeaker(
                conversationId, speaker, question, language, deadline);
        if (retrievedChunks != null && retrievedChunks.length > 0 && retrieval.context() != null) {
            retrievedChunks[0] += retrieval.context().size();
        }
        if (retrieval.isEmpty()) {
            stats.recordNotFound();
            return AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE,
                    false, null, false, false);
        }
        RagLlmOutcome outcome = null;
        if (consentSnapshot.consented()) {
            if (!retrievalService.speakerUnchanged(conversationId, speaker)) {
                stats.recordNotFound();
                return contextChangedResponse(contextOmitted, false);
            }
            check(deadline);
            String scopedPrompt = language == SummaryLanguage.VI
                    ? "Câu hỏi về người gửi này: " + question
                            + "\nChỉ dựa trên các tin nhắn của người gửi trong ngữ cảnh, trả lời ngắn gọn, chính xác (nêu rõ nội dung tin nhắn, tên tệp/ảnh/video hoặc nhãn dán nếu có)."
                    : "Question about this sender: " + question
                            + "\nUsing only this sender's messages in context, answer briefly and accurately (mentioning text, shared photo/video/file names, or stickers if present).";
            outcome = llmAnswerService.answerDetailed(userId, conversationId, scopedPrompt,
                    language, retrieval.context(), retrieval.messages(), List.of(), deadline);
            if (outcome.status() == RagLlmOutcome.Status.ANSWER && outcome.answer() != null) {
                boolean citesNamedSpeaker = outcome.answer().citationIds().stream().allMatch(id -> {
                    RagMessage source = retrieval.messages().get(id);
                    return source != null && speaker.senderId().equals(source.senderId());
                });
                RagQuestionCache.CachedAsk answer = citesNamedSpeaker
                        && RagProviderFirstGrounding.grounded(outcome.answer(), retrieval.messages(), scopedPrompt)
                        ? toCachedAsk(outcome.answer(), retrieval.messages(), retrieval.context(),
                                AskMode.LLM, language, context, question, userId, null, true,
                                outcome.sensitiveContentRedacted())
                        : null;
                if (answer != null) {
                    stats.recordLlmCall(retrieval.inputChars(), "fallback".equals(outcome.answer().provider()));
                    return toResponse(answer, AskMode.LLM, 1, retrieval.inputChars(), false,
                            outcome.answer().provider(), contextOmitted, false);
                }
                outcome = RagLlmOutcome.providerError(true);
            }
        }
        boolean llmAttempted = outcome != null && outcome.llmAttempted();
        AskReason degradation = outcome == null ? AskReason.CONSENT_REQUIRED
                : (outcome.status() == RagLlmOutcome.Status.ABSTAIN ? null : reasonForOutcome(outcome));
        List<RagMessage> latest = retrieval.ranked().stream()
                .map(ScoredMessage::message)
                .filter(Objects::nonNull)
                .limit(3)
                .sorted(Comparator.comparingLong(RagMessage::seq))
                .toList();
        if (latest.isEmpty()) {
            stats.recordNotFound();
            return AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE, false, null, false, llmAttempted);
        }
        String joined = latest.stream()
                .map(m -> m.content().trim())
                .filter(s -> !s.isEmpty())
                .collect(java.util.stream.Collectors.joining(" · "));
        String summaryText = joined.length() <= EXTRACTIVE_ANSWER_MAX_CHARS
                ? joined : joined.substring(0, EXTRACTIVE_ANSWER_MAX_CHARS - 1) + "…";
        List<RagCitation> citations = latest.stream()
                .map(m -> citation(m, CitationSnippet.around(m.content(), 0, snippetLimit()),
                        RagCitation.Role.PRIMARY, language))
                .toList();
        List<UUID> citedIds = latest.stream().map(RagMessage::id).toList();
        AskProvenance provenance = AskProvenance.origin(AskMode.EXTRACTIVE, null, degradation, llmAttempted);
        RagQuestionCache.CachedAsk cached = new RagQuestionCache.CachedAsk(
                summaryText, citations, AskMode.EXTRACTIVE.name(), citedIds,
                RagHashes.citationsHash(latest), language, context.revision(), context.expiresAt(),
                provenance, false, null);
        stats.recordExtractive();
        return toResponse(cached, AskMode.EXTRACTIVE, 0,
                llmAttempted ? retrieval.inputChars() : 0, false, null, contextOmitted, false);
    }

    /**
     * Provider-first route for consented asks without a named speaker: open retrieval
     * with a salient-term pre-check, then the provider reads the bounded context and
     * answers or abstains. Every non-answer, non-abstain outcome degrades into the
     * local evidence-gated flow with provider calls disabled, carrying the provider's
     * failure reason so the response stays honest (and retryable when transient).
     */
    private AskResponse computeProviderFirst(
            Scope scope,
            String question,
            SummaryLanguage language,
            String questionHash,
            boolean contextOmitted,
            VerifiedHistory history,
            AskDeadline deadline,
            int[] retrievedChunks) {
        check(deadline);
        UUID conversationId = scope.conversationId();
        UUID userId = scope.userId();
        Instant admittedFrom = scope.admittedFrom();
        var context = scope.context();
        var consentSnapshot = scope.consent();
        stats.recordProviderFirstRequest();
        // Only a fresh LLM answer belonging to this viewer may be
        // replayed here so a stale extractive entry never masks the provider route.
        boolean canReplay = history.isEmpty()
                && !retrievalService.hasContentBeforeAdmission(conversationId, admittedFrom);
        String retrievalQuestion = p5Properties.isCoverageGate() && !history.isEmpty()
                ? RagQueryRewriter.rewrite(question, history.turns(), language)
                : question;
        // Mirror computeWithin's semantic-cache scope: broad overview questions only,
        // never closed-relation lookups that must answer from the cited evidence.
        boolean closedRelation = RagRelationLookup.parse(question, language) != null;
        boolean requiresAnswerEvidence = closedRelation || !isBroadAggregationQuestion(question);
        String predictedModel = canReplay ? embeddingService.modelForConsent(true) : null;
        boolean earlyModelKnown = predictedModel != null && !predictedModel.isBlank();
        if (earlyModelKnown) {
            Optional<AskResponse> early = exactCacheReplay(conversationId, userId, predictedModel,
                    questionHash, context, language, consentSnapshot, contextOmitted, true);
            if (early.isPresent()) return early.get();
        }
        RagEmbeddingService.EmbeddingOutcome questionEmbedding =
                embeddingService.embedQuestion(userId, retrievalQuestion, true, deadline);
        RagEmbeddingService.EmbeddingOutcome cacheEmbedding = canReplay ? questionEmbedding : null;
        if (canReplay) {
            if (!earlyModelKnown || !predictedModel.equals(questionEmbedding.model())) {
                Optional<AskResponse> exactHit = exactCacheReplay(conversationId, userId,
                        questionEmbedding.model(), questionHash, context, language, consentSnapshot,
                        contextOmitted, true);
                if (exactHit.isPresent()) return exactHit.get();
            }
            if (consentSnapshot.consented()) {
                Optional<AskResponse> semantic = semanticCacheHit(conversationId, userId, question,
                        language, context, questionEmbedding, contextOmitted, requiresAnswerEvidence);
                if (semantic.isPresent()) {
                    stats.recordCacheHit();
                    return semantic.get();
                }
            }
        }

        check(deadline);
        RetrievalResult retrieval = retrievalService.retrieveForProvider(
                conversationId, userId, retrievalQuestion, language, admittedFrom, deadline,
                isBroadAggregationQuestion(question), question);
        if (retrievedChunks != null && retrievedChunks.length > 0 && retrieval.context() != null) {
            retrievedChunks[0] += retrieval.context().size();
        }
        boolean evidenceOmitted = contextOmitted && retrieval.optedOutEvidenceOverlap();
        if (retrieval.isEmpty()) {
            stats.recordProviderFirstRejected();
            stats.recordNotFound();
            log.info("rag_ask_branch route=provider_first outcome=prefilter_rejected");
            return maybeSaveNegative(AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE,
                            false, null, evidenceOmitted, false),
                    cacheEmbedding, consentSnapshot, conversationId, userId, questionHash, language,
                    context, true);
        }

        check(deadline);
        RagLlmOutcome outcome;
        if (history.isEmpty()) {
            outcome = llmAnswerService.answerDetailed(userId, conversationId, question,
                    language, retrieval.context(), retrieval.messages(), List.of(), deadline);
        } else {
            outcome = llmAnswerService.answerVerifiedHistory(userId, conversationId, question,
                    language, retrieval.context(), retrieval.messages(), history.turns(), deadline,
                    () -> historyService.currentBeforeSend(scope, history));
            if (outcome.contextSuppressed()) {
                stats.recordNotFound();
                return contextChangedResponse(contextOmitted, outcome.llmAttempted());
            }
        }
        if (outcome.status() == RagLlmOutcome.Status.ANSWER && outcome.answer() != null) {
            boolean grounded = RagProviderFirstGrounding.grounded(
                    outcome.answer(), retrieval.messages(), question);
            if (grounded) {
                RagQuestionCache.CachedAsk answer = toCachedAsk(
                        outcome.answer(), retrieval.messages(), retrieval.context(), AskMode.LLM, language,
                        context, question, userId, null, true, outcome.sensitiveContentRedacted());
                if (answer != null) {
                    saveAnswer(userId, consentSnapshot, conversationId, cacheEmbedding, questionHash, answer);
                    stats.recordLlmCall(retrieval.inputChars(), "fallback".equals(outcome.answer().provider()));
                    return toResponse(answer, AskMode.LLM, 1, retrieval.inputChars(), false,
                            outcome.answer().provider(), contextOmitted, evidenceOmitted);
                }
            } else {
                stats.recordProviderFirstGroundingRejected();
                log.info("rag_ask_branch route=provider_first outcome=grounding_rejected llmAttempted={}",
                        outcome.llmAttempted());
            }
            // A rejected or un-citable provider answer is not proof that the chat has no
            // evidence. Degrade with the provider failure reason so a confident local
            // extractive answer can still be served and the failure is never mislabeled
            // as absence of evidence.
            outcome = RagLlmOutcome.providerError(outcome.llmAttempted());
        }
        if (outcome.status() == RagLlmOutcome.Status.ABSTAIN) {
            stats.recordProviderFirstAbstained();
            stats.recordNotFound();
            log.info("rag_ask_branch route=provider_first outcome=abstained llmAttempted={}",
                    outcome.llmAttempted());
            return maybeSaveNegative(AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE,
                            false, null, evidenceOmitted, outcome.llmAttempted()),
                    cacheEmbedding, consentSnapshot, conversationId, userId, questionHash, language,
                    context, true);
        }

        stats.recordProviderFirstDegraded();
        log.info("rag_ask_branch route=provider_first outcome={} llmAttempted={}",
                outcome.status().name().toLowerCase(Locale.ROOT), outcome.llmAttempted());
        return computeWithin(scope, question, language, questionHash, contextOmitted, history,
                deadline, null, retrievedChunks, false, outcome);
    }

    private AskResponse computeWithin(
            Scope scope,
            String question,
            SummaryLanguage language,
            String questionHash,
            boolean contextOmitted,
            VerifiedHistory history,
            AskDeadline deadline,
            AskSpeakerLookup.Binding speaker,
            int[] retrievedChunks,
            boolean allowProvider,
            RagLlmOutcome degradedOutcome) {
        check(deadline);
        UUID conversationId = scope.conversationId();
        UUID userId = scope.userId();
        Instant admittedFrom = scope.admittedFrom();
        var context = scope.context();
        var consentSnapshot = scope.consent();
        boolean consented = consentSnapshot.consented();
        // An earlier session of this viewer may have cited or paraphrased content from
        // before this member's admission, so a late or returning member always recomputes.
        // Profile renames are outside the message revision. Skip answer replay and storage for named lookups.
        boolean canReplay = history.isEmpty() && speaker == null
                && !retrievalService.hasContentBeforeAdmission(conversationId, admittedFrom);
        String retrievalQuestion = p5Properties.isCoverageGate() && speaker == null && !history.isEmpty()
                ? RagQueryRewriter.rewrite(question, history.turns(), language)
                : question;
        boolean closedRelation = RagRelationLookup.parse(question, language) != null;
        boolean requiresAnswerEvidence = closedRelation || speaker != null || !isBroadAggregationQuestion(question);
        String predictedModel = consented && canReplay
                ? embeddingService.modelForConsent(consented) : null;
        boolean earlyModelKnown = predictedModel != null && !predictedModel.isBlank();
        if (earlyModelKnown) {
            Optional<AskResponse> early = exactCacheReplay(conversationId, userId, predictedModel,
                    questionHash, context, language, consentSnapshot, contextOmitted, false);
            if (early.isPresent()) return early.get();
        }
        RagEmbeddingService.EmbeddingOutcome questionEmbedding = speaker == null
                ? embeddingService.embedQuestion(userId, retrievalQuestion, consented, deadline) : null;
        RagEmbeddingService.EmbeddingOutcome cacheEmbedding = canReplay ? questionEmbedding : null;

        if (consented && canReplay) {
            if (!earlyModelKnown || questionEmbedding == null
                    || !predictedModel.equals(questionEmbedding.model())) {
                Optional<AskResponse> exactHit = exactCacheReplay(conversationId, userId,
                        questionEmbedding.model(), questionHash, context, language, consentSnapshot,
                        contextOmitted, false);
                if (exactHit.isPresent()) return exactHit.get();
            }

            Optional<AskResponse> semantic = semanticCacheHit(conversationId, userId, question,
                    language, context, questionEmbedding, contextOmitted, requiresAnswerEvidence);
            if (semantic.isPresent()) {
                stats.recordCacheHit();
                return semantic.get();
            }
        }

        boolean lookupLike = closedRelation || speaker != null || isLookupLike(question);
        check(deadline);
        RetrievalResult retrieval = speaker == null ? retrievalService.retrieve(
                conversationId, userId, retrievalQuestion, language, consented, admittedFrom,
                requiresAnswerEvidence, deadline) : retrievalService.retrieveForSpeaker(
                conversationId, userId, question, language, consented, speaker, deadline);
        if (retrievedChunks != null && retrievedChunks.length > 0 && retrieval.context() != null) {
            retrievedChunks[0] += retrieval.context().size();
        }
        boolean evidenceOmitted = contextOmitted && retrieval.optedOutEvidenceOverlap();
        if (retrieval.isEmpty()) {
            stats.recordNotFound();
            return maybeSaveNegative(degradedNotFound(contextOmitted, AskReason.NO_EVIDENCE,
                            evidenceOmitted, degradedOutcome),
                    cacheEmbedding, consentSnapshot, conversationId, userId, questionHash, language,
                    context, degradedOutcome == null);
        }
        if (retrieval.bestScore() < properties.getRetrieval().getNotFoundThreshold()) {
            stats.recordNotFound();
            return maybeSaveNegative(degradedNotFound(contextOmitted, AskReason.LOW_SCORE,
                            evidenceOmitted, degradedOutcome),
                    cacheEmbedding, consentSnapshot, conversationId, userId, questionHash, language,
                    context, degradedOutcome == null);
        }

        if (requiresAnswerEvidence && RagExtractiveAnswerer.hasConflictingClaims(
                question, language, retrieval.lookupCandidates(), deadline, speaker != null)) {
            stats.recordNotFound();
            return degradedNotFound(contextOmitted, AskReason.NO_EVIDENCE, evidenceOmitted, degradedOutcome);
        }

        List<ScoredMessage> ranked = retrieval.ranked();
        List<ScoredMessage> localCandidates = requiresAnswerEvidence ? retrieval.answerCandidates().stream()
                .filter(candidate -> candidate.score() >= properties.getRetrieval().getExtractiveThreshold()).toList()
                : ranked.subList(0, Math.min(RetrievalResult.LOCAL_ANSWER_LIMIT, ranked.size()));
        int answerTermLimit = requiresAnswerEvidence ? Integer.MAX_VALUE : properties.getRetrieval().getLexicalTermLimit();
        ExtractiveSelection extractive = selectExtractive(
                question, language, localCandidates, speaker != null, answerTermLimit, deadline);
        if (extractive != null
                && retrieval.bestScore() >= properties.getRetrieval().getExtractiveThreshold()
                && canAnswerDirectly(extractive, lookupLike)) {
            return answerExtractive(conversationId, cacheEmbedding, questionHash, language, retrieval,
                    extractive, userId, consentSnapshot, contextOmitted, evidenceOmitted, context,
                    degradedOutcome == null ? null : reasonForOutcome(degradedOutcome),
                    degradedOutcome != null && degradedOutcome.llmAttempted());
        }

        if (retrieval.localOnly() || closedRelation
                || RagVietnamesePlaceLookup.parse(question, language, speaker != null) != null
                || requiresAnswerEvidence && !RagNumberedSubject.in(question, language).isEmpty()) {
            stats.recordNotFound();
            return maybeSaveNegative(degradedNotFound(contextOmitted, AskReason.NO_EVIDENCE,
                            evidenceOmitted, degradedOutcome),
                    cacheEmbedding, consentSnapshot, conversationId, userId, questionHash, language,
                    context, degradedOutcome == null);
        }

        RagLlmOutcome outcome = null;
        if (consented && allowProvider) {
            if (speaker != null && !retrievalService.speakerUnchanged(conversationId, speaker)) {
                stats.recordNotFound();
                return contextChangedResponse(contextOmitted, false);
            }
            check(deadline);
            if (speaker != null) {
                outcome = llmAnswerService.answerSpeakerQuote(userId, conversationId, question,
                        language, retrieval.context(), retrieval.messages(), deadline);
            } else if (history.isEmpty()) {
                outcome = llmAnswerService.answerDetailed(userId, conversationId, question,
                        language, retrieval.context(), retrieval.messages(), List.of(), deadline);
            } else {
                outcome = llmAnswerService.answerVerifiedHistory(userId, conversationId, question,
                        language, retrieval.context(), retrieval.messages(), history.turns(), deadline,
                        () -> historyService.currentBeforeSend(scope, history));
                if (outcome.contextSuppressed()) {
                    stats.recordNotFound();
                    return contextChangedResponse(contextOmitted, outcome.llmAttempted());
                }
            }
            if (outcome.status() == RagLlmOutcome.Status.ANSWER && outcome.answer() != null) {
                boolean citesNamedSpeaker = speaker == null || outcome.answer().citationIds().stream().allMatch(id -> {
                    RagMessage source = retrieval.messages().get(id);
                    return source != null && speaker.senderId().equals(source.senderId());
                });
                RagQuestionCache.CachedAsk answer = citesNamedSpeaker ? toCachedAsk(
                        outcome.answer(), retrieval.messages(), retrieval.context(), AskMode.LLM, language,
                        context, question, userId, null, true, outcome.sensitiveContentRedacted()) : null;
                if (answer != null) {
                    saveAnswer(userId, consentSnapshot, conversationId, cacheEmbedding, questionHash, answer);
                    stats.recordLlmCall(retrieval.inputChars(), "fallback".equals(outcome.answer().provider()));
                    return toResponse(answer, AskMode.LLM, 1, retrieval.inputChars(), false,
                            outcome.answer().provider(), contextOmitted, evidenceOmitted);
                }
                outcome = RagLlmOutcome.providerError(true);
            }
        }
        if (outcome == null && degradedOutcome != null) {
            // Provider-first degrade: replay the provider outcome through the local
            // flow so the extractive fallback and the failure reason stay intact.
            outcome = degradedOutcome;
        }

        boolean llmAttempted = outcome != null && outcome.llmAttempted();
        if (outcome != null && outcome.status() == RagLlmOutcome.Status.ABSTAIN) {
            stats.recordNotFound();
            return maybeSaveNegative(AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE,
                            false, null, evidenceOmitted, true),
                    cacheEmbedding, consentSnapshot, conversationId, userId, questionHash, language,
                    context, true);
        }
        if (outcome != null && outcome.deadlineExceeded()) {
            stats.recordNotFound();
            return timeoutResponse(contextOmitted, evidenceOmitted, outcome.llmAttempted());
        }

        AskReason degradation = outcome == null
                ? AskReason.CONSENT_REQUIRED
                : reasonForOutcome(outcome);
        if (extractive != null
                && retrieval.bestScore() >= properties.getRetrieval().getExtractiveThreshold()
                && canDegradeToExtractive(question, extractive)) {
            log.info("rag_ask_branch outcome=degraded_extractive reason={} llmAttempted={}",
                    degradation, llmAttempted);
            return answerExtractive(conversationId, cacheEmbedding, questionHash, language, retrieval,
                    extractive, userId, consentSnapshot, contextOmitted, evidenceOmitted, context,
                    degradation, llmAttempted);
        }

        stats.recordNotFound();
        boolean retryable = degradation == AskReason.PROVIDER_ERROR || degradation == AskReason.BULKHEAD_REJECTED;
        Integer retryAfter = degradation == AskReason.BULKHEAD_REJECTED ? RETRY_AFTER_TRANSIENT_SECONDS : null;
        if (outcome != null) {
            log.info("rag_ask_branch outcome=not_found_degraded reason={} retryable={} llmAttempted={}",
                    degradation, retryable, llmAttempted);
        }
        return AskResponse.notFound(contextOmitted, degradation, retryable, retryAfter,
                evidenceOmitted, llmAttempted);
    }

    /**
     * Semantic replay shared by the provider-first and local-evidence routes.
     * Only cached LLM answers in the same context revision, same language and with
     * still-valid cited messages are eligible. Matching uses the cosine threshold
     * or, under the local lexical embedding only, the conservative token skeleton.
     * Callers gate this on consent, replayability (no verified history, no named
     * speaker, no content before admission) and broad-overview status.
     */
    private Optional<AskResponse> semanticCacheHit(
            UUID conversationId,
            UUID userId,
            String question,
            SummaryLanguage language,
            RagQuestionCache.ContextSnapshot context,
            RagEmbeddingService.EmbeddingOutcome questionEmbedding,
            boolean contextOmitted,
            boolean requiresAnswerEvidence) {
        if (requiresAnswerEvidence || questionEmbedding == null) {
            return Optional.empty();
        }
        double semanticThreshold = properties.getRetrieval().getSemanticCacheThreshold();
        String questionSkeleton = RagQuestionNormalizer.semanticSkeleton(question);
        boolean localLexicalModel = LocalLexicalEmbedding.ID.equals(questionEmbedding.model());
        for (RagQuestionCache.CachedQuestion candidate : questionCache.findCandidates(
                conversationId, questionEmbedding.model(), userId)) {
            if (!AskMode.LLM.name().equals(candidate.ask().mode())) {
                continue;
            }
            boolean embeddingEquivalent = VectorCodec.cosine(
                    questionEmbedding.vector(), candidate.vector()) >= semanticThreshold;
            boolean skeletonEquivalent = localLexicalModel && questionSkeleton != null
                    && questionSkeleton.equals(candidate.questionSkeleton());
            if ((embeddingEquivalent || skeletonEquivalent)
                    && candidate.ask().expectedContentVersion() == context.revision()
                    && candidate.ask().language() == language
                    && questionCache.citationsValid(candidate.ask().citedIds(), candidate.ask().citedHash())) {
                return Optional.of(cachedResponse(candidate.ask(), contextOmitted, "semantic"));
            }
        }
        return Optional.empty();
    }

    private AskResponse degradedNotFound(boolean contextOmitted, AskReason fallbackReason,
                                         boolean evidenceOmitted, RagLlmOutcome degradedOutcome) {
        if (degradedOutcome == null) {
            return AskResponse.notFound(contextOmitted, fallbackReason, false, null, evidenceOmitted, false);
        }
        AskReason degradation = reasonForOutcome(degradedOutcome);
        boolean retryable = degradation == AskReason.PROVIDER_ERROR || degradation == AskReason.BULKHEAD_REJECTED;
        Integer retryAfter = degradation == AskReason.BULKHEAD_REJECTED ? RETRY_AFTER_TRANSIENT_SECONDS : null;
        log.info("rag_ask_branch outcome=not_found_degraded reason={} retryable={} llmAttempted={}",
                degradation, retryable, degradedOutcome.llmAttempted());
        return AskResponse.notFound(contextOmitted, degradation, retryable, retryAfter,
                evidenceOmitted, degradedOutcome.llmAttempted());
    }

    private AskReason reasonForOutcome(RagLlmOutcome outcome) {
        if (outcome.consentRequired()) {
            return AskReason.CONSENT_REQUIRED;
        }
        if (outcome.contextSuppressed()) {
            return AskReason.CONTEXT_SUPPRESSED;
        }
        if (outcome.status() == RagLlmOutcome.Status.BULKHEAD_REJECTED) {
            return AskReason.BULKHEAD_REJECTED;
        }
        if (outcome.status() == RagLlmOutcome.Status.PROVIDER_ERROR && !outcome.llmAttempted()) {
            return AskReason.NO_EVIDENCE;
        }
        return AskReason.PROVIDER_ERROR;
    }

    private boolean canAnswerDirectly(ExtractiveSelection selection, boolean lookupLike) {
        if (selection.result().exactValue()) {
            return true;
        }
        return lookupLike
                && selection.result().coverage() >= properties.getRetrieval().getLexicalAnswerMinCoverage();
    }

    private boolean canDegradeToExtractive(String question, ExtractiveSelection selection) {
        if (selection.result().exactValue()) {
            return true;
        }
        double requiredCoverage = Math.max(0.8, properties.getRetrieval().getLexicalAnswerMinCoverage());
        return RagExtractiveAnswerer.isFactoidRequest(question)
                && selection.result().coverage() >= requiredCoverage;
    }

    private ExtractiveSelection selectExtractive(
            String question, SummaryLanguage language, List<ScoredMessage> candidates, boolean namedSpeaker,
            int answerTermLimit, AskDeadline deadline) {
        RagProperties.Retrieval config = properties.getRetrieval();
        List<String> terms = RagQuestionTerms.answerTerms(question, language, answerTermLimit, namedSpeaker);
        ExtractiveSelection firstSpan = null;
        ExtractiveSelection exact = null;
        int supportingCandidates = 0;
        for (ScoredMessage scored : candidates) {
            check(deadline);
            RagMessage candidate = scored.message();
            RagExtractiveAnswerer.Result result = RagExtractiveAnswerer.extract(
                    question, language, terms, candidate, EXTRACTIVE_ANSWER_MAX_CHARS, namedSpeaker);
            if (result == null || result.coverage() < config.getLexicalAnswerMinCoverage()) {
                continue;
            }
            if (result.conflictingValues()) {
                return null;
            }
            ExtractiveSelection selection = new ExtractiveSelection(candidate, result);
            if (result.exactValue()) {
                if (exact != null && (!exact.result().answer().equals(result.answer())
                        || !exact.result().extraction().valueType().equals(result.extraction().valueType()))) {
                    return null;
                }
                if (exact == null) {
                    exact = selection;
                }
            } else if (firstSpan == null) {
                firstSpan = selection;
            }
            if (++supportingCandidates == RetrievalResult.LOCAL_ANSWER_LIMIT) {
                break;
            }
        }
        return exact == null ? firstSpan : exact;
    }

    private AskResponse answerExtractive(
            UUID conversationId,
            RagEmbeddingService.EmbeddingOutcome questionEmbedding,
            String questionHash,
            SummaryLanguage language,
            RetrievalResult retrieval,
            ExtractiveSelection selection,
            UUID userId,
            SummaryConsentRepository.ConsentSnapshot consentSnapshot,
            boolean contextOmitted,
            boolean evidenceOmitted,
            RagQuestionCache.ContextSnapshot context,
            AskReason degradation,
            boolean llmAttempted) {
        RagQuestionCache.CachedAsk answer = toCachedAsk(
                selection, retrieval, AskMode.EXTRACTIVE, language, context,
                degradation, llmAttempted);
        if (answer == null) {
            stats.recordNotFound();
            return AskResponse.notFound(contextOmitted, AskReason.NO_EVIDENCE,
                    false, null, evidenceOmitted, llmAttempted);
        }
        saveAnswer(userId, consentSnapshot, conversationId, questionEmbedding, questionHash, answer);
        stats.recordExtractive();
        return toResponse(answer, AskMode.EXTRACTIVE, 0,
                llmAttempted ? retrieval.inputChars() : 0, false, null, contextOmitted, evidenceOmitted);
    }

    private void saveAnswer(
            UUID userId,
            SummaryConsentRepository.ConsentSnapshot consentSnapshot,
            UUID conversationId,
            RagEmbeddingService.EmbeddingOutcome questionEmbedding,
            String questionHash,
            RagQuestionCache.CachedAsk answer) {
        if (questionEmbedding == null) {
            return;
        }
        try {
            questionCache.saveIfConsentSnapshotMatches(userId, consentSnapshot, conversationId,
                    questionEmbedding.model(), questionHash, questionEmbedding.vector(), answer);
        } catch (RuntimeException exception) {
            // A cache write failure must never fail the answer.
            log.debug("ask cache write failed: {}", exception.getClass().getSimpleName());
        }
    }

    private RagQuestionCache.CachedAsk toCachedAsk(
            ExtractiveSelection selection,
            RetrievalResult retrieval,
            AskMode mode,
            SummaryLanguage language,
            RagQuestionCache.ContextSnapshot context,
            AskReason degradation,
            boolean llmAttempted) {
        RagMessage message = selection.message();
        if (!retrieval.messages().containsKey(message.id())
                && retrieval.answerCandidates().stream().noneMatch(scored -> scored.message().equals(message))) {
            return null;
        }
        RagCitation citation = citation(message,
                CitationSnippet.around(message.content(), selection.result().extraction().startOffset(), snippetLimit()),
                RagCitation.Role.PRIMARY, language);
        AskProvenance provenance = AskProvenance.origin(mode, null, degradation, llmAttempted);
        return new RagQuestionCache.CachedAsk(
                selection.result().answer(),
                List.of(citation),
                mode.name(),
                List.of(message.id()),
                RagHashes.citationsHash(List.of(message)),
                language,
                context.revision(), context.expiresAt(),
                provenance,
                false,
                selection.result().extraction());
    }

    private RagQuestionCache.CachedAsk toCachedAsk(
            RagLlmAnswer llmAnswer,
            Map<UUID, RagMessage> messages,
            List<RagContextItem> context,
            AskMode mode,
            SummaryLanguage language,
            RagQuestionCache.ContextSnapshot contextSnapshot,
            String question,
            UUID userId,
            AskReason degradation,
            boolean llmAttempted,
            boolean sensitiveContentRedacted) {
        List<RagCitation> citations = new ArrayList<>();
        List<UUID> citedIds = new ArrayList<>();
        List<RagMessage> citedMessages = new ArrayList<>();
        for (UUID citationId : llmAnswer.citationIds()) {
            RagMessage message = messages.get(citationId);
            if (message == null || citedIds.contains(citationId)) {
                continue;
            }
            citations.add(citation(message,
                    CitationSnippet.forQuestion(message.content(), question, snippetLimit()),
                    citationRole(context, citationId), language));
            citedIds.add(citationId);
            citedMessages.add(message);
        }
        if (citations.isEmpty()) {
            return null;
        }
        String generationProvider = llmAnswer.provider() == null ? "local" : llmAnswer.provider();
        AskProvenance provenance = AskProvenance.origin(
                mode, generationProvider, degradation, llmAttempted);
        return new RagQuestionCache.CachedAsk(
                resolveSenderLabels(llmAnswer.answer(), context, messages, userId, language),
                citations,
                mode.name(),
                citedIds,
                RagHashes.citationsHash(citedMessages),
                language,
                contextSnapshot.revision(), contextSnapshot.expiresAt(),
                provenance,
                sensitiveContentRedacted,
                null,
                null,
                RagQuestionNormalizer.semanticSkeleton(question));
    }

    /**
     * Maps anonymized sender labels (U1, U2, ...) in a validated provider answer back to
     * the member-visible display names — the same {@code senderName} used for citations
     * and speaker lookup — or to the localized second person when the label is the
     * asker. Only labels actually present in this prompt's context resolve; unknown or
     * non-whole-token lookalikes (UX, U23-team) stay untouched. Runs after
     * RagOutputValidator and before caching, so cached answers already carry names.
     */
    public static String resolveSenderLabels(
            String answer,
            List<RagContextItem> context,
            Map<UUID, RagMessage> messages,
            UUID userId,
            SummaryLanguage language) {
        if (answer == null || answer.isEmpty() || context == null || context.isEmpty()
                || messages == null || messages.isEmpty()) {
            return answer;
        }
        Map<String, RagMessage> senderByLabel = new LinkedHashMap<>();
        for (RagContextItem item : context) {
            if (item.senderLabel() == null || senderByLabel.containsKey(item.senderLabel())) {
                continue;
            }
            for (UUID messageId : item.messageIds()) {
                RagMessage sender = messages.get(messageId);
                if (sender != null) {
                    senderByLabel.put(item.senderLabel(), sender);
                    break;
                }
            }
        }
        if (senderByLabel.isEmpty()) {
            return answer;
        }
        Matcher matcher = SENDER_LABEL.matcher(answer);
        StringBuffer resolved = new StringBuffer();
        while (matcher.find()) {
            RagMessage sender = senderByLabel.get(matcher.group());
            if (sender == null) {
                continue;
            }
            String replacement;
            if (sender.senderId() != null && sender.senderId().equals(userId)) {
                replacement = language == SummaryLanguage.VI ? "bạn" : "you";
            } else {
                String name = sender.senderName();
                if (name == null || name.isBlank()) {
                    continue;
                }
                replacement = name;
            }
            if (answer.substring(0, matcher.start()).isBlank()) {
                replacement = Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
            }
            matcher.appendReplacement(resolved, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(resolved);
        return resolved.toString();
    }

    private RagCitation.Role citationRole(List<RagContextItem> context, UUID citationId) {
        if (context != null) {
            for (RagContextItem item : context) {
                if (item.primaryMessageIds().contains(citationId)) {
                    return RagCitation.Role.PRIMARY;
                }
            }
        }
        return RagCitation.Role.CONTEXT;
    }

    private RagCitation citation(RagMessage message, String snippet, RagCitation.Role role,
                                 SummaryLanguage language) {
        String safeSnippet = snippet == null || snippet.isBlank()
                ? citationPlaceholder(language) : snippet;
        String sender = message.senderName() == null || message.senderName().isBlank()
                ? memberFallback(language) : message.senderName();
        return new RagCitation(message.id(), message.seq(), safeSnippet, role, sender, message.createdAt());
    }

    private static List<RagCitation> completeCitations(List<RagCitation> citations, SummaryLanguage language) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        List<RagCitation> completed = new ArrayList<>(citations.size());
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            String snippet = citation.snippet() == null || citation.snippet().isBlank()
                    || citation.snippet().equals("…") ? citationPlaceholder(language) : citation.snippet();
            RagCitation.Role role = citation.role() == null ? RagCitation.Role.PRIMARY : citation.role();
            String sender = citation.senderName() == null || citation.senderName().isBlank()
                    ? memberFallback(language) : citation.senderName();
            completed.add(new RagCitation(citation.messageId(), citation.seq(), snippet, role,
                    sender, citation.sentAt()));
        }
        return List.copyOf(completed);
    }

    private static String citationPlaceholder(SummaryLanguage language) {
        return language == SummaryLanguage.VI ? "(không có bản xem trước)" : "(no preview)";
    }

    private static String memberFallback(SummaryLanguage language) {
        return language == SummaryLanguage.VI ? "Thành viên" : "Member";
    }

    /**
     * Exact-cache replay by model id only: used before embedding the question
     * (cache hits never call an external embedding provider) and again only
     * when the actual embedding model differs from the predicted one.
     */
    private Optional<AskResponse> exactCacheReplay(
            UUID conversationId,
            UUID userId,
            String model,
            String questionHash,
            RagQuestionCache.ContextSnapshot context,
            SummaryLanguage language,
            SummaryConsentRepository.ConsentSnapshot consentSnapshot,
            boolean contextOmitted,
            boolean requireLlmMode) {
        if (model == null || model.isBlank()) {
            return Optional.empty();
        }
        Optional<RagQuestionCache.CachedAsk> exact = questionCache.findExact(
                conversationId, model, questionHash, userId);
        Optional<AskResponse> negative = cachedNegative(
                exact, context, language, consentSnapshot, contextOmitted);
        if (negative.isPresent()) {
            stats.recordCacheHit();
            stats.recordNotFound();
            return negative;
        }
        if (exact.isPresent()
                && exact.get().negative() == null
                && (!requireLlmMode || AskMode.LLM.name().equals(exact.get().mode()))
                && exact.get().expectedContentVersion() == context.revision()
                && exact.get().language() == language
                && questionCache.citationsValid(exact.get().citedIds(), exact.get().citedHash())) {
            stats.recordCacheHit();
            return Optional.of(cachedResponse(exact.get(), contextOmitted, "exact"));
        }
        return Optional.empty();
    }

    private Optional<AskResponse> cachedNegative(
            Optional<RagQuestionCache.CachedAsk> exact,
            RagQuestionCache.ContextSnapshot context,
            SummaryLanguage language,
            SummaryConsentRepository.ConsentSnapshot consentSnapshot,
            boolean contextOmitted) {
        if (exact.isEmpty() || exact.get().negative() == null) {
            return Optional.empty();
        }
        RagQuestionCache.CachedAsk entry = exact.get();
        RagQuestionCache.CachedNegative negative = entry.negative();
        if (entry.expectedContentVersion() != context.revision()
                || entry.language() != language
                || negative.expectedConsentEpoch() != consentSnapshot.epoch()
                || !RagQuestionCache.expiryCurrent(context, clock)) {
            return Optional.empty();
        }
        boolean llmAttempted = entry.provenance() != null && entry.provenance().llmAttempted();
        AskProvenance provenance = new AskProvenance(
                AskMode.NOT_FOUND.name(), null, "negative", null, llmAttempted);
        return Optional.of(new AskResponse(
                null,
                List.of(),
                AskMode.NOT_FOUND,
                contextOmitted,
                new AskResponse.Usage(0, 0, true),
                negative.reason(),
                null,
                false,
                null,
                provenance,
                negative.evidenceOmitted(),
                negative.evidenceOmitted(),
                false,
                null));
    }

    private AskResponse maybeSaveNegative(
            AskResponse response,
            RagEmbeddingService.EmbeddingOutcome cacheEmbedding,
            SummaryConsentRepository.ConsentSnapshot consentSnapshot,
            UUID conversationId,
            UUID userId,
            String questionHash,
            SummaryLanguage language,
            RagQuestionCache.ContextSnapshot context,
            boolean cacheable) {
        if (!cacheable || cacheEmbedding == null || !consentSnapshot.consented()
                || response.mode() != AskMode.NOT_FOUND || response.retryable()
                || properties.getAsk().getNegativeCacheTtlMinutes() <= 0
                || (response.notFoundReason() != AskReason.NO_EVIDENCE
                    && response.notFoundReason() != AskReason.LOW_SCORE)) {
            return response;
        }
        RagQuestionCache.CachedNegative negative = new RagQuestionCache.CachedNegative(
                response.notFoundReason(), response.evidenceOmitted(), consentSnapshot.epoch());
        RagQuestionCache.CachedAsk cached = new RagQuestionCache.CachedAsk(
                null,
                List.of(),
                AskMode.NOT_FOUND.name(),
                List.of(),
                null,
                language,
                context.revision(),
                context.expiresAt(),
                AskProvenance.attemptOnly(llmAttempted(response)),
                false,
                null,
                negative,
                null);
        saveAnswer(userId, consentSnapshot, conversationId, cacheEmbedding, questionHash, cached);
        return response;
    }

    private AskResponse cachedResponse(
            RagQuestionCache.CachedAsk answer, boolean contextOmitted, String cacheType) {
        AskProvenance provenance = answer.provenance();
        if (provenance == null) {
            AskMode origin = parseMode(answer.mode());
            provenance = AskProvenance.origin(origin, null, null, origin == AskMode.LLM);
        }
        // A replay is not a fresh degradation signal. Provenance retains why the
        // original answer was degraded, but this response must not invite a retry
        // that deterministically hits the same cache entry.
        return new AskResponse(
                answer.answer(),
                completeCitations(answer.citations(), answer.language()),
                AskMode.CACHE,
                contextOmitted,
                new AskResponse.Usage(0, 0, true),
                null,
                null,
                false,
                null,
                provenance.withCacheType(cacheType),
                false,
                false,
                answer.sensitiveContentRedacted(),
                answer.extraction());
    }

    private AskMode parseMode(String value) {
        try {
            return AskMode.valueOf(value);
        } catch (RuntimeException exception) {
            return AskMode.EXTRACTIVE;
        }
    }

    private AskResponse toResponse(
            RagQuestionCache.CachedAsk answer,
            AskMode mode,
            int llmCalls,
            int inputChars,
            boolean cached,
            String provider,
            boolean contextOmitted,
            boolean evidenceOmitted) {
        AskProvenance provenance = answer.provenance() == null
                ? AskProvenance.origin(mode, provider, null, llmCalls > 0)
                : answer.provenance();
        return new AskResponse(
                answer.answer(),
                completeCitations(answer.citations(), answer.language()),
                mode,
                contextOmitted,
                new AskResponse.Usage(llmCalls, inputChars, cached, provider),
                null,
                provenance.degradationReason(),
                provenance.degradationReason() == AskReason.BULKHEAD_REJECTED
                        || provenance.degradationReason() == AskReason.PROVIDER_ERROR,
                null,
                provenance,
                evidenceOmitted,
                evidenceOmitted,
                answer.sensitiveContentRedacted(),
                answer.extraction());
    }

    private AskResponse timeoutResponse(boolean contextOmitted, boolean llmAttempted) {
        return timeoutResponse(contextOmitted, false, llmAttempted);
    }

    private AskResponse timeoutResponse(
            boolean contextOmitted, boolean evidenceOmitted, boolean llmAttempted) {
        return AskResponse.notFound(contextOmitted, AskReason.TIMEOUT,
                true, RETRY_AFTER_TRANSIENT_SECONDS, evidenceOmitted, llmAttempted);
    }

    private AskResponse contextChangedResponse(boolean contextOmitted, boolean llmAttempted) {
        return AskResponse.notFound(contextOmitted, AskReason.CONTEXT_CHANGED,
                true, RETRY_AFTER_TRANSIENT_SECONDS, false, llmAttempted);
    }

    private static boolean llmAttempted(AskResponse response) {
        return response != null && response.provenance() != null && response.provenance().llmAttempted();
    }

    private static void check(AskDeadline deadline) {
        if (deadline != null) {
            deadline.check();
        }
    }

    private boolean isBroadAggregationQuestion(String question) {
        return isBroadOverviewQuestion(question) || (p5Properties.isCoverageGate()
                && coverageGateOverviewQuestion(question));
    }

    public static boolean isBroadOverviewQuestion(String question) {
        String folded = RagQuestionNormalizer.normalize(question);
        String withoutPoliteness = folded.replaceFirst(
                "^(?:(?:please|can you|could you|would you|will you|help me|vui long|cho toi|cho minh|giup toi|giup minh)\\s+)+",
                "");
        boolean explicitAggregation = withoutPoliteness.matches(
                "^(summarize|summary|recap|catch me up|tom tat|tong hop|tong quan)(\\s|$).*")
                || withoutPoliteness.matches("^list (the )?(action items|tasks|decisions)(\\s|$).*")
                || withoutPoliteness.matches("^(liet ke|cac quyet dinh|nhung quyet dinh)(\\s|$).*")
                || withoutPoliteness.matches("^(what did we decide|what was decided|what did the group decide)(\\s|$).*")
                || withoutPoliteness.matches("^(?:(?:nhom|hai nguoi|chung ta)\\s+da\\s+(?:chot|thong nhat|quyet dinh|trao doi)|nhung gi vua trao doi)(\\s|$).*")
                || withoutPoliteness.matches("^(?:(?:ai|nhom|moi nguoi)\\s+)?(?:vua|moi|vua moi|da)\\s+(?:noi|nhan|bao|gui|chot)(?:\\s+(?:nhung|cac))?(?:\\s+(?:anh|hinh|video|tep|file|viec|gi))?(\\s|$).*")
                || withoutPoliteness.matches("^(?:cac\\s+)?(?:tep|anh|hinh|video|lien ket)\\s+.*(?:da gui|duoc gui)(\\s|$).*")
                || withoutPoliteness.matches("^(?:tin nhan|noi dung)\\s+(?:moi nhat|gan day|vua roi)(\\s|$).*")
                || withoutPoliteness.matches("^co\\s+(?:gi\\s+moi|lich hen|viec can nho)(\\s|$).*")
                || withoutPoliteness.matches("^(?:nhung |cac |moi )?viec (?:can|phai) lam(?: la gi| gi)?(\\s|$).*")
                || withoutPoliteness.matches("^(?:what are the |what is the )?(?:action items?|tasks?|to-?dos?)(\\s|$).*")
                || withoutPoliteness.matches("^(?:what do we need to do|what needs? to be done|co gi can lam)(\\s|$).*")
                || withoutPoliteness.matches(
                        "^(?:(?:moi nguoi|ca nhom|ca hai nguoi|hai nguoi|nhom|chung ta)\\s+)?"
                                + "(?:da\\s+)?(?:thong nhat|chot|xac nhan|dong y|quyet dinh)\\s+"
                                + "(?:duoc\\s+)?(?:(?:nhung|dieu)\\s+)?gi(\\s|$).*")
                || withoutPoliteness.matches("^(?:what\\s+(?:was\\s+just\\s+said|did\\s+(?:we|they)\\s+just\\s+(?:say|talk\\s+about))|(?:latest|recent)\\s+messages?)(\\s|$).*");
        if (explicitAggregation) {
            return true;
        }
        boolean structuredAggregation = withoutPoliteness.matches(
                "^(?:nhung\\s+)?(?:y|diem|noi dung|thong tin|viec|moc|su kien)\\s+"
                        + "(?:chinh|quan trong|can nho|can lam|can xu ly|phai lam|da chot|da thong nhat|"
                        + "vua roi|gan day)(?:\\s|$).*")
                || withoutPoliteness.matches("^(?:can|phai)\\s+(?:lam|chuan bi|xu ly|nop)\\s+gi(?:\\s|$).*")
                || withoutPoliteness.matches("^(?:nhung\\s+)?(?:gi|dieu gi|viec gi)\\s+(?:can|phai)\\s+"
                        + "(?:lam|nho|chuan bi|xu ly|nop)(?:\\s|$).*")
                || withoutPoliteness.matches("^(?:ke ra|neu ra|diem lai|nhac lai|tom gon|ke lai)\\s+.*")
                || withoutPoliteness.matches("^(?:what|which)\\s+(?:are\\s+)?(?:the\\s+)?"
                        + "(?:main|key|important|action|next|pending|open|outstanding)\\s+"
                        + "(?:points?|items?|tasks?|decisions?|steps?|takeaways?|milestones?|events?|dates?)"
                        + "(?:\\s|$).*")
                || withoutPoliteness.matches("^(?:list|enumerate|outline)\\s+(?:all\\s+)?(?:the\\s+)?"
                        + "(?:key\\s+|main\\s+|important\\s+)?"
                        + "(?:points?|items?|tasks?|decisions?|steps?|milestones?|events?|dates?|things?)"
                        + "(?:\\s|$).*");
        if (structuredAggregation) {
            return true;
        }
        boolean openEndedScope = folded.contains(" any other relevant ")
                || folded.contains(" every other relevant ")
                || folded.contains(" anything else")
                || folded.contains(" everything else");
        boolean corpusAnchor = folded.contains(" team discussion")
                || folded.contains(" conversation")
                || folded.contains(" meeting")
                || folded.contains(" we discussed together");
        return folded.contains(" and ") && openEndedScope && corpusAnchor;
    }

    private static boolean coverageGateOverviewQuestion(String question) {
        String folded = RagQuestionNormalizer.normalize(question);
        String withoutPoliteness = folded.replaceFirst(
                "^(?:(?:please|can you|could you|would you|will you|help me|vui long|cho toi|cho minh|giup toi|giup minh)\\s+)+",
                "");
        return withoutPoliteness.matches(
                "^(when is this happening|who is involved|what is the next step|what are the next steps)(\\s|$).*")
                || withoutPoliteness.matches(
                "^(chung ta da quyet dinh gi|viec nay dien ra khi nao|ai dang tham gia|buoc tiep theo la gi|nhung buoc tiep theo la gi)(\\s|$).*")
                || withoutPoliteness.matches(
                "^(?:(?:vay|the|con)\\s+)?(?:viec|cai|chuyen|dieu|van de|su kien|buoi|cuoc)\\s+"
                        + "(?:nay|do|ay|kia|no)\\s+"
                        + "(?:(?:dien ra|xay ra|to chuc|bat dau|ket thuc|dien|choi|mo)\\b|"
                        + "(?:la\\s+)?(?:gi|khi nao|o dau|luc nao|bao gio|may gio)\\b).*");
    }

    private boolean isLookupLike(String question) {
        if (question.codePointCount(0, question.length()) > LOOKUP_QUESTION_MAX_CHARS) {
            return false;
        }
        return CueDetector.isQuestion(new SummaryMessage("probe", 0, "probe", "", question))
                || RagVietnameseDateLookup.isDateQuestion(question)
                || RagQuestionTerms.hasVietnamesePlaceOrTimeCue(question);
    }

    private SummaryLanguage detectQuestionLanguage(String question, Locale localeHint) {
        com.nexachat.summary.engine.model.SummaryLanguage detected = LanguageDetector.detect(
                new SummaryWindow(List.of(new SummaryMessage("question", 0, "user", "", question))),
                localeHint);
        return SummaryLanguage.valueOf(detected.name());
    }

    private int snippetLimit() {
        return properties.getRetrieval().getMaxSnippetChars();
    }

    public static String hashInput(String question) {
        return RagQuestionNormalizer.normalizeForCache(question);
    }

    private static String answerQuestionHash(String question, SummaryLanguage language) {
        String hash = RagHashes.questionHash(hashInput(question));
        if (RagRelationLookup.parse(question, language) != null) {
            return RagHashes.sha256("closed-relation-v2:" + hash);
        }
        if (RagQuestionTerms.politeLocationSubject(question, language) != null) {
            return RagHashes.sha256("polite-location-v1:" + hash);
        }
        return hash;
    }

    private AskExecution recordAskObservability(AskExecution execution, int retrievedChunks, long startNanos,
                                                SummaryLanguage language) {
        AskExecution enriched = new AskExecution(execution.consentSnapshot(),
                AskGuidance.apply(execution.response(), language),
                execution.conversationId(), execution.contextSnapshot(), execution.speaker(),
                execution.publication(), language);
        long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
        AskResponse resp = enriched.response();
        int chunks = Math.max(retrievedChunks, resp.citations().size());
        stats.recordAskMetrics(latencyMs, chunks);
        AskReason reason = resp.notFoundReason() != null ? resp.notFoundReason() : resp.degradationReason();
        boolean cached = resp.usage() != null && resp.usage().cached();
        int inputChars = resp.usage() == null ? 0 : resp.usage().inputChars();
        boolean llmAttempted = resp.provenance() != null && resp.provenance().llmAttempted();
        log.info("rag_ask mode={} reason={} chunks={} inputChars={} latencyMs={} cached={} llmAttempted={}",
                resp.mode(), reason == null ? "NONE" : reason.name(), chunks, inputChars, latencyMs, cached, llmAttempted);
        return enriched;
    }

    private record ExtractiveSelection(RagMessage message, RagExtractiveAnswerer.Result result) {
    }

    private record AskKey(
            UUID conversationId,
            UUID userId,
            String questionHash,
            SummaryLanguage language,
            SummaryConsentRepository.ConsentSnapshot consentSnapshot,
            Instant admittedFrom,
            RagQuestionCache.ContextSnapshot context,
            UUID namedSenderId) {
    }
}
