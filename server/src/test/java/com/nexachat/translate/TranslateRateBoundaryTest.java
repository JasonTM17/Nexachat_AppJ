package com.nexachat.translate;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.repository.TranslateRequestLimitRepository;
import com.nexachat.translate.service.TranslateRateLimiter;
/** Deterministic controlled UTC boundary probe of the real limiter's window keys. */
public class TranslateRateBoundaryTest {
    @Test
    public void delayedFailureRefundsItsOwnMinuteAndDayNotTheLaterGeneration() {
        UUID member = UUID.randomUUID();
        Instant before = Instant.parse("2026-12-05T23:59:59Z");
        Instant after = Instant.parse("2026-12-06T00:00:01Z");
        AtomicReference<Instant> now = new AtomicReference<>(before);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(ignored -> now.get());
        TranslateRequestLimitRepository repository = mock(TranslateRequestLimitRepository.class);
        Map<String, Integer> ledger = new HashMap<>();
        when(repository.tryConsume(eq(member), anyString(), any(Instant.class), anyInt(), eq(1)))
                .thenAnswer(call -> {
                    String key = call.getArgument(1) + "|" + call.getArgument(2);
                    ledger.merge(key, 1, Integer::sum);
                    return true;
                });
        doAnswer(call -> {
            String key = call.getArgument(1) + "|" + call.getArgument(2);
            ledger.computeIfPresent(key, (ignored, count) -> count == 1 ? null : count - 1);
            return null;
        }).when(repository).refund(eq(member), anyString(), any(Instant.class), eq(1));
        TranslateRateLimiter limiter = new TranslateRateLimiter(repository, new TranslateProperties(), clock);

        TranslateRateLimiter.Charge first = limiter.consumeOne(member); // provider starts before UTC midnight, then stalls
        now.set(after);
        limiter.consumeOne(member); // separate provider succeeds in the NEW minute and DAY
        limiter.refundOne(first);   // first provider eventually fails

        assertThat(ledger).isEqualTo(Map.of(
                "MINUTE|2026-12-06T00:00:00Z", 1,
                "DAY|2026-12-06T00:00:00Z", 1));
    }
}
