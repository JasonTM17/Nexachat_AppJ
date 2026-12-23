package com.nexachat.summary;

public record PreparedSummaryProvider(
        SummaryProvider provider,
        String cacheProvider,
        SummaryFallbackReason fallbackReason,
        boolean refresh) {

    public PreparedSummaryProvider(
            SummaryProvider provider,
            String cacheProvider,
            SummaryFallbackReason fallbackReason) {
        this(provider, cacheProvider, fallbackReason, false);
    }
}
