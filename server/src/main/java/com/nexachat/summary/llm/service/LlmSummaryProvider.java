package com.nexachat.summary.llm.service;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiException;
import com.nexachat.summary.model.ProviderResult;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.service.SummaryProvider;
import com.nexachat.summary.exception.SummaryProviderException;
import com.nexachat.summary.model.SummaryWindow;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.support.SummaryComplexityAssessor;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.model.SummaryMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.model.Prompt;
import com.nexachat.summary.llm.support.AiTokenBudgetTracker;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.LlmBulkhead;
import com.nexachat.summary.llm.support.LlmOutputValidator;
import com.nexachat.summary.llm.support.PromptBuilder;
@Component
public final class LlmSummaryProvider implements SummaryProvider {

    public static final String PROVIDER_ID = "LLM";

    private final LlmProperties properties;
    private final LlmClient client;
    private final PromptBuilder promptBuilder;
    private final LlmOutputValidator outputValidator;
    private final CircuitBreaker cloudCircuitBreaker;
    private final CircuitBreaker localCircuitBreaker;
    private final SummaryConsentRepository consentRepository;
    private final SummaryComplexityAssessor complexityAssessor;
    private final ConversationAiOptOuts aiOptOuts;
    private final LlmBulkhead sharedBulkhead;
    private final AiTokenBudgetTracker tokenBudget;

    public LlmSummaryProvider(
            LlmProperties properties,
            LlmClient client,
            PromptBuilder promptBuilder,
            LlmOutputValidator outputValidator,
            CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository) {
        this(properties, client, promptBuilder, outputValidator, circuitBreaker, consentRepository,
                new SummaryComplexityAssessor(12, 1500, 4), ConversationAiOptOuts.none());
    }

    public LlmSummaryProvider(
            LlmProperties properties,
            LlmClient client,
            PromptBuilder promptBuilder,
            LlmOutputValidator outputValidator,
            CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            SummaryComplexityAssessor complexityAssessor) {
        this(properties, client, promptBuilder, outputValidator, circuitBreaker, consentRepository,
                complexityAssessor, ConversationAiOptOuts.none());
    }

    @Autowired
    public LlmSummaryProvider(
            LlmProperties properties,
            LlmClient client,
            PromptBuilder promptBuilder,
            LlmOutputValidator outputValidator,
            CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            SummaryComplexityAssessor complexityAssessor,
            ConversationAiOptOuts aiOptOuts,
            ObjectProvider<LlmBulkhead> sharedBulkheadProvider,
            ObjectProvider<AiTokenBudgetTracker> tokenBudgetProvider) {
        this(properties, client, promptBuilder, outputValidator, circuitBreaker,
                new CircuitBreaker(circuitBreaker.clock()), consentRepository, complexityAssessor, aiOptOuts,
                sharedBulkheadProvider != null ? sharedBulkheadProvider.getIfAvailable() : null,
                tokenBudgetProvider != null ? tokenBudgetProvider.getIfAvailable() : null);
    }

    public LlmSummaryProvider(
            LlmProperties properties,
            LlmClient client,
            PromptBuilder promptBuilder,
            LlmOutputValidator outputValidator,
            CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            SummaryComplexityAssessor complexityAssessor,
            ConversationAiOptOuts aiOptOuts) {
        this(properties, client, promptBuilder, outputValidator, circuitBreaker,
                new CircuitBreaker(circuitBreaker.clock()), consentRepository, complexityAssessor, aiOptOuts,
                null, null);
    }

    public LlmSummaryProvider(
            LlmProperties properties,
            LlmClient client,
            PromptBuilder promptBuilder,
            LlmOutputValidator outputValidator,
            CircuitBreaker cloudCircuitBreaker,
            CircuitBreaker localCircuitBreaker,
            SummaryConsentRepository consentRepository,
            SummaryComplexityAssessor complexityAssessor,
            ConversationAiOptOuts aiOptOuts) {
        this(properties, client, promptBuilder, outputValidator, cloudCircuitBreaker, localCircuitBreaker,
                consentRepository, complexityAssessor, aiOptOuts, null, null);
    }

    public LlmSummaryProvider(
            LlmProperties properties,
            LlmClient client,
            PromptBuilder promptBuilder,
            LlmOutputValidator outputValidator,
            CircuitBreaker cloudCircuitBreaker,
            CircuitBreaker localCircuitBreaker,
            SummaryConsentRepository consentRepository,
            SummaryComplexityAssessor complexityAssessor,
            ConversationAiOptOuts aiOptOuts,
            LlmBulkhead sharedBulkhead,
            AiTokenBudgetTracker tokenBudget) {
        this.properties = properties;
        this.client = client;
        this.promptBuilder = promptBuilder;
        this.outputValidator = outputValidator;
        this.cloudCircuitBreaker = cloudCircuitBreaker;
        this.localCircuitBreaker = localCircuitBreaker;
        this.consentRepository = consentRepository;
        this.complexityAssessor = complexityAssessor;
        this.aiOptOuts = aiOptOuts;
        this.sharedBulkhead = sharedBulkhead;
        this.tokenBudget = tokenBudget;
    }

    @Override
    public ProviderResult summarize(SummaryWindow window, SummaryLanguage language) {
        return summarize(window, language, () -> {});
    }

    @Override
    public ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources) {
        return summarize(window, language, requireCurrentSources, aiOptOuts.optedOutUserIds(window.conversationId()));
    }

    @Override
    public ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources,
            Set<UUID> excludedSenders) {
        return summarize(window, language, requireCurrentSources, excludedSenders, false);
    }

    @Override
    public ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources,
            Set<UUID> excludedSenders, boolean refresh) {
        if (!properties.isUsable() && !properties.isLocalUsable()) {
            throw new SummaryProviderException(SummaryFallbackReason.LLM_DISABLED);
        }
        UUID callerId = currentUserId();
        if (callerId == null || !consentRepository.isConsented(callerId)) {
            throw new SummaryProviderException(SummaryFallbackReason.NO_CONSENT);
        }
        SummaryWindow externalWindow = externalWindow(window, excludedSenders);
        if (externalWindow.messages().isEmpty()) {
            throw new SummaryProviderException(SummaryFallbackReason.NO_EXTERNAL_CONTEXT);
        }
        if (tokenBudget != null) {
            tokenBudget.checkBudget(callerId);
        }

        boolean isComplex = complexityAssessor.isComplex(window, refresh);
        LlmClient.TargetConfig primary;
        LlmClient.TargetConfig secondary;
        CircuitBreaker primaryBreaker;
        CircuitBreaker secondaryBreaker;
        boolean primaryIsCloud;

        if (isComplex) {
            // Complex or explicitly refreshed window: prioritize the primary cloud model, fall back to Local Server Model
            if (properties.isUsable()) {
                primary = client.cloudTarget();
                primaryBreaker = cloudCircuitBreaker;
                primaryIsCloud = true;
                secondary = properties.isLocalUsable() ? client.localTarget() : null;
                secondaryBreaker = secondary != null ? localCircuitBreaker : null;
            } else {
                primary = client.localTarget();
                primaryBreaker = localCircuitBreaker;
                primaryIsCloud = false;
                secondary = null;
                secondaryBreaker = null;
            }
        } else {
            // Routine window: prioritize Local Server Model, escalate to the primary cloud model
            if (properties.isLocalUsable()) {
                primary = client.localTarget();
                primaryBreaker = localCircuitBreaker;
                primaryIsCloud = false;
                secondary = properties.isUsable() ? client.cloudTarget() : null;
                secondaryBreaker = secondary != null ? cloudCircuitBreaker : null;
            } else {
                primary = client.cloudTarget();
                primaryBreaker = cloudCircuitBreaker;
                primaryIsCloud = true;
                secondary = null;
                secondaryBreaker = null;
            }
        }

        LlmClient.TargetConfig fallback = primaryIsCloud ? client.fallbackTarget() : null;
        if (primary == null) {
            throw new SummaryProviderException(SummaryFallbackReason.LLM_DISABLED);
        }

        boolean primaryBreakerAllows = primaryBreaker.allowRequest();
        boolean secondaryAllowed = secondary != null && secondaryBreaker != null && secondaryBreaker.allowRequest();
        if (!primaryBreakerAllows && fallback == null && !secondaryAllowed) {
            throw new SummaryProviderException(SummaryFallbackReason.LLM_HTTP_ERROR);
        }

        boolean primaryAttempted = false;
        boolean primaryRecorded = false;
        CircuitBreaker activeSecondaryBreaker = null;
        boolean secondaryRecorded = false;
        try (LlmBulkhead.Permit sharedPermit = sharedBulkhead != null
                ? sharedBulkhead.acquireOrThrow()
                : () -> {}) {
            if (!isConsentedCaller()) {
                throw new SummaryProviderException(SummaryFallbackReason.NO_CONSENT);
            }
            Prompt prompt = promptBuilder.build(externalWindow, language, properties.getMaxInputChars());
            // The same serialized prompt can be sent to multiple targets. Check
            // the rights of its actual authors before each attempt.
            BooleanSupplier outboundAllowed = () -> {
                requireCurrentSources.run();
                return maySend(window.conversationId(), prompt);
            };
            LlmClient.TargetConfig usedTarget;
            ProviderResult result;
            boolean primaryFailed = false;
            try {
                if (!primaryBreakerAllows && fallback == null) {
                    throw new SummaryProviderException(SummaryFallbackReason.LLM_HTTP_ERROR);
                }
                primaryAttempted = primaryBreakerAllows;
                LlmClient.LlmCallResult completion = client.completeWithFallback(
                        prompt, primaryBreakerAllows ? primary : null, fallback, outboundAllowed);
                recordTokenUsage(callerId, completion);
                usedTarget = completion.fallbackUsed() ? fallback : primary;
                primaryFailed = primaryBreakerAllows && completion.fallbackUsed();
                try {
                    result = outputValidator.validate(completion.content(), prompt, usedTarget.model().trim());
                } catch (SummaryProviderException validationError) {
                    if (authorizationDenied(validationError) || completion.fallbackUsed() || fallback == null) {
                        throw validationError;
                    }
                    // Primary returned HTTP 200 with invalid schema/language; try fallback once before degrading.
                    primaryFailed = primaryBreakerAllows;
                    LlmClient.LlmCallResult fallbackCompletion =
                            client.completeWithTargetResult(prompt, fallback, outboundAllowed);
                    recordTokenUsage(callerId, fallbackCompletion);
                    usedTarget = fallback;
                    result = outputValidator.validate(
                            fallbackCompletion.content(), prompt, usedTarget.model().trim());
                }
            } catch (SummaryProviderException ex) {
                if (authorizationDenied(ex) || !secondaryAllowed) {
                    throw ex;
                }
                primaryFailed = primaryBreakerAllows;
                activeSecondaryBreaker = secondaryBreaker;
                result = executeTargetAndValidate(callerId, prompt, secondary, outboundAllowed);
                usedTarget = secondary;
            } catch (ApiException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                if (!secondaryAllowed) {
                    throw ex;
                }
                primaryFailed = primaryBreakerAllows;
                activeSecondaryBreaker = secondaryBreaker;
                result = executeTargetAndValidate(callerId, prompt, secondary, outboundAllowed);
                usedTarget = secondary;
            }

            if (usedTarget == primary) {
                primaryBreaker.recordSuccess();
                primaryRecorded = true;
            } else {
                if (primaryFailed) {
                    primaryBreaker.recordFailure();
                    primaryRecorded = true;
                }
                if (usedTarget == secondary && activeSecondaryBreaker != null) {
                    activeSecondaryBreaker.recordSuccess();
                    secondaryRecorded = true;
                }
            }
            String provider = usedTarget == fallback
                    ? "fallback"
                    : (usedTarget == primary ? "primary" : null);
            return new ProviderResult(result.content(), result.language(), result.model(), provider);
        } catch (SummaryProviderException exception) {
            if (!authorizationDenied(exception)) {
                if (activeSecondaryBreaker != null && !secondaryRecorded) {
                    activeSecondaryBreaker.recordFailure();
                }
                if (primaryAttempted && !primaryRecorded) {
                    primaryBreaker.recordFailure();
                }
            }
            throw exception;
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            if (activeSecondaryBreaker != null && !secondaryRecorded) {
                activeSecondaryBreaker.recordFailure();
            }
            if (primaryAttempted && !primaryRecorded) {
                primaryBreaker.recordFailure();
            }
            throw new SummaryProviderException(SummaryFallbackReason.LLM_HTTP_ERROR);
        }
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    private ProviderResult executeTargetAndValidate(
            UUID callerId,
            Prompt prompt,
            LlmClient.TargetConfig target,
            BooleanSupplier outboundAllowed) {
        LlmClient.LlmCallResult completion = client.completeWithTargetResult(prompt, target, outboundAllowed);
        recordTokenUsage(callerId, completion);
        return outputValidator.validate(completion.content(), prompt, target.model().trim());
    }

    private void recordTokenUsage(UUID callerId, LlmClient.LlmCallResult completion) {
        if (tokenBudget != null) {
            tokenBudget.recordUsage(callerId, completion.promptTokens(), completion.completionTokens());
        }
    }

    private boolean maySend(UUID conversationId, Prompt prompt) {
        if (!isConsentedCaller()) {
            return false;
        }
        if (!Collections.disjoint(prompt.senderIdsByLabel().values(), aiOptOuts.optedOutUserIds(conversationId))) {
            throw new SummaryProviderException(SummaryFallbackReason.NO_EXTERNAL_CONTEXT);
        }
        return true;
    }

    private static boolean authorizationDenied(SummaryProviderException exception) {
        return exception.fallbackReason() == SummaryFallbackReason.NO_CONSENT
                || exception.fallbackReason() == SummaryFallbackReason.NO_EXTERNAL_CONTEXT;
    }

    /** Filter using the same exclusions that identify the cache entry. */
    private static SummaryWindow externalWindow(SummaryWindow window, Set<UUID> optedOut) {
        if (optedOut.isEmpty()) {
            return window;
        }
        List<SummaryMessage> kept = window.messages().stream()
                .filter(message -> message.senderId() == null
                        || !optedOut.contains(message.senderId()))
                .toList();
        return new SummaryWindow(window.conversationId(), 0, 0, kept);
    }

    private UUID currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtPrincipal principal)) {
            return null;
        }
        return principal.userId();
    }

    private boolean isConsentedCaller() {
        UUID callerId = currentUserId();
        return callerId != null && consentRepository.isConsented(callerId);
    }
}
