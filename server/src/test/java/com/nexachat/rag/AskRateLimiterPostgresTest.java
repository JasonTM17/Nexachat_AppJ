package com.nexachat.rag;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.repository.RagRequestLimitRepository;
import com.nexachat.rag.service.AskRateLimiter;
/**
 * Real-PostgreSQL proof that the combined DAY+MINUTE ask rate-limit statement
 * keeps the previous counts, UTC windows, retryAfterSeconds, daily-before-minute
 * order, rollback of the daily increment when the minute window rejects, and
 * atomic admission under concurrency.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class AskRateLimiterPostgresTest {

    private PostgresTestDatabase database;
    private javax.sql.DataSource dataSource;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private RagRequestLimitRepository repository;
    private final AtomicInteger phoneCounter = new AtomicInteger();

    @BeforeAll
    public void setUpDatabase() {
        database = PostgresTestDatabase.create("ask-rate-limit");
        dataSource = database.dataSource();
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(dataSource);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        repository = new RagRequestLimitRepository(jdbc);
    }

    @AfterAll
    public void tearDownDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    public void minuteWindowCountsRetryAfterAndRollbackMatchThePreviousContract() {
        UUID user = createUser();
        MutableClock clock = new MutableClock(Instant.parse("2026-11-11T10:30:15Z"));
        RagProperties properties = new RagProperties();
        AskRateLimiter limiter = new AskRateLimiter(repository, properties, clock);

        for (int attempt = 1; attempt <= 20; attempt++) {
            consume(limiter, user);
        }
        assertThat(count(user, "DAY")).isEqualTo(20);
        assertThat(count(user, "MINUTE")).isEqualTo(20);

        assertThatThrownBy(() -> consume(limiter, user))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails())
                            .containsEntry("retryAfterSeconds", 45L)
                            .containsEntry("window", "MINUTE")
                            .containsEntry("limit", 20);
                });
        // The rejected request is rolled back entirely, including the daily increment.
        assertThat(count(user, "DAY")).isEqualTo(20);
        assertThat(count(user, "MINUTE")).isEqualTo(20);

        clock.set(Instant.parse("2026-11-11T10:31:00Z"));
        consume(limiter, user);
        assertThat(count(user, "DAY")).isEqualTo(21);
        // The 10:30 minute row keeps its 20 requests; the new 10:31 row starts at 1.
        assertThat(count(user, "MINUTE")).isEqualTo(21);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM rag_ask_request_limits
                WHERE user_id = ? AND window_type = 'MINUTE' AND window_start = ?
                """, Integer.class, user, java.time.OffsetDateTime.parse("2026-11-11T10:31:00Z")))
                .isEqualTo(1);
    }

    @Test
    public void dailyWindowRejectsBeforeTheMinuteBucketAndReportsDayRetryAfter() {
        UUID user = createUser();
        MutableClock clock = new MutableClock(Instant.parse("2026-11-11T10:30:15Z"));
        RagProperties properties = new RagProperties();
        properties.getAsk().setRateLimitPerDay(3);
        properties.getAsk().setRateLimitPerMinute(20);
        AskRateLimiter limiter = new AskRateLimiter(repository, properties, clock);

        for (int attempt = 1; attempt <= 3; attempt++) {
            consume(limiter, user);
        }
        assertThatThrownBy(() -> consume(limiter, user))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails())
                            .containsEntry("retryAfterSeconds", 48_585L)
                            .containsEntry("window", "DAY")
                            .containsEntry("limit", 3);
                });
        assertThat(count(user, "DAY")).isEqualTo(3);
        assertThat(count(user, "MINUTE")).isEqualTo(3);
    }

    @Test
    public void concurrentConsumersAdmitExactlyTheLimitAtomically() throws Exception {
        UUID user = createUser();
        MutableClock clock = new MutableClock(Instant.parse("2026-11-11T10:30:15Z"));
        RagProperties properties = new RagProperties();
        AskRateLimiter limiter = new AskRateLimiter(repository, properties, clock);
        int callers = 32;
        ExecutorService executor = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();
        try {
            var futures = new java.util.ArrayList<Future<?>>();
            for (int index = 0; index < callers; index++) {
                futures.add(executor.submit(() -> {
                    try {
                        start.await();
                        consume(limiter, user);
                        admitted.incrementAndGet();
                    } catch (ApiException exception) {
                        if (exception.getCode() == ApiErrorCode.RATE_LIMITED) {
                            limited.incrementAndGet();
                        } else {
                            throw exception;
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(admitted.get()).isEqualTo(20);
        assertThat(limited.get()).isEqualTo(callers - 20);
        assertThat(count(user, "DAY")).isEqualTo(20);
        assertThat(count(user, "MINUTE")).isEqualTo(20);
    }

    private void consume(AskRateLimiter limiter, UUID user) {
        transactions.executeWithoutResult(status -> limiter.consume(user));
    }

    private int count(UUID user, String windowType) {
        Integer count = jdbc.queryForObject("""
                SELECT COALESCE(SUM(request_count), 0) FROM rag_ask_request_limits
                WHERE user_id = ? AND window_type = ?
                """, Integer.class, user, windowType);
        return count == null ? 0 : count;
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                id, "+849" + String.format("%08d", 20_000_000 + phoneCounter.incrementAndGet()), "Rate user");
        return id;
    }

    private static final class MutableClock extends Clock {

        private volatile Instant instant;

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
