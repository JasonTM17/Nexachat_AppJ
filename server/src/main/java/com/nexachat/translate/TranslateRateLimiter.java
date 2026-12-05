package com.nexachat.translate;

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
import java.util.UUID;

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
        if (!tryConsume(chargeAt(userId), count)) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Translate request limit exceeded");
        }
    }

    /** Non-throwing bulk reservation; a refusal spends nothing. */
    @Transactional
    public boolean tryConsume(UUID userId, int count) {
        return tryConsume(chargeAt(userId), count);
    }

    private boolean tryConsume(Charge charge, int count) {
        if (count <= 0) {
            return true;
        }
        UUID userId = charge.userId();
        // Minute first; the transaction already owns the row lock if a daily
        // refusal needs to refund this minute's just-consumed tokens.
        if (!repository.tryConsume(userId, MINUTE_WINDOW, charge.minuteStart(),
                properties.getRateLimitPerMinute(), count)) {
            return false;
        }
        if (repository.tryConsume(userId, DAY_WINDOW, charge.dayStart(),
                properties.getRateLimitPerDay(), count)) {
            return true;
        }
        repository.refund(userId, MINUTE_WINDOW, charge.minuteStart(), count);
        return false;
    }

    /** Return the bucket identity with the debit, never recompute it on refund. */
    @Transactional
    public Charge consumeOne(UUID userId) {
        Charge charge = tryConsumeOne(userId);
        if (charge == null) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Translate request limit exceeded");
        }
        return charge;
    }

    /** Batch path: returns null on rate-limit refusal. */
    @Transactional
    public Charge tryConsumeOne(UUID userId) {
        Charge charge = chargeAt(userId);
        return tryConsume(charge, 1) ? charge : null;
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
