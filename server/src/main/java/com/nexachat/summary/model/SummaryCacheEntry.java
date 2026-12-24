package com.nexachat.summary.model;

import java.time.Instant;
import java.util.UUID;
import com.nexachat.summary.dto.SummaryCachePayload;
public record SummaryCacheEntry(
        UUID id,
        long fromSeq,
        long toSeq,
        String contentHash,
        String cacheProvider,
        SummaryLanguage requestedLanguage,
        SummaryCachePayload payload,
        Instant createdAt,
        Instant expiresAt) {
}
