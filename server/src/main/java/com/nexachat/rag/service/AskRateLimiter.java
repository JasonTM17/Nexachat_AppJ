package com.nexachat.rag.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.repository.RagRequestLimitRepository;
/** Separate ask bucket: 20 requests/minute and 200/day per user by default. */
@Service
@Profile("!test")
public class AskRateLimiter {

    private final RagRequestLimitRepository repository;
    private final RagProperties properties;
    private final Clock clock;

    public AskRateLimiter(RagRequestLimitRepository repository, RagProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Keeps one transaction around the single combined DAY+MINUTE statement so a
     * rejected minute window rolls the daily increment back exactly like the old
     * two-statement transaction did.
     */
    @Transactional
    public void consume(UUID userId) {
        Instant now = clock.instant();
        Instant dayStart = LocalDate.ofInstant(now, ZoneOffset.UTC)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
        Instant minuteStart = now.truncatedTo(ChronoUnit.MINUTES);
        RagRequestLimitRepository.LimitDecision decision = repository.consume(
                userId,
                dayStart,
                properties.getAsk().getRateLimitPerDay(),
                minuteStart,
                properties.getAsk().getRateLimitPerMinute());
        if (!decision.dayAllowed()) {
            long retryAfter = Math.max(1, dayStart.plus(1, ChronoUnit.DAYS).getEpochSecond() - now.getEpochSecond());
            throw rateLimited("DAY", properties.getAsk().getRateLimitPerDay(), retryAfter);
        }
        if (!decision.minuteAllowed()) {
            long retryAfter = Math.max(1, minuteStart.plus(1, ChronoUnit.MINUTES).getEpochSecond() - now.getEpochSecond());
            throw rateLimited("MINUTE", properties.getAsk().getRateLimitPerMinute(), retryAfter);
        }
    }

    private ApiException rateLimited(String window, int limit, long retryAfterSeconds) {
        return ApiException.of(
                ApiErrorCode.RATE_LIMITED,
                "Ask request limit exceeded",
                Map.of(
                        "retryAfterSeconds", retryAfterSeconds,
                        "window", window,
                        "limit", Math.max(1, limit)));
    }
}
