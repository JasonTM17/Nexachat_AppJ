package com.nexachat.feature.ask.dto;

import androidx.annotation.Nullable;
/** Additive answer lineage reported by the ask endpoint (origin, provider, cache, degradation). */
public final class AskProvenance {
    @Nullable private final String originMode;
    @Nullable private final String generationProvider;
    @Nullable private final String cacheType;
    @Nullable private final String degradationReason;
    private final boolean llmAttempted;

    public AskProvenance() {
        this(null, null, null, null, false);
    }

    public AskProvenance(
            @Nullable String originMode,
            @Nullable String generationProvider,
            @Nullable String cacheType,
            @Nullable String degradationReason,
            boolean llmAttempted) {
        this.originMode = originMode;
        this.generationProvider = generationProvider;
        this.cacheType = cacheType;
        this.degradationReason = degradationReason;
        this.llmAttempted = llmAttempted;
    }

    @Nullable
    public String getOriginMode() {
        return originMode;
    }

    @Nullable
    public String getGenerationProvider() {
        return generationProvider;
    }

    /** {@code exact} or {@code semantic} when this response replayed a cached answer. */
    @Nullable
    public String getCacheType() {
        return cacheType;
    }

    @Nullable
    public String getDegradationReason() {
        return degradationReason;
    }

    public boolean isLlmAttempted() {
        return llmAttempted;
    }
}
