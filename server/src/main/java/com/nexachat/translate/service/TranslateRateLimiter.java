package com.nexachat.translate.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.repository.TranslateRequestLimitRepository;
/**
 * Per-user translate budget. Tokens are consumed only on a cache miss —
 * replayed translations are cheap reads and never rate-limit the member. A
 * batch consumes one token per message actually sent to a provider.
 */
@Service
@Profile("!test")
public class TranslateRateLimiter {

    private static final String MINUTE_WINDOW = "MINUTE";
    private static final String DAY_WINDOW = "DAY";

    private enum ExhaustedWindow {
        NONE, MINUTE, DAY
    }

    private final TranslateRequestLimitRepository repository;
    private final TranslateProperties properties;
    private final Clock clock;

    public TranslateRateLimiter(TranslateRequestLimitRepository repository,
                                TranslateProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    /** The exact UTC buckets debited by one successful reservation. */
    public record Charge(UUID userId, Instant minuteStart, Instant dayStart) {
    }

    private Charge chargeAt(UUID userId) {
        Instant now = clock.instant();
        return new Charge(userId, now.truncatedTo(ChronoUnit.MINUTES),
                LocalDate.ofInstant(now, ZoneOffset.UTC)
                        .atStartOfDay(ZoneOffset.UTC).toInstant());
    }

    /**
     * Consumes count generation tokens, rolled back when either window is exhausted.
     */
    @Transactional
    public void consume(UUID userId, int count) {
        Charge charge = chargeAt(userId);
        ExhaustedWindow exhausted = tryConsumeResult(charge, count);
        if (exhausted != ExhaustedWindow.NONE) {
            throw rateLimited(charge, exhausted);
        }
    }

    /** Non-throwing bulk reservation; a refusal spends nothing. */
    @Transactional
    public boolean tryConsume(UUID userId, int count) {
        return tryConsumeResult(chargeAt(userId), count) == ExhaustedWindow.NONE;
    }

    private ExhaustedWindow tryConsumeResult(Charge charge, int count) {
        if (count <= 0) {
            return ExhaustedWindow.NONE;
        }
        UUID userId = charge.userId();
        // Minute first; the transaction already owns the row lock if a daily
        // refusal needs to refund this minute's just-consumed tokens.
        if (!repository.tryConsume(userId, MINUTE_WINDOW, charge.minuteStart(),
                properties.getRateLimitPerMinute(), count)) {
            return ExhaustedWindow.MINUTE;
        }
        if (repository.tryConsume(userId, DAY_WINDOW, charge.dayStart(),
                properties.getRateLimitPerDay(), count)) {
            return ExhaustedWindow.NONE;
        }
        repository.refund(userId, MINUTE_WINDOW, charge.minuteStart(), count);
        return ExhaustedWindow.DAY;
    }

    /** Return the bucket identity with the debit, never recompute it on refund. */
    @Transactional
    public Charge consumeOne(UUID userId) {
        Charge charge = chargeAt(userId);
        ExhaustedWindow exhausted = tryConsumeResult(charge, 1);
        if (exhausted != ExhaustedWindow.NONE) {
            throw rateLimited(charge, exhausted);
        }
        return charge;
    }

    private ApiException rateLimited(Charge charge, ExhaustedWindow exhausted) {
        Instant resetAt = exhausted == ExhaustedWindow.DAY
                ? charge.dayStart().plus(1, ChronoUnit.DAYS)
                : charge.minuteStart().plus(1, ChronoUnit.MINUTES);
        long retryAfterSeconds = Math.max(1L, Duration.between(clock.instant(), resetAt).getSeconds());
        return ApiException.of(
                ApiErrorCode.RATE_LIMITED,
                "Translate request limit exceeded",
                Map.of("retryAfterSeconds", retryAfterSeconds));
    }

    /** Batch path: returns null on rate-limit refusal. */
    @Transactional
    public Charge tryConsumeOne(UUID userId) {
        Charge charge = chargeAt(userId);
        return tryConsumeResult(charge, 1) == ExhaustedWindow.NONE ? charge : null;
    }

    /**
     * Return one failed generation's reservation to its original UTC minute
     * and day, even when a provider finished in a later window. The caller
     * owns the charge and must refund once on failure.
     */
    @Transactional
    public void refundOne(Charge charge) {
        repository.refund(charge.userId(), MINUTE_WINDOW, charge.minuteStart(), 1);
        repository.refund(charge.userId(), DAY_WINDOW, charge.dayStart(), 1);
    }
}
