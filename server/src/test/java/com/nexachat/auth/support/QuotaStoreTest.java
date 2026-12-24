package com.nexachat.auth.support;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.auth.config.HardeningP2Properties;
import com.nexachat.auth.service.RateLimitService;
/**
 * B2-T2: Durable QuotaStore survives +16m idle gaps and simulated JVM restarts via V58 table.
 */
public class QuotaStoreTest {

    @Test
    public void dailyQuotaSurvivesSixteenMinuteIdleGapAndSimulatedRestart() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
        Map<String, Long> persistedDb = new HashMap<>();
        JdbcTemplate jdbc = fakeJdbcBackedByMap(persistedDb);
        HardeningP2Properties props = new HardeningP2Properties();
        props.getQuotaStore().setMode("enforce");
        RateLimitService fallback = new RateLimitService();

        QuotaStore firstInstance = new QuotaStore(fallback, jdbc, props, clock);
        String key = "feed:post:day:user-1";
        for (int i = 0; i < 30; i++) {
            assertThat(firstInstance.tryConsume(key, 30, Duration.ofDays(1)).allowed())
                    .as("post #" + (i + 1))
                    .isTrue();
        }
        assertThat(firstInstance.tryConsume(key, 30, Duration.ofDays(1)).allowed()).isFalse();

        // Advance past the 15-minute in-memory LRU idle eviction threshold and flush (like @PreDestroy).
        clock.advance(Duration.ofMinutes(16));
        firstInstance.flushPending();
        assertThat(firstInstance.tryConsume(key, 30, Duration.ofDays(1)).allowed()).isFalse();

        // Simulate JVM restart: fresh QuotaStore reads persisted counter from V58 table.
        QuotaStore restartedInstance = new QuotaStore(new RateLimitService(), jdbc, props, clock);
        RateLimitService.Consumption post31 = restartedInstance.tryConsume(key, 30, Duration.ofDays(1));
        assertThat(post31.allowed()).isFalse();
        assertThat(post31.retryAfterSeconds()).isPositive();

        // Next UTC day window resets quota cleanly.
        clock.advance(Duration.ofHours(14));
        assertThat(restartedInstance.tryConsume(key, 30, Duration.ofDays(1)).allowed()).isTrue();
    }

    @Test
    public void loggedBucketKeysMaskUserIdentifiers() {
        String masked = QuotaStore.maskBucketKey("feed:image:day:sensitive-user-id");
        assertThat(masked).startsWith("feed:image:day:#");
        assertThat(masked).doesNotContain("sensitive-user-id");
        String bare = QuotaStore.maskBucketKey("sensitive-user-id");
        assertThat(bare).startsWith("#");
        assertThat(bare).doesNotContain("sensitive-user-id");
    }

    @Test
    public void activeEntryCapFailsClosedWithoutEvictingActiveQuotas() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
        HardeningP2Properties props = new HardeningP2Properties();
        props.getQuotaStore().setMode("enforce");
        props.getQuotaStore().setMaxEntries(2);
        QuotaStore store = new QuotaStore(new RateLimitService(), null, props, clock);

        assertThat(store.tryConsume("k1", 5, Duration.ofDays(1)).allowed()).isTrue();
        assertThat(store.tryConsume("k2", 5, Duration.ofDays(1)).allowed()).isTrue();
        // Map full with unexpired keys -> third distinct key fails closed instead of evicting k1.
        assertThat(store.tryConsume("k3", 5, Duration.ofDays(1)).allowed()).isFalse();
        assertThat(store.tryConsume("k1", 5, Duration.ofDays(1)).allowed()).isTrue();
    }

    @Test
    void flushPendingBatchesMultipleBucketsIntoOneJdbcCall() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
        Map<String, Long> persistedDb = new HashMap<>();
        JdbcTemplate jdbc = fakeJdbcBackedByMap(persistedDb);
        HardeningP2Properties props = new HardeningP2Properties();
        props.getQuotaStore().setMode("enforce");
        QuotaStore store = new QuotaStore(new RateLimitService(), jdbc, props, clock);

        store.tryConsume("bucket-a", 5, Duration.ofDays(1));
        store.tryConsume("bucket-b", 5, Duration.ofDays(1));
        store.flushPending();

        verify(jdbc, times(1)).batchUpdate(anyString(), any(List.class), anyInt(),
                any(org.springframework.jdbc.core.ParameterizedPreparedStatementSetter.class));
        assertThat(persistedDb.values()).containsExactlyInAnyOrder(1L, 1L);
    }

    @SuppressWarnings("unchecked")
    private static JdbcTemplate fakeJdbcBackedByMap(Map<String, Long> table) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    PreparedStatementSetter setter = inv.getArgument(1);
                    String[] capturedBucket = new String[1];
                    OffsetDateTime[] capturedStart = new OffsetDateTime[1];
                    PreparedStatement ps = mock(PreparedStatement.class);
                    doAnswer(a -> {
                        capturedBucket[0] = a.getArgument(1);
                        return null;
                    }).when(ps).setString(org.mockito.ArgumentMatchers.eq(1), anyString());
                    doAnswer(a -> {
                        capturedStart[0] = a.getArgument(1);
                        return null;
                    }).when(ps).setObject(org.mockito.ArgumentMatchers.eq(2), any());
                    setter.setValues(ps);
                    String compoundKey = capturedBucket[0] + "|" + capturedStart[0].toInstant();
                    Long count = table.get(compoundKey);
                    return count == null ? List.of() : List.of(count);
                });
        when(jdbc.batchUpdate(anyString(), any(List.class), anyInt(),
                any(org.springframework.jdbc.core.ParameterizedPreparedStatementSetter.class)))
                .thenAnswer(inv -> {
                    List<?> rows = inv.getArgument(1);
                    org.springframework.jdbc.core.ParameterizedPreparedStatementSetter<?> setter =
                            inv.getArgument(3);
                    int[] counts = new int[rows.size()];
                    for (int index = 0; index < rows.size(); index++) {
                        rowUpsert(table, setter, rows.get(index));
                        counts[index] = 1;
                    }
                    return counts;
                });
        return jdbc;
    }

    @SuppressWarnings("unchecked")
    private static <T> void rowUpsert(Map<String, Long> table,
                                      org.springframework.jdbc.core.ParameterizedPreparedStatementSetter<T> setter,
                                      Object row) {
        String[] capturedBucket = new String[1];
        OffsetDateTime[] capturedStart = new OffsetDateTime[1];
        long[] capturedDelta = new long[1];
        PreparedStatement ps = mock(PreparedStatement.class);
        try {
            doAnswer(a -> {
                capturedBucket[0] = a.getArgument(1);
                return null;
            }).when(ps).setString(org.mockito.ArgumentMatchers.eq(1), anyString());
            doAnswer(a -> {
                if ((int) a.getArgument(0) == 2) {
                    capturedStart[0] = a.getArgument(1);
                }
                return null;
            }).when(ps).setObject(any(Integer.class), any());
            doAnswer(a -> {
                capturedDelta[0] = a.getArgument(1);
                return null;
            }).when(ps).setLong(org.mockito.ArgumentMatchers.eq(4), any(Long.class));
            setter.setValues(ps, (T) row);
        } catch (java.sql.SQLException failure) {
            throw new AssertionError(failure);
        }
        String compoundKey = capturedBucket[0] + "|" + capturedStart[0].toInstant();
        table.merge(compoundKey, capturedDelta[0], Long::sum);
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
