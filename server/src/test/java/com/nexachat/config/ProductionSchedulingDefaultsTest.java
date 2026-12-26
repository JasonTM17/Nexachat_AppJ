package com.nexachat.config;

import com.nexachat.admin.config.AdminAuditProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the production polling cadence and scheduler-pool settings straight
 * from the shipped YAML, without booting a Spring context.
 */
class ProductionSchedulingDefaultsTest {

    @Test
    void basePollersUseTunedProductionDefaultsWithEnvOverrides() throws IOException {
        PropertySource<?> application = yaml("application.yml");

        assertThat(application.getProperty("nexachat.admin.audit.export-poll-interval-ms"))
                .isEqualTo("${NEXACHAT_ADMIN_AUDIT_EXPORT_POLL_INTERVAL_MS:30000}");
        assertThat(application.getProperty("nexachat.bot.delivery.worker.tick-ms"))
                .isEqualTo("${NEXACHAT_BOT_DELIVERY_WORKER_TICK_MS:1000}");
        assertThat(application.getProperty("nexachat.admin.audit.export-max-content-bytes"))
                .isEqualTo("${NEXACHAT_ADMIN_AUDIT_EXPORT_MAX_CONTENT_BYTES:16777216}");
    }

    @Test
    void prodAndRenderBoundTheSharedSchedulerPool() throws IOException {
        PropertySource<?> prod = yaml("application-prod.yml");
        PropertySource<?> render = yaml("application-render.yml");

        assertThat(prod.getProperty("spring.task.scheduling.pool.size"))
                .as("prod shared scheduler pool size")
                .isEqualTo(2);
        assertThat(render.getProperty("spring.task.scheduling.pool.size"))
                .as("render shared scheduler pool size")
                .isEqualTo(2);
        assertThat((Integer) prod.getProperty("spring.task.scheduling.pool.size"))
                .isBetween(1, 3);
    }

    @Test
    void renderKeepsCoarsePollsAndSmallerExportContentBudget() throws IOException {
        PropertySource<?> render = yaml("application-render.yml");

        assertThat(render.getProperty("nexachat.admin.audit.export-poll-interval-ms"))
                .isEqualTo(1_800_000);
        assertThat(render.getProperty("nexachat.admin.audit.export-max-rows"))
                .isEqualTo(25_000);
        assertThat(render.getProperty("nexachat.admin.audit.export-max-content-bytes"))
                .isEqualTo(8_388_608);
        assertThat(render.getProperty("nexachat.bot.delivery.worker.tick-ms"))
                .isEqualTo(1_500);
    }

    @Test
    void adminAuditPropertiesDefaultToTunedPollAndBoundedContentBudget() {
        AdminAuditProperties defaults = new AdminAuditProperties(
                true, 0L, 0, 0, 0, 0);
        assertThat(defaults.exportPollIntervalMs()).isEqualTo(1_000L);
        assertThat(defaults.exportExpiryHours()).isEqualTo(24);
        assertThat(defaults.exportMaxRows()).isEqualTo(AdminAuditProperties.HARD_MAX_ROWS);
        assertThat(defaults.exportMaxActivePerActor()).isEqualTo(5);
        assertThat(defaults.exportMaxContentBytes())
                .isEqualTo(AdminAuditProperties.MIN_CONTENT_BYTES);

        AdminAuditProperties defaultsBound = new AdminAuditProperties(
                true, 30_000L, 24, 100_000, 5,
                AdminAuditProperties.DEFAULT_MAX_CONTENT_BYTES);
        assertThat(defaultsBound.exportPollIntervalMs()).isEqualTo(30_000L);
        assertThat(defaultsBound.exportMaxContentBytes()).isEqualTo(16 * 1024 * 1024);

        AdminAuditProperties clamped = new AdminAuditProperties(
                true, 30_000L, 24, 100_000, 5, 100 * 1024 * 1024);
        assertThat(clamped.exportMaxContentBytes())
                .isEqualTo(AdminAuditProperties.HARD_MAX_CONTENT_BYTES);
        assertThat(AdminAuditProperties.DEFAULT_MAX_CONTENT_BYTES)
                .isLessThan(AdminAuditProperties.HARD_MAX_CONTENT_BYTES);
        assertThat(Duration.ofMillis(defaultsBound.exportPollIntervalMs()).toSeconds())
                .isEqualTo(30L);
    }

    private static PropertySource<?> yaml(String classpathFile) throws IOException {
        return new YamlPropertySourceLoader()
                .load(classpathFile, new ClassPathResource(classpathFile))
                .getFirst();
    }
}
