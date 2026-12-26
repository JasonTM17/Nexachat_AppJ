package com.nexachat.auth.service;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
/**
 * Bucket4j token-bucket rate limiting (plan T15).
 *
 * <p>Buckets live in a bounded, in-memory LRU map keyed per rule and identity —
 * correct for the documented single-node deployment. If NexaChat ever runs more
 * than one backend instance this must move to a shared store (Bucket4j supports
 * Redis/JDBC backends); that limitation is stated in the report rather than hidden.
 */
@Service
public class RateLimitService {

    public static final int DEFAULT_MAX_BUCKETS = 10_000;
    public static final Duration DEFAULT_IDLE_TTL = Duration.ofMinutes(15);

    private static final long EXPIRY_SWEEP_INTERVAL = 64;

    /** Outcome of one consume attempt; {@code retryAfterSeconds} informs the client when denied. */
    public record Consumption(boolean allowed, long retryAfterSeconds) {
    }

    private final Map<String, BucketEntry> buckets = new LinkedHashMap<>(16, 0.75f, true);
    private final int maxBuckets;
    private final long idleTtlNanos;
    private final TimeMeter timeMeter;
    private final LongSupplier nanoClock;
    private final Object bucketLock = new Object();
    private final java.util.List<Runnable> resetHooks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private long operations;

    /**
     * Production constructor: Bucket4j's millisecond system clock, matching the
     * previous default so refill behaviour is unchanged.
     */
    @Autowired
    public RateLimitService(TimeMeter timeMeter) {
        this(DEFAULT_MAX_BUCKETS, DEFAULT_IDLE_TTL, timeMeter);
    }

    /** Standalone use (tests, manual wiring) keeps the production time source. */
    public RateLimitService() {
        this(DEFAULT_MAX_BUCKETS, DEFAULT_IDLE_TTL, TimeMeter.SYSTEM_MILLISECONDS);
    }

    public RateLimitService(int maxBuckets, Duration idleTtl) {
        this(maxBuckets, idleTtl, TimeMeter.SYSTEM_MILLISECONDS);
    }

    public RateLimitService(int maxBuckets, Duration idleTtl, TimeMeter timeMeter) {
        this(maxBuckets, idleTtl, timeMeter, System::nanoTime);
    }

    /** Test seam so idle-expiry sweeps can run against a deterministic monotonic clock. */
    RateLimitService(int maxBuckets, Duration idleTtl, TimeMeter timeMeter, LongSupplier nanoClock) {
        if (maxBuckets < 1 || idleTtl.isNegative() || idleTtl.isZero()) {
            throw new IllegalArgumentException("Rate-limit cache bounds must be positive");
        }
        this.maxBuckets = maxBuckets;
        this.idleTtlNanos = idleTtl.toNanos();
        this.timeMeter = Objects.requireNonNull(timeMeter, "timeMeter must not be null");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
    }

    public Consumption tryConsume(String bucketKey, long capacity, Duration refillPeriod) {
        Bucket bucket;
        synchronized (bucketLock) {
            // Sample inside the lock so lastAccessNanos stays non-decreasing in
            // access order (the invariant behind evictExpired's early stop).
            long now = nanoClock.getAsLong();
            if (++operations % EXPIRY_SWEEP_INTERVAL == 0) {
                evictExpired(now);
            }

            BucketEntry entry = buckets.get(bucketKey);
            if (entry != null && now - entry.lastAccessNanos >= idleTtlNanos) {
                buckets.remove(bucketKey);
                entry = null;
            }
            if (entry == null) {
                if (buckets.size() >= maxBuckets) {
                    evictExpired(now);
                    if (buckets.size() >= maxBuckets) {
                        Iterator<String> oldest = buckets.keySet().iterator();
                        oldest.next();
                        oldest.remove();
                    }
                }
                entry = new BucketEntry(newBucket(capacity, refillPeriod), now);
                buckets.put(bucketKey, entry);
            } else {
                entry.lastAccessNanos = now;
            }
            bucket = entry.bucket;
        }

        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            return new Consumption(true, 0);
        }
        long retryAfter = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        return new Consumption(false, retryAfter);
    }

    private Bucket newBucket(long capacity, Duration period) {
        // Greedy refill: the budget trickles back continuously instead of all-at-once
        // at the window boundary, so a burst right after the boundary cannot double-fire.
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, period)
                .build();
        return Bucket.builder()
                .addLimit(limit)
                .withCustomTimePrecision(timeMeter)
                .build();
    }

    /**
     * Removes the expired prefix of the access-order map.
     *
     * <p>The map orders entries by last access, so {@code lastAccessNanos} is
     * non-decreasing along the iteration order: once the first live entry is
     * reached every later entry is live too and the scan can stop. This keeps
     * the periodic sweep O(expired) instead of walking up to 10k live buckets
     * under {@code bucketLock}.
     *
     * @return number of leading entries inspected (package-visible for tests)
     */
    int evictExpired(long now) {
        int inspected = 0;
        Iterator<Map.Entry<String, BucketEntry>> iterator = buckets.entrySet().iterator();
        while (iterator.hasNext()) {
            BucketEntry entry = iterator.next().getValue();
            inspected++;
            if (now - entry.lastAccessNanos >= idleTtlNanos) {
                iterator.remove();
            } else {
                break;
            }
        }
        return inspected;
    }

    private static final class BucketEntry {
        private final Bucket bucket;
        private long lastAccessNanos;

        private BucketEntry(Bucket bucket, long lastAccessNanos) {
            this.bucket = bucket;
            this.lastAccessNanos = lastAccessNanos;
        }
    }

    /** Visible for tests: how many distinct keys currently hold a bucket. */
    public int bucketCount() {
        synchronized (bucketLock) {
            return buckets.size();
        }
    }

    /** Drops every bucket so a case starts from an empty cache (tests and ITs). */
    public void reset() {
        synchronized (bucketLock) {
            buckets.clear();
        }
        resetHooks.forEach(Runnable::run);
    }

    public void addResetHook(Runnable hook) {
        if (hook != null) {
            resetHooks.add(hook);
        }
    }

    public TimeMeter timeMeter() {
        return timeMeter;
    }

    /**
     * Drops one subject's bucket so its next charge starts from a full budget
     * (a successful sign-in resets the account's failure budget). A missing
     * key is a no-op: nothing was charged, nothing needs refunding.
     */
    public void resetBucket(String bucketKey) {
        synchronized (bucketLock) {
            buckets.remove(bucketKey);
        }
    }
}
