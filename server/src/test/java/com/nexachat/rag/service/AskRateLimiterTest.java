package com.nexachat.rag.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.repository.RagRequestLimitRepository;
/**
 * {@code AskRateLimiter} keys its counters by the UTC minute, so the HTTP test
 * that expects the 21st request to be denied is only valid inside one window.
 * These tests pin the clock and prove both halves: 20 requests are admitted and
 * the 21st is rejected, while crossing the minute boundary starts a fresh
 * window (the exact condition that made {@code AskApiIT} intermittently see 200).
 * The repository mock mirrors the single-statement DAY+MINUTE SQL: the minute
 * bucket is only touched when the daily bucket admitted the request.
 */
public class AskRateLimiterTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-11T10:30:15Z"));
    private final Map<String, Integer> counters = new HashMap<>();
    private RagProperties properties;
    private AskRateLimiter rateLimiter;

    @BeforeEach
    public void setUp() {
        properties = new RagProperties();
        RagRequestLimitRepository repository = mock(RagRequestLimitRepository.class);
        when(repository.consume(any(UUID.class), any(Instant.class), anyInt(), any(Instant.class), anyInt()))
                .thenAnswer(invocation -> {
                    UUID userId = invocation.getArgument(0);
                    Instant dayStart = invocation.getArgument(1);
                    int dayLimit = invocation.getArgument(2);
                    Instant minuteStart = invocation.getArgument(3);
                    int minuteLimit = invocation.getArgument(4);
                    String dayKey = userId + "|DAY|" + dayStart;
                    int dayCount = counters.getOrDefault(dayKey, 0);
                    if (dayCount >= dayLimit) {
                        return new RagRequestLimitRepository.LimitDecision(false, false);
                    }
                    counters.put(dayKey, dayCount + 1);
                    String minuteKey = userId + "|MINUTE|" + minuteStart;
                    int minuteCount = counters.getOrDefault(minuteKey, 0);
                    if (minuteCount >= minuteLimit) {
                        return new RagRequestLimitRepository.LimitDecision(true, false);
                    }
                    counters.put(minuteKey, minuteCount + 1);
                    return new RagRequestLimitRepository.LimitDecision(true, true);
                });
        rateLimiter = new AskRateLimiter(repository, properties, clock);
    }

    @Test
    public void withinOneMinuteTheTwentyFirstRequestIsRateLimited() {
        UUID user = UUID.randomUUID();

        for (int attempt = 1; attempt <= 20; attempt++) {
            int expectedAttempt = attempt;
            assertThatCode(() -> rateLimiter.consume(user))
                    .as("request %d is inside the 20/minute budget", expectedAttempt)
                    .doesNotThrowAnyException();
        }

        assertThatThrownBy(() -> rateLimiter.consume(user))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails())
                            .containsEntry("retryAfterSeconds", 45L)
                            .containsEntry("window", "MINUTE")
                            .containsEntry("limit", 20);
                });
    }

    @Test
    public void crossingTheMinuteBoundaryStartsAFreshWindow() {
        UUID user = UUID.randomUUID();
        clock.set(Instant.parse("2026-11-11T10:30:59.900Z"));
        for (int attempt = 1; attempt <= 20; attempt++) {
            rateLimiter.consume(user);
        }

        clock.set(Instant.parse("2026-11-11T10:31:00Z"));

        // Same user, next minute: a new window and therefore a new budget. This is
        // why the 21st HTTP request in AskApiIT must pin the clock.
        assertThatCode(() -> rateLimiter.consume(user)).doesNotThrowAnyException();
    }

    @Test
    public void dailyLimitIsCheckedBeforeTheMinuteBucketAndReportsDayRetryAfter() {
        properties.getAsk().setRateLimitPerDay(3);
        properties.getAsk().setRateLimitPerMinute(20);
        UUID user = UUID.randomUUID();
        for (int attempt = 1; attempt <= 3; attempt++) {
            rateLimiter.consume(user);
        }

        // 10:30:15Z -> 13h 29m 45s until the next UTC day.
        assertThatThrownBy(() -> rateLimiter.consume(user))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails())
                            .containsEntry("retryAfterSeconds", 48_585L)
                            .containsEntry("window", "DAY")
                            .containsEntry("limit", 3);
                });
        // The rejected request did not touch the minute bucket either.
        assertThat(counters.get(user + "|MINUTE|2026-11-11T10:30:00Z")).isEqualTo(3);
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void set(Instant next) {
            this.instant = next;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
