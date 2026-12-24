package com.nexachat.translate.service;

import java.util.function.BooleanSupplier;
import com.nexachat.translate.model.TranslationPrompt;
/**
 * Provider boundary for the translate path — the only seam tests mock.
 * Implementations own tier ordering (primary cloud, configured fallback,
 * local model), timeouts and the circuit breaker; they never log prompt
 * content.
 */
public interface TranslationProvider {

    /**
     * Runs one translate completion, checking permission before every outbound request.
     *
     * @return the raw completion plus the model/provider label that produced it
     * @throws TranslationUnavailableException when no configured tier produced
     *         a usable completion (timeouts, HTTP failures, disabled LLM)
     */
    ProviderCompletion translate(TranslationPrompt prompt, BooleanSupplier outboundAllowed);

    /**
     * The completion text plus provenance. {@code provider} is the stable
     * cache/API label: {@code "primary"}, {@code "fallback"} or {@code "local"}.
     */
    record ProviderCompletion(
            String content,
            String model,
            String provider,
            Integer promptTokens,
            Integer completionTokens) {

        public ProviderCompletion(String content, String model, String provider) {
            this(content, model, provider, null, null);
        }
    }
}
