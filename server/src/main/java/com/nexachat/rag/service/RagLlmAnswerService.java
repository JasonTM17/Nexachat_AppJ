package com.nexachat.rag.service;

import com.nexachat.common.error.ApiException;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.exception.SummaryProviderException;
import com.nexachat.summary.llm.support.AiTokenBudgetTracker;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.LlmBulkhead;
import com.nexachat.summary.llm.service.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.exception.AskDeadlineExceededException;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.model.RagLlmOutcome;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RagPrompt;
import com.nexachat.rag.support.AskDeadline;
import com.nexachat.rag.support.RagMemberLabels;
import com.nexachat.rag.support.RagOutputValidator;
import com.nexachat.rag.support.RagPromptBuilder;
import com.nexachat.rag.support.RagStats;
/**
 * Answer generation through the existing OpenAI-compatible LLM client. The
 * caller's consent, the included authors' sharing settings, and verified
 * history are rechecked before dispatch. Outcomes distinguish a valid
 * abstention, provider or validation failure, and bulkhead rejection.
 *
 * <p>The circuit breaker tracks the primary cloud tier only. A fallback or
 * local answer neither resets it nor is skipped while it is open: an open
 * breaker still tries the fallback and the healthy local tier before giving up.
 */
@Service
@Profile("!test")
public class RagLlmAnswerService {

    private static final Logger logger = LoggerFactory.getLogger(RagLlmAnswerService.class);

    private final LlmClient llmClient;
    private final RagPromptBuilder promptBuilder;
    private final RagOutputValidator outputValidator;
    private final CircuitBreaker circuitBreaker;
    private final SummaryConsentRepository consentRepository;
    private final RagStats stats;
    private final ConversationAiOptOuts aiOptOuts;
    private final Semaphore llmBulkhead;
    private final long bulkheadWaitMs;
    private final LlmBulkhead sharedBulkhead;
    private final AiTokenBudgetTracker tokenBudget;

    public RagLlmAnswerService(
            LlmClient llmClient,
            RagPromptBuilder promptBuilder,
            RagOutputValidator outputValidator,
            @Qualifier("ragCircuitBreaker") CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            RagStats stats) {
        this(llmClient, promptBuilder, outputValidator, circuitBreaker, consentRepository, stats,
                ConversationAiOptOuts.none(), new RagProperties());
    }

    public RagLlmAnswerService(
            LlmClient llmClient,
            RagPromptBuilder promptBuilder,
            RagOutputValidator outputValidator,
            @Qualifier("ragCircuitBreaker") CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts) {
        this(llmClient, promptBuilder, outputValidator, circuitBreaker, consentRepository, stats,
                aiOptOuts, new RagProperties());
    }

    @Autowired
    public RagLlmAnswerService(
            LlmClient llmClient,
            RagPromptBuilder promptBuilder,
            RagOutputValidator outputValidator,
            @Qualifier("ragCircuitBreaker") CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            RagProperties properties,
            ObjectProvider<LlmBulkhead> sharedBulkheadProvider,
            ObjectProvider<AiTokenBudgetTracker> tokenBudgetProvider) {
        this(llmClient, promptBuilder, outputValidator, circuitBreaker, consentRepository, stats,
                aiOptOuts, properties,
                sharedBulkheadProvider != null ? sharedBulkheadProvider.getIfAvailable() : null,
                tokenBudgetProvider != null ? tokenBudgetProvider.getIfAvailable() : null);
    }

    public RagLlmAnswerService(
            LlmClient llmClient,
            RagPromptBuilder promptBuilder,
            RagOutputValidator outputValidator,
            @Qualifier("ragCircuitBreaker") CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            RagProperties properties) {
        this(llmClient, promptBuilder, outputValidator, circuitBreaker, consentRepository, stats,
                aiOptOuts, properties, (LlmBulkhead) null, (AiTokenBudgetTracker) null);
    }

    public RagLlmAnswerService(
            LlmClient llmClient,
            RagPromptBuilder promptBuilder,
            RagOutputValidator outputValidator,
            @Qualifier("ragCircuitBreaker") CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            RagStats stats,
            ConversationAiOptOuts aiOptOuts,
            RagProperties properties,
            LlmBulkhead sharedBulkhead,
            AiTokenBudgetTracker tokenBudget) {
        this.llmClient = llmClient;
        this.promptBuilder = promptBuilder;
        this.outputValidator = outputValidator;
        this.circuitBreaker = circuitBreaker;
        this.consentRepository = consentRepository;
        this.stats = stats;
        this.aiOptOuts = aiOptOuts;
        RagProperties effectiveProperties = properties == null ? new RagProperties() : properties;
        this.llmBulkhead = new Semaphore(
                Math.max(1, effectiveProperties.getLlm().getMaxConcurrent()), true);
        this.bulkheadWaitMs = Math.max(0, effectiveProperties.getLlm().getBulkheadWaitMs());
        this.sharedBulkhead = sharedBulkhead;
        this.tokenBudget = tokenBudget;
    }

    /** Compatibility API: only a validated answer is returned, exactly as before. */
    public RagLlmAnswer answer(
            UUID userId,
            UUID conversationId,
            String question,
            SummaryLanguage language,
            List<RagContextItem> context,
            Map<UUID, RagMessage> contextMessages) {
        return answer(userId, conversationId, question, language, context, contextMessages, List.of());
    }

    /** Compatibility API: only a validated answer is returned, exactly as before. */
    public RagLlmAnswer answer(
            UUID userId,
            UUID conversationId,
            String question,
            SummaryLanguage language,
            List<RagContextItem> context,
            Map<UUID, RagMessage> contextMessages,
            List<AskPriorTurn> priorTurns) {
        RagLlmOutcome outcome = answerDetailed(
                userId, conversationId, question, language, context, contextMessages, priorTurns);
        return outcome.status() == RagLlmOutcome.Status.ANSWER ? outcome.answer() : null;
    }

    public RagLlmOutcome answerDetailed(
            UUID userId,
            UUID conversationId,
            String question,
            SummaryLanguage language,
            List<RagContextItem> context,
            Map<UUID, RagMessage> contextMessages,
            List<AskPriorTurn> priorTurns) {
        return answerDetailed(userId, conversationId, question, language, context, contextMessages,
                priorTurns, null);
    }

    public RagLlmOutcome answerDetailed(
            UUID userId,
            UUID conversationId,
            String question,
            SummaryLanguage language,
            List<RagContextItem> context,
            Map<UUID, RagMessage> contextMessages,
            List<AskPriorTurn> priorTurns,
            AskDeadline deadline) {
        return answerDetailed(userId, conversationId, question, language, context, contextMessages,
                priorTurns, deadline, false, null);
    }

    public RagLlmOutcome answerVerifiedHistory(UUID userId, UUID conversationId, String question, SummaryLanguage language,
                                        List<RagContextItem> context, Map<UUID, RagMessage> contextMessages,
                                        List<AskPriorTurn> priorTurns, AskDeadline deadline, BooleanSupplier historyCurrent) {
        if (historyCurrent == null) {
            return RagLlmOutcome.providerError(false, false, true, false);
        }
        return answerDetailed(userId, conversationId, question, language, context, contextMessages,
                priorTurns, deadline, false, historyCurrent);
    }

    public RagLlmOutcome answerSpeakerQuote(UUID userId, UUID conversationId, String question, SummaryLanguage language,
                                    List<RagContextItem> context, Map<UUID, RagMessage> contextMessages, AskDeadline deadline) {
        return answerDetailed(userId, conversationId, question, language, context, contextMessages,
                List.of(), deadline, true, null);
    }

    private RagLlmOutcome answerDetailed(UUID userId, UUID conversationId, String question, SummaryLanguage language,
                                         List<RagContextItem> context, Map<UUID, RagMessage> contextMessages,
                                         List<AskPriorTurn> priorTurns, AskDeadline deadline, boolean speakerQuote,
                                         BooleanSupplier historyCurrent) {
        if (!consentRepository.isConsented(userId)) {
            return RagLlmOutcome.providerError(false, true, false, false);
        }
        List<RagContextItem> externalContext = externalContext(conversationId, context, contextMessages);
        if (externalContext.isEmpty()) {
            return RagLlmOutcome.providerError(false, false, true, false);
        }
        // Avoid building a prompt after a consent revocation. The outbound
        // check also runs after the bulkhead wait and before each retry.
        if (!consentRepository.isConsented(userId)) {
            return RagLlmOutcome.providerError(false, true, false, false);
        }
        LlmClient.TargetConfig primary = llmClient.cloudTarget();
        LlmClient.TargetConfig secondary = llmClient.localTarget();
        LlmClient.TargetConfig fallback = primary == null ? null : llmClient.fallbackTarget();
        if (primary == null && secondary == null) {
            return RagLlmOutcome.providerError(false);
        }

        boolean breakerAllows = circuitBreaker.allowRequest();
        if (!breakerAllows && fallback == null && secondary == null) {
            return RagLlmOutcome.providerError(false);
        }

        if (tokenBudget != null) {
            tokenBudget.checkBudget(userId);
        }

        boolean bulkheadAcquired = false;
        boolean breakerRecorded = false;
        OutboundAttempts attempts = new OutboundAttempts();
        try {
            long waitMs = bulkheadWaitMs;
            if (deadline != null) {
                waitMs = Math.min(waitMs, Math.max(0, deadline.remainingMs()));
            }
            bulkheadAcquired = llmBulkhead.tryAcquire(waitMs, TimeUnit.MILLISECONDS);
            if (!bulkheadAcquired) {
                stats.recordLlmBulkheadRejection();
                return RagLlmOutcome.bulkheadRejected(deadline != null && deadline.expired());
            }
            String promptQuestion = RagMemberLabels.rewriteMentions(question, externalContext, contextMessages);
            RagPrompt prompt = speakerQuote
                    ? promptBuilder.buildSpeakerQuote(promptQuestion, language, externalContext, contextMessages)
                    : promptBuilder.build(promptQuestion, language, externalContext, priorTurns, contextMessages);
            BooleanSupplier outboundAllowed = () -> {
                checkOutboundPermission(userId, conversationId, externalContext, contextMessages, historyCurrent);
                if (deadline != null) {
                    deadline.check();
                }
                return true;
            };
            try (LlmBulkhead.Permit sharedPermit = sharedBulkhead != null
                    ? sharedBulkhead.acquireOrThrow()
                    : () -> {}) {
                TieredCompletion tiered = completeTiers(
                        userId, prompt, primary, fallback, secondary, breakerAllows, deadline, outboundAllowed, attempts);
                RagOutputValidator.Validation validation = tiered.validation();
                // Validate before recording: a primary that answers 200 with an
                // unusable body is a failing primary, not a healthy one. A protocol-valid
                // abstention is successful provider behavior and must not poison the breaker.
                // Similarly, a language-check mismatch on valid JSON/citations is not an outage.
                if (validation.status() == RagOutputValidator.Status.INVALID) {
                    logger.info("rag_llm_outcome outcome=validator_invalid languageMismatch={} fallbackUsed={}",
                            tiered.primaryLanguageMismatch(), tiered.fallbackUsed());
                    if (tiered.primaryFailed() || (!tiered.primaryLanguageMismatch() && tiered.primaryUsed())) {
                        circuitBreaker.recordFailure();
                        breakerRecorded = true;
                    } else if (tiered.primaryLanguageMismatch() && tiered.primaryUsed()) {
                        circuitBreaker.recordSuccess();
                        breakerRecorded = true;
                    }
                    if (attempts.dispatched) {
                        stats.recordLlmFailure();
                    }
                    return RagLlmOutcome.providerError(attempts.dispatched);
                }
                if (tiered.primaryUsed()) {
                    circuitBreaker.recordSuccess();
                    breakerRecorded = true;
                } else if (tiered.primaryFailed()) {
                    circuitBreaker.recordFailure();
                    breakerRecorded = true;
                }
                if (validation.status() == RagOutputValidator.Status.ABSTAIN) {
                    logger.info("rag_llm_outcome outcome=abstained fallbackUsed={}", tiered.fallbackUsed());
                    return RagLlmOutcome.abstain();
                }
                RagLlmAnswer answer = validation.answer();
                String provider = tiered.fallbackUsed() ? "fallback" : (tiered.primaryUsed() ? "primary" : null);
                return RagLlmOutcome.answer(
                        new RagLlmAnswer(answer.answer(), answer.citationIds(), provider),
                        validation.sensitiveContentRedacted());
            } catch (ApiException apiException) {
                throw apiException;
            } catch (AskDeadlineExceededException deadlineExceeded) {
                return RagLlmOutcome.providerError(attempts.dispatched, false, false, true);
            } catch (OutboundPermissionChanged changed) {
                return RagLlmOutcome.providerError(attempts.dispatched,
                        changed.consentRequired, !changed.consentRequired, false);
            } catch (RuntimeException exception) {
                if (attempts.primaryDispatched && !breakerRecorded) {
                    circuitBreaker.recordFailure();
                }
                if (attempts.dispatched) {
                    stats.recordLlmFailure();
                }
                return RagLlmOutcome.providerError(attempts.dispatched);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return RagLlmOutcome.providerError(attempts.dispatched);
        } finally {
            if (bulkheadAcquired) {
                llmBulkhead.release();
            }
        }
    }

    private void checkOutboundPermission(UUID userId, UUID conversationId, List<RagContextItem> promptContext,
                                         Map<UUID, RagMessage> contextMessages, BooleanSupplier historyCurrent) {
        boolean consented;
        boolean contextCurrent;
        try {
            consented = consentRepository.isConsented(userId);
            // A retry must use the exact context that was serialized in the request.
            contextCurrent = consented
                    && externalContext(conversationId, promptContext, contextMessages).equals(promptContext)
                    && (historyCurrent == null || historyCurrent.getAsBoolean());
        } catch (RuntimeException permissionUnavailable) {
            // An unavailable authority cannot allow this prompt to move to another tier.
            throw new OutboundPermissionChanged(false);
        }
        if (!contextCurrent) {
            throw new OutboundPermissionChanged(!consented);
        }
    }

    /**
     * Calls the configured tiers one at a time with a fresh remainder of the ask
     * deadline. This preserves the existing primary -> fallback -> local routing
     * without giving every tier a new full timeout that could outlive the client.
     */
    private TieredCompletion completeTiers(
            UUID userId,
            RagPrompt prompt,
            LlmClient.TargetConfig primary,
            LlmClient.TargetConfig fallback,
            LlmClient.TargetConfig secondary,
            boolean breakerAllows,
            AskDeadline deadline,
            BooleanSupplier outboundAllowed,
            OutboundAttempts attempts) {
        RagOutputValidator.Validation validation = null;
        RuntimeException failure = null;
        boolean fallbackUsed = false;
        boolean primaryUsed = false;
        boolean primaryLanguageMismatch = false;
        boolean primaryInvalid = false;

        if (primary != null && breakerAllows) {
            try {
                RagOutputValidator.Validation candidate = invokeAndValidate(
                        userId, prompt, primary, deadline, outboundAllowed, attempts::markPrimaryDispatched);
                if (candidate.status() != RagOutputValidator.Status.INVALID) {
                    return new TieredCompletion(candidate, false, true, false, false);
                }
                // Primary returned HTTP 200 with unusable/mismatched output: cascade to fallback/local.
                validation = candidate;
                primaryInvalid = true;
                primaryLanguageMismatch = candidate.languageMismatch();
                if (primaryLanguageMismatch) {
                    // A provider can mirror the language of the quoted messages on a
                    // cross-lingual question. Retry the same primary once with an explicit
                    // language reminder before spending the fallback/local tiers; some
                    // deployments (Azure) cannot reach the configured fallback at all.
                    RagPrompt reminder = languageReminder(prompt);
                    try {
                        RagOutputValidator.Validation retried = invokeAndValidate(
                                userId, reminder, primary, deadline, outboundAllowed,
                                attempts::markPrimaryDispatched);
                        if (retried.status() != RagOutputValidator.Status.INVALID) {
                            return new TieredCompletion(retried, false, true, false, false);
                        }
                        validation = retried;
                        primaryLanguageMismatch = retried.languageMismatch();
                    } catch (AskDeadlineExceededException | OutboundPermissionChanged stop) {
                        throw stop;
                    } catch (RuntimeException retryFailure) {
                        validation = candidate;
                        primaryLanguageMismatch = true;
                    }
                }
                if (fallback != null) {
                    try {
                        RagOutputValidator.Validation fb = invokeAndValidate(
                                userId, prompt, fallback, deadline, outboundAllowed, attempts::markDispatched);
                        if (fb.status() != RagOutputValidator.Status.INVALID) {
                            return new TieredCompletion(fb, true, false, !primaryLanguageMismatch, primaryLanguageMismatch);
                        }
                        validation = fb;
                    } catch (AskDeadlineExceededException | OutboundPermissionChanged stop) {
                        throw stop;
                    } catch (RuntimeException fallbackFailure) {
                        failure = fallbackFailure;
                    }
                }
            } catch (AskDeadlineExceededException | OutboundPermissionChanged stop) {
                throw stop;
            } catch (RuntimeException primaryFailure) {
                failure = primaryFailure;
                if (primaryFailure instanceof SummaryProviderException providerFailure
                        && providerFailure.isRetryable()
                        && fallback != null) {
                    try {
                        RagOutputValidator.Validation fb = invokeAndValidate(
                                userId, prompt, fallback, deadline, outboundAllowed, attempts::markDispatched);
                        validation = fb;
                        fallbackUsed = true;
                        failure = null;
                    } catch (AskDeadlineExceededException | OutboundPermissionChanged stop) {
                        throw stop;
                    } catch (RuntimeException fallbackFailure) {
                        validation = null;
                        failure = fallbackFailure;
                    }
                }
            }
        } else if (primary != null && fallback != null) {
            try {
                validation = invokeAndValidate(
                        userId, prompt, fallback, deadline, outboundAllowed, attempts::markDispatched);
                fallbackUsed = true;
            } catch (AskDeadlineExceededException | OutboundPermissionChanged stop) {
                throw stop;
            } catch (RuntimeException fallbackFailure) {
                validation = null;
                failure = fallbackFailure;
            }
        }

        boolean needsSecondary = secondary != null
                && (validation == null || validation.status() == RagOutputValidator.Status.INVALID);
        if (needsSecondary) {
            try {
                RagOutputValidator.Validation local = invokeAndValidate(
                        userId, prompt, secondary, deadline, outboundAllowed, attempts::markDispatched);
                return new TieredCompletion(local, false, false,
                        (attempts.primaryDispatched && !primaryLanguageMismatch), primaryLanguageMismatch);
            } catch (AskDeadlineExceededException | OutboundPermissionChanged stop) {
                throw stop;
            } catch (RuntimeException localFailure) {
                if (validation == null) {
                    failure = localFailure;
                }
            }
        }
        if (validation == null) {
            if (failure != null) {
                throw failure;
            }
            throw new IllegalStateException("no LLM provider is available");
        }
        return new TieredCompletion(
                validation,
                fallbackUsed && validation.status() != RagOutputValidator.Status.INVALID,
                primaryUsed || primaryInvalid,
                (attempts.primaryDispatched && !primaryUsed && !primaryInvalid),
                primaryLanguageMismatch);
    }

    private static RagPrompt languageReminder(RagPrompt prompt) {
        String languageName = prompt.language() == SummaryLanguage.VI ? "Vietnamese" : "English";
        String reminder = "REMINDER: the previous reply was in the wrong language. The answer must be written in "
                + languageName + " sentences only, even when the source messages are in another language. "
                + "Translate the facts and keep the same source indexes.";
        return new RagPrompt(prompt.systemMessage() + "\n" + reminder, prompt.userMessage(),
                prompt.messageIdsByIndex(), prompt.language(), prompt.quoteSources());
    }

    private RagOutputValidator.Validation invokeAndValidate(
            UUID userId,
            RagPrompt prompt,
            LlmClient.TargetConfig target,
            AskDeadline deadline,
            BooleanSupplier outboundAllowed,
            Runnable beforeSend) {
        LlmClient.LlmCallResult completion = invoke(userId, prompt, target, deadline, outboundAllowed, beforeSend);
        return outputValidator.validateDetailed(completion.content(), prompt);
    }

    private LlmClient.LlmCallResult invoke(
            UUID userId,
            RagPrompt prompt,
            LlmClient.TargetConfig target,
            AskDeadline deadline,
            BooleanSupplier outboundAllowed,
            Runnable beforeSend) {
        LlmClient.TargetConfig effective = targetWithinDeadline(target, deadline);
        LlmClient.LlmCallResult result = llmClient.completeTextWithTargetResult(
                prompt.systemMessage(), prompt.userMessage(), effective, outboundAllowed, beforeSend);
        if (tokenBudget != null) {
            tokenBudget.recordUsage(userId, result.promptTokens(), result.completionTokens());
        }
        if (deadline != null) {
            deadline.check();
        }
        return result;
    }

    private LlmClient.TargetConfig targetWithinDeadline(
            LlmClient.TargetConfig target, AskDeadline deadline) {
        if (deadline == null) {
            return target;
        }
        long remaining = deadline.networkBudgetMs();
        int timeoutMs = (int) Math.min(target.timeoutMs(), remaining);
        return new LlmClient.TargetConfig(
                target.endpoint(), target.apiKey(), target.model(), timeoutMs, target.maxOutputTokens(), target.tier());
    }

    /**
     * Drops context items whose messages now belong to an opted-out author.
     * Grouped items always share one sender, so dropping an item never splits
     * a sender's text. An unknown message id is dropped rather than risk
     * sending unverified text.
     */
    private List<RagContextItem> externalContext(
            UUID conversationId,
            List<RagContextItem> context,
            Map<UUID, RagMessage> contextMessages) {
        if (context == null || context.isEmpty()) {
            return List.of();
        }
        if (conversationId == null) {
            return context;
        }
        Set<UUID> optedOut = aiOptOuts.optedOutUserIds(conversationId);
        if (optedOut.isEmpty()) {
            return context;
        }
        List<RagContextItem> kept = new ArrayList<>();
        for (RagContextItem item : context) {
            boolean allowed = true;
            for (UUID messageId : item.messageIds()) {
                RagMessage message = contextMessages == null ? null : contextMessages.get(messageId);
                if (message == null
                        || (message.senderId() != null && optedOut.contains(message.senderId()))) {
                    allowed = false;
                    break;
                }
            }
            if (allowed) {
                kept.add(item);
            }
        }
        return List.copyOf(kept);
    }

    private record TieredCompletion(
            RagOutputValidator.Validation validation,
            boolean fallbackUsed,
            boolean primaryUsed,
            boolean primaryFailed,
            boolean primaryLanguageMismatch) {
    }

    private static final class OutboundAttempts {
        private boolean dispatched;
        private boolean primaryDispatched;

        private void markDispatched() {
            dispatched = true;
        }

        private void markPrimaryDispatched() {
            markDispatched();
            primaryDispatched = true;
        }
    }

    private static final class OutboundPermissionChanged extends RuntimeException {
        private final boolean consentRequired;

        private OutboundPermissionChanged(boolean consentRequired) {
            this.consentRequired = consentRequired;
        }
    }
}
