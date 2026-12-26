package com.nexachat.ops;

import com.nexachat.admin.config.AdminAuditProperties;
import com.nexachat.admin.model.AdminAuditExportJob;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.service.RetentionJobRunner;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deterministic proof that the advisory-lock schedulers run all of their
 * database work on the connection that owns the session advisory lock.
 *
 * <p>The pool has three connections. The test pins two of them inside open
 * transactions, leaving exactly one free connection. A scheduler that pins the
 * advisory-lock connection idle while its jobs check out a second connection
 * then times out waiting for a connection (the old
 * {@code withLock(Supplier)} implementation); the fixed connection-aware code
 * completes every statement and per-job transaction on the lock-owning
 * connection. The third connection gives unrelated background pollers room to
 * finish between test steps, so the test is not flaky under CI scheduling.</p>
 */
@SpringBootTest
@ActiveProfiles("it")
@TestPropertySource(properties = {
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.minimum-idle=0",
        "spring.datasource.hikari.connection-timeout=6000",
        "nexachat.storage.root=${java.io.tmpdir}/nexachat-scheduler-pool-lock-it",
        "nexachat.admin.audit.export-enabled=true",
        "nexachat.admin.audit.export-poll-interval-ms=3600000",
        // The RAG backfill scheduler runs at context refresh and uses a second
        // pooled connection for its queries while holding its advisory-lock
        // connection, which deadlocks this 3-connection pool test against the
        // two intentionally pinned connections. It is unrelated to the
        // lock-connection contract under test.
        "nexachat.rag.index.backfill-enabled=false"
})
public class SchedulerPoolLockIT {

    @DynamicPropertySource
    public static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired
    private RetentionJobRunner retentionJobRunner;
    @Autowired
    private RetentionProperties retentionProperties;
    @Autowired
    private AdminAuditExportJob exportJob;
    @Autowired
    private AdminAuditProperties auditProperties;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private UUID fixtureUserId;
    private UUID exportJobId;

    @AfterEach
    public void cleanUp() {
        retentionProperties.setEnabled(false);
        retentionProperties.setDryRun(true);
        retentionProperties.getJobs().getIdempotency().setEnabled(false);
        retentionProperties.getJobs().getMessageTombstones().setEnabled(false);
        retentionProperties.getJobs().getPresignedUploads().setEnabled(false);
        if (exportJobId != null) {
            jdbcTemplate.update("DELETE FROM admin_audit_exports WHERE id = ?", exportJobId);
            exportJobId = null;
        }
        if (fixtureUserId != null) {
            jdbcTemplate.update("DELETE FROM request_idempotency WHERE user_id = ?", fixtureUserId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", fixtureUserId);
            fixtureUserId = null;
        }
    }

    @Test
    public void retentionSweepRunsEveryJobOnTheAdvisoryLockConnection() throws Exception {
        fixtureUserId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, phone, password_hash, display_name)
                VALUES (?, ?, ?, ?)
                """, fixtureUserId, ItPhoneRanges.nextPhone(getClass()), "x".repeat(60), "pool-lock");
        String key = "pool-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO request_idempotency
                    (user_id, key, endpoint, payload_hash, response_hash, created_at)
                VALUES (?, ?, '/fixture', 'payload', 'response', now() - interval '2 days')
                """, fixtureUserId, key);
        retentionProperties.setEnabled(true);
        retentionProperties.setDryRun(false);
        retentionProperties.getJobs().getIdempotency().setEnabled(true);
        // Consecutive per-job transactions (plus the commit-before-drain
        // presigned-upload cleanup) must all reuse the single lock connection.
        retentionProperties.getJobs().getMessageTombstones().setEnabled(true);
        retentionProperties.getJobs().getPresignedUploads().setEnabled(true);

        CountDownLatch pinned = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService holders = pinPoolConnections(2, pinned, release);
        try {
            assertThat(pinned.await(10, TimeUnit.SECONDS)).isTrue();
            retentionJobRunner.scheduledSweep();
        } finally {
            release.countDown();
            holders.shutdownNow();
            assertThat(holders.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM request_idempotency WHERE user_id = ? AND key = ?",
                Integer.class, fixtureUserId, key))
                .as("the sweep must complete on its own lock-owning connection without a second pooled connection")
                .isZero();
    }

    @Test
    public void auditExportPollDrainsQueuedJobsOnTheAdvisoryLockConnection() throws Exception {
        assertThat(auditProperties.exportEnabled()).isTrue();
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log (actor_id, actor_role, action, target_type, reason)
                VALUES (?, 'ADMIN', 'POOL_LOCK_FIXTURE', 'AUDIT', 'fixture')
                """, UUID.randomUUID());
        exportJobId = jdbcTemplate.queryForObject("""
                INSERT INTO admin_audit_exports (requested_by, filters, purpose, status, max_rows)
                VALUES (?, '{}'::jsonb, 'pool lock fixture', 'QUEUED', 10)
                RETURNING id
                """, UUID.class, UUID.randomUUID());

        CountDownLatch pinned = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService holders = pinPoolConnections(2, pinned, release);
        try {
            assertThat(pinned.await(10, TimeUnit.SECONDS)).isTrue();
            exportJob.scheduledPoll();
        } finally {
            release.countDown();
            holders.shutdownNow();
            assertThat(holders.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM admin_audit_exports WHERE id = ?", String.class, exportJobId))
                .as("the export poll must drain queued jobs on its lock-owning connection")
                .isEqualTo("READY");
    }

    /** Holds {@code count} of the three pooled connections inside open transactions until released. */
    private ExecutorService pinPoolConnections(int count, CountDownLatch pinned, CountDownLatch release) {
        ExecutorService holders = Executors.newFixedThreadPool(count);
        for (int i = 0; i < count; i++) {
            holders.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                jdbcTemplate.queryForObject("SELECT 1", Integer.class);
                pinned.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        return holders;
    }
}
