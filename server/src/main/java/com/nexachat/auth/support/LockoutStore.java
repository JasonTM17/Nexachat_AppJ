package com.nexachat.auth.support;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import com.nexachat.auth.service.RateLimitService;
/**
 * Isolated per-account sign-in lockout store. Kept strictly separate from
 * {@link RateLimitService}'s general 10,000-bucket IP/route cache so an
 * unrelated 10,001-key spray attack can never evict an active account lockout.
 */
@Component
public class LockoutStore {

    public static final int DEFAULT_MAX_BUCKETS = 100_000;
    private static final Duration MIN_IDLE_TTL = Duration.ofMinutes(30);
    private static final int SWEEP_EVERY = 256;

    private final Map<String, BucketEntry> buckets = new LinkedHashMap<>(16, 0.75f, true);
    private final int maxBuckets;
    private final TimeMeter timeMeter;
    private final Object lock = new Object();
    private long operations;

    @Autowired
    public LockoutStore(TimeMeter timeMeter) {
        this(DEFAULT_MAX_BUCKETS, timeMeter);
    }

    public LockoutStore(int maxBuckets, TimeMeter timeMeter) {
        if (maxBuckets < 1) {
            throw new IllegalArgumentException("maxBuckets must be positive");
        }
        this.maxBuckets = maxBuckets;
        this.timeMeter = Objects.requireNonNull(timeMeter, "timeMeter must not be null");
    }

    public RateLimitService.Consumption tryConsume(String key, long capacity, Duration window) {
        if (capacity < 1 || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("Lockout capacity and window must be positive");
        }
        long now = timeMeter.currentTimeNanos();
        long idleTtlNanos = Math.max(window.toNanos(), MIN_IDLE_TTL.toNanos());
        Bucket bucket;
        synchronized (lock) {
            if (++operations % SWEEP_EVERY == 0) {
                evictExpired(now);
            }
            BucketEntry entry = buckets.get(key);
            if (entry != null && now - entry.lastAccessNanos >= entry.idleTtlNanos) {
                buckets.remove(key);
                entry = null;
            }
            if (entry == null) {
                if (buckets.size() >= maxBuckets) {
                    evictExpired(now);
                }
                if (buckets.size() >= maxBuckets) {
                    Iterator<Map.Entry<String, BucketEntry>> eldest = buckets.entrySet().iterator();
                    if (eldest.hasNext()) {
                        eldest.next();
                        eldest.remove();
                    }
                }
                entry = new BucketEntry(buildBucket(capacity, window), idleTtlNanos, now);
                buckets.put(key, entry);
            } else {
                entry.lastAccessNanos = now;
                entry.idleTtlNanos = idleTtlNanos;
            }
            bucket = entry.bucket;
        }
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            return new RateLimitService.Consumption(true, 0);
        }
        long waitSeconds = Math.max(1L, (long) Math.ceil(probe.getNanosToWaitForRefill() / 1_000_000_000.0));
        return new RateLimitService.Consumption(false, waitSeconds);
    }

    public void resetBucket(String key) {
        synchronized (lock) {
            buckets.remove(key);
        }
    }

    public void reset() {
        synchronized (lock) {
            buckets.clear();
        }
    }

    public int bucketCount() {
        synchronized (lock) {
            return buckets.size();
        }
    }

    private Bucket buildBucket(long capacity, Duration period) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, period)
                .build();
        return Bucket.builder()
                .addLimit(limit)
                .withCustomTimePrecision(timeMeter)
                .build();
    }

    private void evictExpired(long now) {
        Iterator<Map.Entry<String, BucketEntry>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            BucketEntry entry = it.next().getValue();
            if (now - entry.lastAccessNanos >= entry.idleTtlNanos) {
                it.remove();
            }
        }
    }

    private static final class BucketEntry {
        private final Bucket bucket;
        private long idleTtlNanos;
        private long lastAccessNanos;

        private BucketEntry(Bucket bucket, long idleTtlNanos, long lastAccessNanos) {
            this.bucket = bucket;
            this.idleTtlNanos = idleTtlNanos;
            this.lastAccessNanos = lastAccessNanos;
        }
    }
}
