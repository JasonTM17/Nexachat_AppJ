package com.nexachat.feed;

import com.nexachat.auth.config.HardeningP2Properties;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import com.nexachat.feed.support.FeedRateLimits;
/**
 * M-03 regression: the default quota-store mode must be durable so a daily
 * feed quota is not reset by the 15-minute idle eviction of RateLimitService.
 */
public class FeedRateLimitsQuotaTest {

    @Test
    public void dailyFeedQuotaSurvivesSixteenMinuteIdleWithDefaultConfiguration() throws Exception {
        HardeningP2Properties properties = new HardeningP2Properties();
        assertThat(properties.getQuotaStore().getMode())
                .isEqualTo(HardeningP2Properties.QuotaStoreMode.ENFORCE);

        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        PropertySource<?> application = loader
                .load("application", new ClassPathResource("application.yml")).getFirst();
        assertThat(application.getProperty("nexachat.hardening.p2.quota-store.mode"))
                .isEqualTo("${HARDEN_P2_QUOTA_STORE_MODE:enforce}");

        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
        RateLimitService fallback = new RateLimitService();
        QuotaStore quotaStore = new QuotaStore(fallback, null, properties, clock);
        FeedRateLimits limits = new FeedRateLimits(fallback, quotaStore);
        String bucket = "feed:post:day:user-1";

        for (int i = 0; i < 30; i++) {
            limits.consume(bucket, 30, Duration.ofDays(1), "Daily post limit reached");
        }
        ApiException exhausted = catchThrowableOfType(ApiException.class,
                () -> limits.consume(bucket, 30, Duration.ofDays(1), "Daily post limit reached"));
        assertThat(exhausted.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);

        // Past RateLimitService's 15-minute idle TTL: a fallback bucket would
        // have been evicted and the next post allowed.
        clock.advance(Duration.ofMinutes(16));
        quotaStore.flushPending();
        ApiException afterIdle = catchThrowableOfType(ApiException.class,
                () -> limits.consume(bucket, 30, Duration.ofDays(1), "Daily post limit reached"));
        assertThat(afterIdle.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        public void advance(Duration delta) {
            current = current.plus(delta);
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
            return current;
        }
    }
}
