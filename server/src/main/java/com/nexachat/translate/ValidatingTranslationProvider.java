package com.nexachat.translate;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Optional provider contract allowing output schema validation before a tier
 * records circuit-breaker success or skips secondary failover (AI-11).
 */
public interface ValidatingTranslationProvider extends TranslationProvider {

    ProviderCompletion translate(
            TranslationPrompt prompt,
            BooleanSupplier outboundAllowed,
            Predicate<String> outputValid);
}
