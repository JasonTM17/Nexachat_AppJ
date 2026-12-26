package com.nexachat.ops;

import com.nexachat.admin.model.AdminAuditExportJob;
import com.nexachat.ops.support.ScheduledAdvisoryLock;
import com.nexachat.ops.support.ScheduledLockIds;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deterministic proof that the audit export poller runs on its own
 * single-thread scheduler, so a pinned export cannot stall the shared
 * {@code @Scheduled} executor (or the reverse).
 */
@SpringBootTest
@ActiveProfiles("it")
@Import(SchedulerIsolationIT.TestConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties = {
        "nexachat.storage.root=${java.io.tmpdir}/nexachat-scheduler-isolation-it",
        "nexachat.admin.audit.export-enabled=true",
        "nexachat.admin.audit.export-poll-interval-ms=1000"
})
public class SchedulerIsolationIT {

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
    private BlockingAdvisoryLock advisoryLock;

    @Autowired
    private MarkerTask markerTask;

    @Test
    public void pinnedExportDoesNotBlockTheBootSchedulerAndRunsOffItsThread() throws Exception {
        advisoryLock.blockAuditExport.set(true);
        try {
            assertThat(advisoryLock.exportStarted.await(10, TimeUnit.SECONDS))
                    .as("the audit export poller reached its scheduled poll")
                    .isTrue();

            int baseline = markerTask.ticks.get();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (markerTask.ticks.get() < baseline + 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }

            assertThat(markerTask.ticks.get())
                    .as("a short Boot @Scheduled task keeps firing while the export is pinned")
                    .isGreaterThanOrEqualTo(baseline + 2);
            assertThat(advisoryLock.exportThread.get())
                    .as("audit export runs on its dedicated scheduler thread, not the shared pool thread")
                    .startsWith(AdminAuditExportJob.SCHEDULER_THREAD_PREFIX)
                    .isNotEqualTo(markerTask.threadName.get());
            assertThat(markerTask.threadName.get())
                    .as("the marker task stays on the shared scheduled-task thread")
                    .isNotBlank()
                    .doesNotStartWith(AdminAuditExportJob.SCHEDULER_THREAD_PREFIX);
        } finally {
            advisoryLock.blockAuditExport.set(false);
            advisoryLock.releaseExport.countDown();
        }
    }

    /** Holds the export poll on a latch without using a pooled DB connection. */
    static final class BlockingAdvisoryLock extends ScheduledAdvisoryLock {

        final AtomicBoolean blockAuditExport = new AtomicBoolean(false);
        final AtomicReference<String> exportThread = new AtomicReference<>();
        final CountDownLatch exportStarted = new CountDownLatch(1);
        final CountDownLatch releaseExport = new CountDownLatch(1);

        BlockingAdvisoryLock(JdbcTemplate jdbcTemplate) {
            super(jdbcTemplate);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T withLock(long lockId, ConnectionCallback<T> action) {
            if (lockId != ScheduledLockIds.ADMIN_AUDIT_EXPORT || !blockAuditExport.get()) {
                return null;
            }
            exportThread.set(Thread.currentThread().getName());
            exportStarted.countDown();
            try {
                releaseExport.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return (T) Boolean.TRUE;
        }
    }

    static final class MarkerTask {

        final AtomicInteger ticks = new AtomicInteger();
        final AtomicReference<String> threadName = new AtomicReference<>();

        @Scheduled(fixedDelay = 25)
        public void tick() {
            threadName.compareAndSet(null, Thread.currentThread().getName());
            ticks.incrementAndGet();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestConfig {

        @Bean
        @Primary
        BlockingAdvisoryLock blockingAdvisoryLock(JdbcTemplate jdbcTemplate) {
            return new BlockingAdvisoryLock(jdbcTemplate);
        }

        @Bean
        MarkerTask markerTask() {
            return new MarkerTask();
        }
    }
}
