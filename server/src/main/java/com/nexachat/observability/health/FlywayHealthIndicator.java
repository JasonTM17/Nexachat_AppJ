package com.nexachat.observability.health;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.function.LongSupplier;
/**
 * Reports Flyway schema state on the readiness probe. The health details
 * (version, description, applied count) stay behind
 * {@code management.endpoint.health.show-details=never}; the public endpoint
 * exposes only the component status.
 *
 * <p>When Flyway is not configured (the {@code test} profile excludes it) the
 * indicator reports UP with a "not configured" detail so the group keeps a
 * stable membership; a real deployment always has Flyway.
 *
 * <p><b>Probe caching:</b> {@code flyway.info()} and {@code flyway.validate()}
 * inspect every migration and can dominate a health probe (tens to hundreds
 * of milliseconds on Azure, seconds on Render). The computed {@link Health}
 * (UP, DOWN-pending, or DOWN-error) is therefore cached for {@link #CACHE_TTL}
 * and recomputed at most once per window. Concurrent probes wait for the one
 * in-flight computation instead of each running Flyway again. Liveness stays
 * cheap because its group only includes {@code ping}.</p>
 */
@Component
public class FlywayHealthIndicator implements HealthIndicator {

    /** How long a computed Flyway health outcome is reused by repeated probes. */
    public static final Duration CACHE_TTL = Duration.ofSeconds(30);

    private final ObjectProvider<Flyway> flywayProvider;
    private final LongSupplier nanoClock;
    private final long cacheTtlNanos;
    private final Object cacheLock = new Object();

    private Health cachedHealth;
    private long cachedAtNanos;

    @Autowired
    public FlywayHealthIndicator(ObjectProvider<Flyway> flywayProvider) {
        this(flywayProvider, System::nanoTime, CACHE_TTL.toNanos());
    }

    public FlywayHealthIndicator(ObjectProvider<Flyway> flywayProvider, LongSupplier nanoClock, long cacheTtlNanos) {
        this.flywayProvider = flywayProvider;
        this.nanoClock = nanoClock;
        this.cacheTtlNanos = cacheTtlNanos;
    }

    @Override
    public Health health() {
        synchronized (cacheLock) {
            long now = nanoClock.getAsLong();
            if (cachedHealth != null && now - cachedAtNanos < cacheTtlNanos) {
                return cachedHealth;
            }
            Health computed = computeHealth();
            cachedHealth = computed;
            cachedAtNanos = nanoClock.getAsLong();
            return computed;
        }
    }

    private Health computeHealth() {
        Flyway flyway = flywayProvider.getIfAvailable();
        if (flyway == null) {
            return Health.up().withDetail("status", "not configured").build();
        }
        try {
            MigrationInfoService info = flyway.info();
            MigrationInfo current = info.current();
            flyway.validate();
            int pending = info.pending() == null ? 0 : info.pending().length;
            if (pending > 0) {
                return Health.down()
                        .withDetail("pending", pending)
                        .withDetail("version", current == null ? "none" : current.getVersion().toString())
                        .build();
            }
            return Health.up()
                    .withDetail("version", current == null ? "none" : current.getVersion().toString())
                    .withDetail("description", current == null ? null : current.getDescription())
                    .withDetail("applied", info.applied() == null ? 0 : info.applied().length)
                    .build();
        } catch (RuntimeException exception) {
            return Health.down()
                    .withDetail("error", exception.getClass().getSimpleName())
                    .build();
        }
    }
}
