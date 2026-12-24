package com.nexachat.auth.service;

import com.nexachat.testutil.MutableTimeMeter;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;
public class RateLimitServiceTest {

    private final RateLimitService rateLimitService = new RateLimitService();

    @Test
    public void tryConsume_allowsUpToCapacity_thenRejectsWithRetryAfter() {
        String key = "login|10.0.0.1";
        Duration window = Duration.ofMinutes(5);

        for (int i = 0; i < 10; i++) {
            assertThat(rateLimitService.tryConsume(key, 10, window).allowed())
                    .as("attempt %d within capacity", i + 1)
                    .isTrue();
        }

        RateLimitService.Consumption denied = rateLimitService.tryConsume(key, 10, window);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfterSeconds()).isPositive();
    }

    @Test
    public void tryConsume_tracksKeysIndependently() {
        Duration window = Duration.ofMinutes(5);
        String loginIp1 = "login|10.0.0.1";
        String loginIp2 = "login|10.0.0.2";
        String refreshIp1 = "refresh|10.0.0.1";

        for (int i = 0; i < 10; i++) {
            rateLimitService.tryConsume(loginIp1, 10, window);
        }
        assertThat(rateLimitService.tryConsume(loginIp1, 10, window).allowed()).isFalse();

        // A different IP and a different rule on the same IP are unaffected.
        assertThat(rateLimitService.tryConsume(loginIp2, 10, window).allowed()).isTrue();
        assertThat(rateLimitService.tryConsume(refreshIp1, 30, window).allowed()).isTrue();
        assertThat(rateLimitService.bucketCount()).isEqualTo(3);
    }

    @Test
    public void tryConsume_evictsLeastRecentlyUsedBucketAtCapacity() {
        RateLimitService bounded = new RateLimitService(2, Duration.ofMinutes(5));
        Duration window = Duration.ofMinutes(5);

        assertThat(bounded.tryConsume("first", 1, window).allowed()).isTrue();
        assertThat(bounded.tryConsume("second", 1, window).allowed()).isTrue();
        assertThat(bounded.tryConsume("first", 1, window).allowed()).isFalse();
        assertThat(bounded.tryConsume("third", 1, window).allowed()).isTrue();

        assertThat(bounded.bucketCount()).isEqualTo(2);
        assertThat(bounded.tryConsume("first", 1, window).allowed()).isFalse();
        assertThat(bounded.tryConsume("second", 1, window).allowed()).isTrue();
        assertThat(bounded.bucketCount()).isEqualTo(2);
    }

    @Test
    public void resetDropsEveryBucketSoTheNextTestStartsClean() {
        Duration window = Duration.ofMinutes(5);
        for (int i = 0; i < 10; i++) {
            rateLimitService.tryConsume("login|10.0.0.1", 10, window);
        }
        assertThat(rateLimitService.tryConsume("login|10.0.0.1", 10, window).allowed()).isFalse();

        rateLimitService.reset();

        assertThat(rateLimitService.bucketCount()).isZero();
        assertThat(rateLimitService.tryConsume("login|10.0.0.1", 10, window).allowed()).isTrue();
    }

    @Test
    public void resetBucketDropsOneSubjectLeavingEveryOtherBucketIntact() {
        Duration window = Duration.ofMinutes(5);
        for (int i = 0; i < 10; i++) {
            rateLimitService.tryConsume("signin-budget|phone|+84912345678", 10, window);
            rateLimitService.tryConsume("login|10.0.0.1", 10, window);
        }
        assertThat(rateLimitService.tryConsume("signin-budget|phone|+84912345678", 10, window).allowed())
                .isFalse();
        assertThat(rateLimitService.tryConsume("login|10.0.0.1", 10, window).allowed())
                .isFalse();

        rateLimitService.resetBucket("signin-budget|phone|+84999999999");
        assertThat(rateLimitService.bucketCount())
                .as("resetting a missing key is a no-op")
                .isEqualTo(2);

        rateLimitService.resetBucket("signin-budget|phone|+84912345678");

        assertThat(rateLimitService.tryConsume("signin-budget|phone|+84912345678", 10, window).allowed())
                .as("the reset subject starts from a full budget")
                .isTrue();
        assertThat(rateLimitService.tryConsume("login|10.0.0.1", 10, window).allowed())
                .as("other buckets keep their charge")
                .isFalse();
    }

    @Test
    public void aFrozenTimeMeterDeniesExactlyAtCapacityAndRefillsOnlyWhenTimeMoves() {
        MutableTimeMeter meter = new MutableTimeMeter();
        RateLimitService service = new RateLimitService(10, Duration.ofMinutes(15), meter);
        Duration window = Duration.ofMinutes(1);
        String key = "invite-resolve|ip:127.0.0.1";

        for (int i = 0; i < 60; i++) {
            assertThat(service.tryConsume(key, 60, window).allowed())
                    .as("attempt %d within capacity", i + 1)
                    .isTrue();
        }
        assertThat(service.tryConsume(key, 60, window).allowed())
                .as("frozen clock means no token trickles back")
                .isFalse();

        meter.advance(Duration.ofSeconds(2));
        assertThat(service.tryConsume(key, 60, window).allowed()).isTrue();
        assertThat(service.tryConsume(key, 60, window).allowed()).isTrue();
        assertThat(service.tryConsume(key, 60, window).allowed()).isFalse();
    }
}
