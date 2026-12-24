package com.nexachat.feed.support;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.Map;
/**
 * Shared feed rate-limit checks so posts, comments, reactions and uploads use one mechanism:
 * short-burst minute buckets stay in {@link RateLimitService}, while >=15-minute daily/hourly
 * quotas route through {@link QuotaStore} so 15m idle LRU eviction never resets them.
 */
@Component
public class FeedRateLimits {

    private static final Duration DURABLE_THRESHOLD = Duration.ofMinutes(15);

    private final RateLimitService rateLimitService;
    private final QuotaStore quotaStore;

    public FeedRateLimits(RateLimitService rateLimitService) {
        this(rateLimitService, null);
    }

    @Autowired
    public FeedRateLimits(RateLimitService rateLimitService, QuotaStore quotaStore) {
        this.rateLimitService = rateLimitService;
        this.quotaStore = quotaStore;
    }

    public void consume(String bucket, long capacity, Duration period, String message) {
        RateLimitService.Consumption consumption = check(bucket, capacity, period);
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    /**
     * Non-throwing admission used for optional side effects such as coalescing
     * follow push notifications; the primary action must still succeed.
     */
    public boolean tryConsume(String bucket, long capacity, Duration period) {
        return check(bucket, capacity, period).allowed();
    }

    private RateLimitService.Consumption check(String bucket, long capacity, Duration period) {
        return (quotaStore != null && period.compareTo(DURABLE_THRESHOLD) >= 0)
                ? quotaStore.tryConsume(bucket, capacity, period)
                : rateLimitService.tryConsume(bucket, capacity, period);
    }
}
