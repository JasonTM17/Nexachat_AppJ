package com.nexachat.translate;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.translate.repository.TranslateRequestLimitRepository;
/** Actual PostgreSQL row locking; force the otherwise timing-dependent double-refund interleaving. */
public class TranslateConcurrentRefundIT {

    @Test
    public void twoConcurrentProviderFailureRefundsMustSpendNothing() throws Exception {
        String url = System.getenv().getOrDefault("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test");
        assertThat(url).matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1):[0-9]+/[a-zA-Z0-9_]+");
        String user = System.getenv().getOrDefault("IT_DB_USER", "nexachat");
        String password = System.getenv().getOrDefault("IT_DB_PASSWORD", "nexachat");
        String schema = "lane_refund_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate owner = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        owner.execute("CREATE SCHEMA " + schema);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            var ds = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
            JdbcTemplate setup = new JdbcTemplate(ds);
            setup.execute("CREATE TABLE users(id UUID PRIMARY KEY, phone VARCHAR(32) NOT NULL UNIQUE)");
            // Exact relevant schema and constraints from V37__message_translation.sql.
            setup.execute("""
                    CREATE TABLE translate_request_limits (
                        user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        window_type VARCHAR(8) NOT NULL CHECK (window_type IN ('MINUTE', 'DAY')),
                        window_start TIMESTAMPTZ NOT NULL,
                        request_count INTEGER NOT NULL CHECK (request_count > 0),
                        PRIMARY KEY (user_id, window_type, window_start)
                    )
                    """);
            UUID member = UUID.randomUUID();
            Instant start = Instant.parse("2026-12-05T00:00:00Z");
            setup.update("INSERT INTO users(id, phone) VALUES (?, ?)", member,
                    ItPhoneRanges.nextPhone(TranslateConcurrentRefundIT.class));
            var original = new TranslateRequestLimitRepository(setup);
            assertThat(original.tryConsume(member, "MINUTE", start, 30, 1)).isTrue();
            assertThat(original.tryConsume(member, "MINUTE", start, 30, 1)).isTrue();

            CyclicBarrier simultaneous = new CyclicBarrier(2);
            CyclicBarrier unprotectedDelete = new CyclicBarrier(2);
            JdbcTemplate interleaved = new JdbcTemplate(ds) {
                @Override public int update(String sql, Object... args) throws DataAccessException {
                    int affected = super.update(sql, args);
                    // If a refund first attempts a conditional DELETE without locking the row,
                    // each transaction can see count=2 and skip it. Make both reach that point
                    // before either can issue the next UPDATE. Lock-first implementation never
                    // takes this unprotected skipped-delete path for the valid two debits.
                    if (sql.stripLeading().startsWith("DELETE FROM translate_request_limits") && affected == 0) {
                        meet(unprotectedDelete);
                    }
                    return affected;
                }
            };
            var repository = new TranslateRequestLimitRepository(interleaved);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            var refund = (java.util.concurrent.Callable<String>) () -> {
                meet(simultaneous);
                try {
                    tx.executeWithoutResult(s -> repository.refund(member, "MINUTE", start, 1));
                    return "OK";
                } catch (DataAccessException e) {
                    return e.getMostSpecificCause().getMessage();
                }
            };
            Future<String> first = workers.submit(refund);
            Future<String> second = workers.submit(refund);
            List<String> outcomes = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            Integer remaining = setup.queryForObject("SELECT COALESCE(SUM(request_count),0) FROM translate_request_limits", Integer.class);
            System.out.println("Refund outcomes: " + outcomes + "; charged tokens remaining: " + remaining);
            assertThat(outcomes).containsExactly("OK", "OK");
            assertThat(remaining).isZero();
            assertThat(original.tryConsume(member, "MINUTE", start, 30, 1)).isTrue();
            assertThat(setup.queryForObject("SELECT request_count FROM translate_request_limits", Integer.class)).isEqualTo(1);
        } finally {
            workers.shutdownNow();
            workers.awaitTermination(10, TimeUnit.SECONDS);
            owner.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static void meet(CyclicBarrier barrier) {
        try {
            barrier.await(8, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("Failed to attain controlled concurrent refund interleaving", e);
        }
    }
}
