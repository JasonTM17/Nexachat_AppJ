package com.nexachat.auth.support;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import com.nexachat.auth.config.HardeningP2Properties;
import com.nexachat.auth.service.RateLimitService;
/**
 * Window-aware, write-behind-batched durable quota store backed by {@code rate_quota_counters}
 * (V58). Prevents idle LRU evictions (15m in {@link RateLimitService}) and JVM restarts from
 * silently resetting hour/day quotas while batching DB increments every 5s to conserve
 * Hikari connections on Render/Neon Free.
 */
@Component
public class QuotaStore {

    private static final Logger log = LoggerFactory.getLogger(QuotaStore.class);

    private static final String SELECT_SQL =
            "SELECT used_count FROM rate_quota_counters WHERE bucket_key = ? AND window_start = ?";
    private static final String UPSERT_SQL = """
            INSERT INTO rate_quota_counters (bucket_key, window_start, window_end, used_count, updated_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (bucket_key, window_start)
            DO UPDATE SET used_count = rate_quota_counters.used_count + EXCLUDED.used_count,
                          window_end = GREATEST(rate_quota_counters.window_end, EXCLUDED.window_end),
                          updated_at = EXCLUDED.updated_at
            """;
    private static final String PURGE_EXPIRED_SQL =
            "DELETE FROM rate_quota_counters WHERE window_end <= ?";
    private static final String RESET_ALL_SQL = "DELETE FROM rate_quota_counters";

    private static final int FLUSH_BATCH_SIZE = 500;

    private final RateLimitService rateLimitService;
    private final JdbcTemplate jdbcTemplate;
    private final HardeningP2Properties properties;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final ConcurrentHashMap<CounterKey, CounterEntry> entries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<CounterKey, CompletableFuture<CounterEntry>> pendingLoads =
            new ConcurrentHashMap<>();
    private final Object mapCapacityLock = new Object();

    @Autowired
    public QuotaStore(RateLimitService rateLimitService,
                      @Autowired(required = false) JdbcTemplate jdbcTemplate,
                      HardeningP2Properties properties,
                      ObjectProvider<Clock> clockProvider,
                      ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this(rateLimitService, jdbcTemplate, properties,
                clockProvider != null ? clockProvider.getIfAvailable(Clock::systemUTC) : Clock.systemUTC(),
                transactionManagerProvider != null
                        ? transactionManagerProvider.getIfAvailable() : null);
    }

    public QuotaStore(RateLimitService rateLimitService,
                      JdbcTemplate jdbcTemplate,
                      HardeningP2Properties properties,
                      Clock clock) {
        this(rateLimitService, jdbcTemplate, properties, clock, null);
    }

    public QuotaStore(RateLimitService rateLimitService,
                      JdbcTemplate jdbcTemplate,
                      HardeningP2Properties properties,
                      Clock clock,
                      PlatformTransactionManager transactionManager) {
        this.rateLimitService = rateLimitService;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.transactionManager = transactionManager;
        if (rateLimitService != null) {
            rateLimitService.addResetHook(this::reset);
        }
    }

    public RateLimitService.Consumption tryConsume(String bucketKey, long capacity, Duration period) {
        if (capacity < 1 || period.isNegative() || period.isZero()) {
            throw new IllegalArgumentException("Quota capacity and period must be positive");
        }
        HardeningP2Properties.QuotaStoreMode mode = properties.getQuotaStore().getMode();
        if (mode == HardeningP2Properties.QuotaStoreMode.OFF) {
            return rateLimitService.tryConsume(bucketKey, capacity, period);
        }
        if (mode == HardeningP2Properties.QuotaStoreMode.DRY_RUN) {
            RateLimitService.Consumption primary = rateLimitService.tryConsume(bucketKey, capacity, period);
            RateLimitService.Consumption shadow = consumeDurable(bucketKey, capacity, period);
            if (primary.allowed() != shadow.allowed()) {
                log.info("QuotaStore dry-run mismatch for bucket {}: in-memory={}, durable={}",
                        maskBucketKey(bucketKey), primary.allowed(), shadow.allowed());
            }
            return primary;
        }
        return consumeDurable(bucketKey, capacity, period);
    }

    /**
     * Checks whether the durable per-window unit budget currently has remaining room
     * without deducting units yet (used prior to an external LLM call whose exact token
     * usage is reported on completion).
     */
    public RateLimitService.Consumption checkBudget(String bucketKey, long capacity, Duration period) {
        if (capacity <= 0L) {
            return new RateLimitService.Consumption(true, 0);
        }
        if (period.isNegative() || period.isZero()) {
            throw new IllegalArgumentException("Budget period must be positive");
        }
        WindowSpec spec = windowSpec(period);
        CounterKey key = new CounterKey(bucketKey, spec.windowStart);
        CounterEntry entry = loadOrCreateEntry(key, spec.windowEnd, spec.now, spec.retryAfterSeconds);
        if (entry == null) {
            return new RateLimitService.Consumption(false, spec.retryAfterSeconds);
        }
        if (entry.hasRoom(capacity)) {
            return new RateLimitService.Consumption(true, 0);
        }
        return new RateLimitService.Consumption(false, spec.retryAfterSeconds);
    }

    /**
     * Atomically reserves {@code units} within {@code capacity} for the aligned UTC window.
     */
    public RateLimitService.Consumption tryConsumeUnits(String bucketKey, long units, long capacity, Duration period) {
        if (capacity <= 0L) {
            return new RateLimitService.Consumption(true, 0);
        }
        if (units < 0 || period.isNegative() || period.isZero()) {
            throw new IllegalArgumentException("Quota units and period must be valid");
        }
        WindowSpec spec = windowSpec(period);
        CounterKey key = new CounterKey(bucketKey, spec.windowStart);
        CounterEntry entry = loadOrCreateEntry(key, spec.windowEnd, spec.now, spec.retryAfterSeconds);
        if (entry == null) {
            return new RateLimitService.Consumption(false, spec.retryAfterSeconds);
        }
        if (entry.tryReserveUnits(units, capacity)) {
            return new RateLimitService.Consumption(true, 0);
        }
        return new RateLimitService.Consumption(false, spec.retryAfterSeconds);
    }

    /**
     * Records observed consumption (such as provider-reported prompt + completion tokens)
     * into the durable aligned window counter even if a response exceeded soft headroom.
     */
    public void recordUnits(String bucketKey, long units, Duration period) {
        if (units <= 0L || period.isNegative() || period.isZero()) {
            return;
        }
        WindowSpec spec = windowSpec(period);
        CounterKey key = new CounterKey(bucketKey, spec.windowStart);
        CounterEntry entry = loadOrCreateEntry(key, spec.windowEnd, spec.now, spec.retryAfterSeconds);
        if (entry != null) {
            entry.addUnits(units);
        }
    }

    public RateLimitService.Consumption consumeDurable(String bucketKey, long capacity, Duration period) {
        WindowSpec spec = windowSpec(period);
        CounterKey key = new CounterKey(bucketKey, spec.windowStart);
        CounterEntry entry = entries.get(key);
        if (entry == null) {
            entry = loadOrCreateEntry(key, spec.windowEnd, spec.now, spec.retryAfterSeconds);
            if (entry == null) {
                // Fail-closed under map saturation instead of evicting active unexpired quotas.
                return new RateLimitService.Consumption(false, spec.retryAfterSeconds);
            }
        }
        if (entry.tryReserve(capacity)) {
            return new RateLimitService.Consumption(true, 0);
        }
        return new RateLimitService.Consumption(false, spec.retryAfterSeconds);
    }

    private WindowSpec windowSpec(Duration period) {
        Instant now = clock.instant();
        long windowSeconds = Math.max(1L, period.getSeconds());
        long alignedEpoch = Math.floorDiv(now.getEpochSecond(), windowSeconds) * windowSeconds;
        Instant windowStart = Instant.ofEpochSecond(alignedEpoch);
        Instant windowEnd = windowStart.plusSeconds(windowSeconds);
        long retryAfterSeconds = Math.max(1L, windowEnd.getEpochSecond() - now.getEpochSecond());
        return new WindowSpec(now, windowStart, windowEnd, retryAfterSeconds);
    }

    private CounterEntry loadOrCreateEntry(CounterKey key, Instant windowEnd, Instant now, long retryAfterSeconds) {
        CounterEntry existing = entries.get(key);
        if (existing != null) {
            return existing;
        }
        // Single-flight the persisted-count lookup per key outside the capacity lock so
        // one database round trip never serializes unrelated quota buckets.
        CompletableFuture<CounterEntry> mine = new CompletableFuture<>();
        CompletableFuture<CounterEntry> leader = pendingLoads.putIfAbsent(key, mine);
        if (leader != null) {
            try {
                return leader.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof RuntimeException runtime) {
                    throw runtime;
                }
                return null;
            }
        }
        try {
            existing = entries.get(key);
            if (existing != null) {
                mine.complete(existing);
                return existing;
            }
            long persistedUsed = loadPersistedCount(key.bucketKey(), key.windowStart());
            CounterEntry created;
            synchronized (mapCapacityLock) {
                existing = entries.get(key);
                if (existing != null) {
                    mine.complete(existing);
                    return existing;
                }
                int maxEntries = properties.getQuotaStore().getMaxEntries();
                if (entries.size() >= maxEntries) {
                    pruneExpiredInMemory(now);
                }
                if (entries.size() >= maxEntries) {
                    log.warn("QuotaStore active entry limit ({}) reached; failing closed for {}",
                            maxEntries, maskBucketKey(key.bucketKey()));
                    mine.complete(null);
                    return null;
                }
                created = new CounterEntry(windowEnd, persistedUsed);
                entries.put(key, created);
            }
            mine.complete(created);
            return created;
        } catch (RuntimeException failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } finally {
            pendingLoads.remove(key, mine);
        }
    }

    private long loadPersistedCount(String bucketKey, Instant windowStart) {
        if (jdbcTemplate == null) {
            return 0L;
        }
        List<Long> rows = jdbcTemplate.query(
                SELECT_SQL,
                ps -> {
                    ps.setString(1, bucketKey);
                    ps.setObject(2, OffsetDateTime.ofInstant(windowStart, ZoneOffset.UTC));
                },
                (rs, rowNum) -> rs.getLong(1));
        return rows.isEmpty() ? 0L : Math.max(0L, rows.get(0));
    }

    /** Flushes pending quota deltas to PostgreSQL and drops flushed expired windows from heap. */
    @Scheduled(fixedDelayString = "${nexachat.hardening.p2.quota-store.flush-interval-ms:5000}")
    @PreDestroy
    public void flushPending() {
        Instant now = clock.instant();
        List<FlushRow> rows = new ArrayList<>();
        if (jdbcTemplate != null) {
            for (Map.Entry<CounterKey, CounterEntry> mapEntry : entries.entrySet()) {
                CounterKey key = mapEntry.getKey();
                CounterEntry counter = mapEntry.getValue();
                long delta = counter.snapshotPendingDelta();
                if (delta > 0) {
                    rows.add(new FlushRow(key, counter, delta, counter.windowEnd));
                }
            }
        }
        if (!rows.isEmpty()) {
            try {
                Runnable flush = () -> flushRows(rows, now);
                if (transactionManager != null) {
                    // One transaction makes the batched upserts atomic; partial failures
                    // leave every pending delta unacknowledged for the next tick.
                    new TransactionTemplate(transactionManager).executeWithoutResult(status -> flush.run());
                } else {
                    flush.run();
                }
                for (FlushRow row : rows) {
                    row.counter().acknowledgeFlushed(row.delta());
                }
            } catch (RuntimeException ex) {
                log.warn("Failed to flush {} quota counter(s) ({})",
                        rows.size(), ex.getClass().getSimpleName());
            }
        }
        pruneExpiredInMemory(now);
    }

    private void flushRows(List<FlushRow> rows, Instant now) {
        for (int start = 0; start < rows.size(); start += FLUSH_BATCH_SIZE) {
            List<FlushRow> chunk = rows.subList(start, Math.min(rows.size(), start + FLUSH_BATCH_SIZE));
            jdbcTemplate.batchUpdate(UPSERT_SQL, chunk, chunk.size(), (ps, row) -> {
                ps.setString(1, row.key().bucketKey());
                ps.setObject(2, OffsetDateTime.ofInstant(row.key().windowStart(), ZoneOffset.UTC));
                ps.setObject(3, OffsetDateTime.ofInstant(row.windowEnd(), ZoneOffset.UTC));
                ps.setLong(4, row.delta());
                ps.setObject(5, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            });
        }
    }

    private record FlushRow(CounterKey key, CounterEntry counter, long delta, Instant windowEnd) {
    }

    @Scheduled(fixedDelayString = "${nexachat.hardening.p2.quota-store.purge-interval-ms:3600000}",
               initialDelay = 300000L)
    public void purgeExpired() {
        Instant now = clock.instant();
        pruneExpiredInMemory(now);
        if (jdbcTemplate != null) {
            try {
                jdbcTemplate.update(PURGE_EXPIRED_SQL,
                        OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            } catch (RuntimeException ex) {
                log.warn("Failed to purge expired quota rows ({})", ex.getClass().getSimpleName());
            }
        }
    }

    /** Clears in-memory and DB counters (called via {@link RateLimitService#reset()}). */
    public void reset() {
        entries.clear();
        if (jdbcTemplate != null) {
            try {
                jdbcTemplate.execute(RESET_ALL_SQL);
            } catch (RuntimeException ignored) {
                // Unit tests with stub JdbcTemplate may not back a live table.
            }
        }
    }

    public int entryCount() {
        return entries.size();
    }

    public static String maskBucketKey(String bucketKey) {
        if (bucketKey == null) {
            return "null";
        }
        int colon = bucketKey.lastIndexOf(':');
        String family = colon > 0 ? bucketKey.substring(0, colon + 1) : "";
        if (family.length() > 48) {
            family = family.substring(0, 48);
        }
        return family + "#" + Integer.toHexString(bucketKey.hashCode());
    }

    private void pruneExpiredInMemory(Instant now) {
        Iterator<Map.Entry<CounterKey, CounterEntry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<CounterKey, CounterEntry> item = it.next();
            CounterEntry counter = item.getValue();
            if (!counter.windowEnd.isAfter(now) && counter.isClean()) {
                it.remove();
            }
        }
    }

    private record WindowSpec(Instant now, Instant windowStart, Instant windowEnd, long retryAfterSeconds) {
    }

    private record CounterKey(String bucketKey, Instant windowStart) {
    }

    private static final class CounterEntry {
        private final Instant windowEnd;
        private long persistedUsed;
        private long pendingDelta;

        private CounterEntry(Instant windowEnd, long persistedUsed) {
            this.windowEnd = windowEnd;
            this.persistedUsed = persistedUsed;
        }

        public synchronized boolean hasRoom(long capacity) {
            return persistedUsed + pendingDelta < capacity;
        }

        public synchronized boolean tryReserve(long capacity) {
            return tryReserveUnits(1L, capacity);
        }

        public synchronized boolean tryReserveUnits(long units, long capacity) {
            if (persistedUsed + pendingDelta >= capacity
                    || (units > 0 && persistedUsed + pendingDelta + units > capacity)) {
                return false;
            }
            pendingDelta += units;
            return true;
        }

        public synchronized void addUnits(long units) {
            if (units > 0) {
                pendingDelta += units;
            }
        }

        public synchronized long snapshotPendingDelta() {
            return pendingDelta;
        }

        public synchronized void acknowledgeFlushed(long flushedDelta) {
            persistedUsed += flushedDelta;
            pendingDelta = Math.max(0L, pendingDelta - flushedDelta);
        }

        public synchronized boolean isClean() {
            return pendingDelta == 0L;
        }
    }
}
