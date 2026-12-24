package com.nexachat.translate.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.repository.TranslateRequestLimitRepository;
public class TranslateRateLimiterTest {

    private final TranslateProperties properties = new TranslateProperties();

    @Test
    public void usesUtcMinuteAndDayWindows() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        Instant now = Instant.parse("2026-11-16T23:59:45Z");
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(true);

        new TranslateRateLimiter(repository, properties, Clock.fixed(now, ZoneOffset.UTC))
                .consumeOne(userId);

        verify(repository).tryConsume(userId, "DAY",
                Instant.parse("2026-11-16T00:00:00Z"), properties.getRateLimitPerDay(), 1);
        verify(repository).tryConsume(userId, "MINUTE",
                Instant.parse("2026-11-16T23:59:00Z"), properties.getRateLimitPerMinute(), 1);
    }

    @Test
    public void rejectsWhenMinuteLimitIsReached() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1)))
                .thenReturn(false);

        assertThatThrownBy(() -> new TranslateRateLimiter(repository, properties,
                        Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC))
                .consumeOne(userId))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED));
    }

    @Test
    public void tryConsumeReportsExhaustionWithoutThrowing() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(false);

        boolean allowed = new TranslateRateLimiter(repository, properties,
                Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC))
                .tryConsume(userId, 1);

        assertThat(allowed).isFalse();
        // A minute-window refusal must not spend any of the daily allowance.
        verify(repository, never()).tryConsume(eq(userId), eq("DAY"), any(), anyInt(), anyInt());
    }

    @Test
    public void dailyRefusalRefundsTheMinuteWindow() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(false);

        boolean allowed = new TranslateRateLimiter(repository, properties,
                Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC))
                .tryConsume(userId, 1);

        assertThat(allowed).isFalse();
        // The minute token consumed before the daily refusal is returned in
        // the same transaction: a refusal spends nothing.
        verify(repository).refund(userId, "MINUTE",
                Instant.parse("2026-11-16T12:00:00Z"), 1);
    }

    @Test
    public void refundOneReturnsTokensToBothWindows() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();

        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(true);
        TranslateRateLimiter limiter = new TranslateRateLimiter(repository, properties,
                Clock.fixed(Instant.parse("2026-11-16T23:59:45Z"), ZoneOffset.UTC));
        TranslateRateLimiter.Charge charge = limiter.consumeOne(userId);
        limiter.refundOne(charge);

        // A generation that never happened must bill neither window.
        verify(repository).refund(userId, "MINUTE",
                Instant.parse("2026-11-16T23:59:00Z"), 1);
        verify(repository).refund(userId, "DAY",
                Instant.parse("2026-11-16T00:00:00Z"), 1);
    }

    @Test
    public void batchConsumesRequestedAmount() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(5))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(5))).thenReturn(true);

        new TranslateRateLimiter(repository, properties, Clock.systemUTC()).consume(userId, 5);

        verify(repository).tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(5));
    }

    @Test
    void consumeOneRefundsTheMinuteTokenWhenTheDailyWindowRefuses() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(false);

        assertThatThrownBy(() -> new TranslateRateLimiter(repository, properties,
                        Clock.fixed(Instant.parse("2026-11-16T12:00:30Z"), ZoneOffset.UTC))
                .consumeOne(userId))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails()).containsEntry("retryAfterSeconds", 43_170L);
                });
        verify(repository).refund(userId, "MINUTE", Instant.parse("2026-11-16T12:00:00Z"), 1);
        verify(repository, never()).refund(eq(userId), eq("DAY"), any(), anyInt());
    }

    @Test
    void tryConsumeOneReturnsNullAndRefundsTheMinuteTokenOnDailyRefusal() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(false);

        TranslateRateLimiter.Charge charge = new TranslateRateLimiter(repository, properties,
                Clock.fixed(Instant.parse("2026-11-16T12:00:30Z"), ZoneOffset.UTC)).tryConsumeOne(userId);

        assertThat(charge).isNull();
        verify(repository).refund(userId, "MINUTE", Instant.parse("2026-11-16T12:00:00Z"), 1);
        verify(repository, never()).refund(eq(userId), eq("DAY"), any(), anyInt());
    }

    @Test
    void consumeRefundsTheFullMinuteCountWhenTheDailyWindowRefuses() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(3))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(3))).thenReturn(false);

        assertThatThrownBy(() -> new TranslateRateLimiter(repository, properties,
                        Clock.fixed(Instant.parse("2026-11-16T12:00:30Z"), ZoneOffset.UTC))
                .consume(userId, 3))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED));
        verify(repository).refund(userId, "MINUTE", Instant.parse("2026-11-16T12:00:00Z"), 3);
    }

    @Test
    public void rateLimitedExceptionsIncludeRetryAfterSecondsForMinuteAndDayWindows() {
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        UUID userId = UUID.randomUUID();
        Clock clock = Clock.fixed(Instant.parse("2026-11-16T23:59:45Z"), ZoneOffset.UTC);

        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(false);
        assertThatThrownBy(() -> new TranslateRateLimiter(repository, properties, clock).consumeOne(userId))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails()).containsEntry("retryAfterSeconds", 15L);
                });

        when(repository.tryConsume(eq(userId), eq("MINUTE"), any(), anyInt(), eq(1))).thenReturn(true);
        when(repository.tryConsume(eq(userId), eq("DAY"), any(), anyInt(), eq(1))).thenReturn(false);
        assertThatThrownBy(() -> new TranslateRateLimiter(repository, properties, clock).consumeOne(userId))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails()).containsEntry("retryAfterSeconds", 15L);
                });

        Clock middayClock = Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC);
        assertThatThrownBy(() -> new TranslateRateLimiter(repository, properties, middayClock).consume(userId, 1))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails()).containsEntry("retryAfterSeconds", 43_200L);
                });
    }
}

