package com.nexachat.translate.service;

import com.nexachat.common.error.ApiException;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.exception.SummaryProviderException;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.LlmBulkhead;
import com.nexachat.summary.llm.service.LlmClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import com.nexachat.translate.exception.TranslationUnavailableException;
import com.nexachat.translate.model.TranslationPrompt;
import com.nexachat.translate.support.TranslationOutputValidator;
/**
 * Translate completions through the shared {@link LlmClient} stack: primary
 * cloud model first, the configured cloud fallback once on a retryable
 * failure, then the local model tier. Mirrors {@code RagLlmAnswerService}'s
 * ordering. The caller's permission is checked before each send, and the
 * dedicated {@code translateCircuitBreaker} only gates the primary tier.
 */
@Service
@Profile("!test")
public class LlmTranslationProvider implements ValidatingTranslationProvider {

    private final LlmClient llmClient;
    private final CircuitBreaker circuitBreaker;
    private final LlmBulkhead sharedBulkhead;

    public LlmTranslationProvider(
            LlmClient llmClient,
            @Qualifier("translateCircuitBreaker") CircuitBreaker circuitBreaker) {
        this(llmClient, circuitBreaker, (LlmBulkhead) null);
    }

    public LlmTranslationProvider(
            LlmClient llmClient,
            @Qualifier("translateCircuitBreaker") CircuitBreaker circuitBreaker,
            LlmBulkhead sharedBulkhead) {
        this.llmClient = llmClient;
        this.circuitBreaker = circuitBreaker;
        this.sharedBulkhead = sharedBulkhead;
    }

    @Autowired
    public LlmTranslationProvider(
            LlmClient llmClient,
            @Qualifier("translateCircuitBreaker") CircuitBreaker circuitBreaker,
            ObjectProvider<LlmBulkhead> sharedBulkheadProvider) {
        this(llmClient, circuitBreaker,
                sharedBulkheadProvider != null ? sharedBulkheadProvider.getIfAvailable() : null);
    }

    @Override
    public ProviderCompletion translate(TranslationPrompt prompt, BooleanSupplier outboundAllowed) {
        return translate(prompt, outboundAllowed, content -> true);
    }

    @Override
    public ProviderCompletion translate(
            TranslationPrompt prompt,
            BooleanSupplier outboundAllowed,
            Predicate<String> outputValid) {
        LlmClient.TargetConfig primary = llmClient.cloudTarget();
        LlmClient.TargetConfig secondary = llmClient.localTarget();
        LlmClient.TargetConfig fallback = primary == null ? null : llmClient.fallbackTarget();

        LlmClient.TargetConfig first = primary != null ? primary : secondary;
        if (first == null) {
            throw new TranslationUnavailableException("No translation provider is configured");
        }

        boolean breakerAllows = circuitBreaker.allowRequest();
        if (!breakerAllows && fallback == null && secondary == null) {
            throw new TranslationUnavailableException("Translation provider circuit is open");
        }

        boolean primaryAttempted = false;
        boolean breakerRecorded = false;
        try (LlmBulkhead.Permit sharedPermit = sharedBulkhead != null
                ? sharedBulkhead.acquireOrThrow()
                : () -> {}) {
            LlmClient.LlmCallResult completion;
            boolean fallbackUsed = false;
            boolean primaryUsed = false;
            boolean primaryFailed = false;
            String provider;
            if (primary != null) {
                primaryAttempted = breakerAllows;
                try {
                    completion = llmClient.completeTextWithFallback(
                            prompt.systemMessage(), prompt.userMessage(),
                            breakerAllows ? primary : null, fallback, outboundAllowed);
                    if (isInvalidCompletion(completion.content(), outputValid)) {
                        throw new TranslationUnavailableException("Provider returned an invalid completion");
                    }
                    fallbackUsed = completion.fallbackUsed();
                    primaryUsed = breakerAllows && !fallbackUsed;
                    primaryFailed = breakerAllows && fallbackUsed;
                    provider = fallbackUsed ? "fallback" : "primary";
                } catch (RuntimeException exception) {
                    primaryFailed = breakerAllows;
                    if (secondary == null || denied(exception)) {
                        throw exception;
                    }
                    completion = llmClient.completeTextWithTargetResult(
                            prompt.systemMessage(), prompt.userMessage(), secondary, outboundAllowed);
                    provider = "local";
                }
            } else {
                completion = llmClient.completeTextWithTargetResult(
                        prompt.systemMessage(), prompt.userMessage(), secondary, outboundAllowed);
                provider = "local";
            }
            if (isInvalidCompletion(completion.content(), outputValid)) {
                throw new TranslationUnavailableException("Provider returned an invalid completion");
            }
            if (primaryUsed) {
                circuitBreaker.recordSuccess();
                breakerRecorded = true;
            } else if (primaryFailed) {
                circuitBreaker.recordFailure();
                breakerRecorded = true;
            }
            return new ProviderCompletion(completion.content(), completion.model(), provider,
                    completion.promptTokens(), completion.completionTokens());
        } catch (ApiException exception) {
            throw exception;
        } catch (TranslationUnavailableException exception) {
            // One breaker record per primary attempt: the guarded block above
            // already recorded success or failure for usable completions; a
            // blank one is thrown before any record and counts as a failure
            // here; and a local-tier-only run (no cloud target) never touches
            // the primary-gated breaker.
            if (primaryAttempted && !breakerRecorded) {
                circuitBreaker.recordFailure();
            }
            throw exception;
        } catch (RuntimeException exception) {
            if (denied(exception)) {
                throw new TranslationUnavailableException("Translation permission changed", exception);
            }
            if (primaryAttempted && !breakerRecorded) {
                circuitBreaker.recordFailure();
            }
            throw new TranslationUnavailableException("Translation providers failed", exception);
        }
    }

    private static boolean isInvalidCompletion(String content, Predicate<String> outputValid) {
        return TranslationOutputValidator.whitespaceOnly(content)
                || (outputValid != null && !outputValid.test(content));
    }

    private static boolean denied(RuntimeException exception) {
        return exception instanceof SummaryProviderException summary
                && summary.fallbackReason() == SummaryFallbackReason.NO_CONSENT;
    }
}
