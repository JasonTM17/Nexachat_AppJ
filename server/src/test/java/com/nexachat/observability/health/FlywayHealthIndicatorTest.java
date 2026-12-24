package com.nexachat.observability.health;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public class FlywayHealthIndicatorTest {

    private static final long TTL_NANOS = FlywayHealthIndicator.CACHE_TTL.toNanos();

    @Test
    public void reportsUpWhenValidateSucceedsAndNoMigrationIsPending() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = mock(MigrationInfoService.class);
        MigrationInfo current = mock(MigrationInfo.class);
        when(current.getVersion()).thenReturn(MigrationVersion.fromVersion("7"));
        when(current.getDescription()).thenReturn("reaction events");
        when(info.current()).thenReturn(current);
        when(info.pending()).thenReturn(new MigrationInfo[0]);
        when(info.applied()).thenReturn(new MigrationInfo[] { current });
        when(flyway.info()).thenReturn(info);

        var health = new FlywayHealthIndicator(providerOf(flyway)).health();

        assertThat(health.getStatus().getCode()).isEqualTo("UP");
        assertThat(health.getDetails()).containsEntry("version", "7");
    }

    @Test
    public void reportsDownWhenMigrationsArePending() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = mock(MigrationInfoService.class);
        when(info.current()).thenReturn(null);
        when(info.pending()).thenReturn(new MigrationInfo[] { mock(MigrationInfo.class) });
        when(flyway.info()).thenReturn(info);

        var health = new FlywayHealthIndicator(providerOf(flyway)).health();

        assertThat(health.getStatus().getCode()).isEqualTo("DOWN");
    }

    @Test
    public void reportsDownWhenValidationFails() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = mock(MigrationInfoService.class);
        when(info.current()).thenReturn(null);
        when(info.pending()).thenReturn(new MigrationInfo[0]);
        when(flyway.info()).thenReturn(info);
        doThrow(new IllegalStateException("migration failed")).when(flyway).validate();

        var health = new FlywayHealthIndicator(providerOf(flyway)).health();

        assertThat(health.getStatus().getCode()).isEqualTo("DOWN");
        assertThat(health.getDetails()).containsEntry("error", "IllegalStateException");
    }

    @Test
    public void reportsDownWhenInfoThrows() {
        Flyway flyway = mock(Flyway.class);
        when(flyway.info()).thenThrow(new IllegalStateException("database unavailable"));

        var health = new FlywayHealthIndicator(providerOf(flyway)).health();

        assertThat(health.getStatus().getCode()).isEqualTo("DOWN");
        assertThat(health.getDetails()).containsEntry("error", "IllegalStateException");
    }

    @Test
    public void reportsUpWhenFlywayIsNotConfigured() {
        var health = new FlywayHealthIndicator(providerOf(null)).health();

        assertThat(health.getStatus().getCode()).isEqualTo("UP");
        assertThat(health.getDetails()).containsEntry("status", "not configured");
    }

    @Test
    public void cachesUpResultWithinTtlAndRecomputesAfterItExpires() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService firstInfo = infoAtVersion("7", 1, 0);
        MigrationInfoService secondInfo = infoAtVersion("8", 2, 0);
        when(flyway.info()).thenReturn(firstInfo, secondInfo);
        AtomicLong clock = new AtomicLong();
        FlywayHealthIndicator indicator =
                new FlywayHealthIndicator(providerOf(flyway), clock::get, TTL_NANOS);

        Health first = indicator.health();
        assertThat(first.getStatus().getCode()).isEqualTo("UP");
        assertThat(first.getDetails()).containsEntry("version", "7");

        clock.addAndGet(TTL_NANOS - 1);
        Health cached = indicator.health();
        assertThat(cached).isSameAs(first);
        verify(flyway, times(1)).info();
        verify(flyway, times(1)).validate();

        clock.incrementAndGet();
        Health refreshed = indicator.health();
        assertThat(refreshed.getStatus().getCode()).isEqualTo("UP");
        assertThat(refreshed.getDetails()).containsEntry("version", "8");
        verify(flyway, times(2)).info();
        verify(flyway, times(2)).validate();
    }

    @Test
    public void cachesDownPendingResultWithinTtlAndRecoversAfterExpiry() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService pendingInfo = infoAtVersion("7", 1, 2);
        MigrationInfoService cleanInfo = infoAtVersion("8", 2, 0);
        when(flyway.info()).thenReturn(pendingInfo, cleanInfo);
        AtomicLong clock = new AtomicLong();
        FlywayHealthIndicator indicator =
                new FlywayHealthIndicator(providerOf(flyway), clock::get, TTL_NANOS);

        Health down = indicator.health();
        assertThat(down.getStatus().getCode()).isEqualTo("DOWN");
        assertThat(down.getDetails()).containsEntry("pending", 2).containsEntry("version", "7");

        clock.addAndGet(TTL_NANOS / 2);
        Health cachedDown = indicator.health();
        assertThat(cachedDown).isSameAs(down);
        verify(flyway, times(1)).info();
        verify(flyway, times(1)).validate();

        clock.addAndGet(TTL_NANOS / 2);
        Health recovered = indicator.health();
        assertThat(recovered.getStatus().getCode()).isEqualTo("UP");
        assertThat(recovered.getDetails()).containsEntry("version", "8").containsEntry("applied", 2);
        verify(flyway, times(2)).info();
        verify(flyway, times(2)).validate();
    }

    @Test
    public void cachesDownResultWhenValidationThrowsAndRechecksAfterTtl() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = infoAtVersion("7", 1, 0);
        when(flyway.info()).thenReturn(info);
        doThrow(new IllegalStateException("migration failed"))
                .doNothing()
                .when(flyway).validate();
        AtomicLong clock = new AtomicLong();
        FlywayHealthIndicator indicator =
                new FlywayHealthIndicator(providerOf(flyway), clock::get, TTL_NANOS);

        Health failed = indicator.health();
        assertThat(failed.getStatus().getCode()).isEqualTo("DOWN");
        assertThat(failed.getDetails()).containsEntry("error", "IllegalStateException");

        clock.addAndGet(TTL_NANOS - 1);
        Health cachedFailure = indicator.health();
        assertThat(cachedFailure).isSameAs(failed);
        verify(flyway, times(1)).validate();

        clock.incrementAndGet();
        Health recovered = indicator.health();
        assertThat(recovered.getStatus().getCode()).isEqualTo("UP");
        assertThat(recovered.getDetails()).containsEntry("version", "7");
        verify(flyway, times(2)).validate();
    }

    @Test
    public void cachesNotConfiguredOutcomeWithinTtl() {
        ObjectProvider<Flyway> provider = providerOf(null);
        AtomicLong clock = new AtomicLong();
        FlywayHealthIndicator indicator = new FlywayHealthIndicator(provider, clock::get, TTL_NANOS);

        Health first = indicator.health();
        clock.addAndGet(TTL_NANOS - 1);
        Health cached = indicator.health();

        assertThat(first.getStatus().getCode()).isEqualTo("UP");
        assertThat(first.getDetails()).containsEntry("status", "not configured");
        assertThat(cached).isSameAs(first);
        verify(provider, times(1)).getIfAvailable();
    }

    @Test
    public void concurrentProbesShareOneFlywayCheckWhenCacheIsCold() throws Exception {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = infoAtVersion("7", 1, 0);
        CountDownLatch enteredInfo = new CountDownLatch(1);
        CountDownLatch releaseInfo = new CountDownLatch(1);
        when(flyway.info()).thenAnswer(invocation -> {
            enteredInfo.countDown();
            assertThat(releaseInfo.await(5, TimeUnit.SECONDS)).isTrue();
            return info;
        });
        AtomicLong clock = new AtomicLong();
        FlywayHealthIndicator indicator =
                new FlywayHealthIndicator(providerOf(flyway), clock::get, TTL_NANOS);

        int callers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch calling = new CountDownLatch(callers);
        List<Future<Health>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    calling.countDown();
                    return indicator.health();
                }));
            }
            start.countDown();
            assertThat(calling.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(enteredInfo.await(5, TimeUnit.SECONDS)).isTrue();
            // Let the remaining callers reach the cache lock before the first
            // computation finishes.
            Thread.sleep(50);
            releaseInfo.countDown();
            for (Future<Health> future : futures) {
                Health health = future.get(5, TimeUnit.SECONDS);
                assertThat(health.getStatus().getCode()).isEqualTo("UP");
                assertThat(health.getDetails()).containsEntry("version", "7");
            }
        } finally {
            releaseInfo.countDown();
            pool.shutdownNow();
        }

        verify(flyway, times(1)).info();
        verify(flyway, times(1)).validate();
    }

    private static MigrationInfoService infoAtVersion(String version, int applied, int pending) {
        MigrationInfoService info = mock(MigrationInfoService.class);
        MigrationInfo current = mock(MigrationInfo.class);
        when(current.getVersion()).thenReturn(MigrationVersion.fromVersion(version));
        when(current.getDescription()).thenReturn("schema " + version);
        when(info.current()).thenReturn(current);
        MigrationInfo[] pendingMigrations = new MigrationInfo[pending];
        for (int i = 0; i < pending; i++) {
            pendingMigrations[i] = mock(MigrationInfo.class);
        }
        when(info.pending()).thenReturn(pendingMigrations);
        MigrationInfo[] appliedMigrations = new MigrationInfo[applied];
        for (int i = 0; i < applied; i++) {
            appliedMigrations[i] = mock(MigrationInfo.class);
        }
        when(info.applied()).thenReturn(appliedMigrations);
        return info;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<Flyway> providerOf(Flyway flyway) {
        ObjectProvider<Flyway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(flyway);
        return provider;
    }
}
