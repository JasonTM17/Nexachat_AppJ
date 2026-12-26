package com.nexachat.admin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
/**
 * Bounds for the asynchronous audit export worker. All values have safe
 * defaults so production needs no extra configuration; the scheduled poller
 * can be disabled in tests that drive the job explicitly.
 */
@ConfigurationProperties(prefix = "nexachat.admin.audit")
public record AdminAuditProperties(
        @DefaultValue("true") boolean exportEnabled,
        @DefaultValue("30000") long exportPollIntervalMs,
        @DefaultValue("24") int exportExpiryHours,
        @DefaultValue("100000") int exportMaxRows,
        @DefaultValue("5") int exportMaxActivePerActor,
        @DefaultValue("16777216") int exportMaxContentBytes) {

    /** Hard ceiling for one asynchronous export job, regardless of request input. */
    public static final int HARD_MAX_ROWS = 100_000;

    /** Default CSV byte budget: 16 MiB keeps one export's peak copies bounded on small heaps. */
    public static final int DEFAULT_MAX_CONTENT_BYTES = 16 * 1024 * 1024;

    /** Hard ceiling for the CSV byte budget (the historical 64 MiB limit). */
    public static final int HARD_MAX_CONTENT_BYTES = 64 * 1024 * 1024;

    /** Smallest accepted CSV byte budget; keeps clean size failures testable. */
    public static final int MIN_CONTENT_BYTES = 1_024;

    public AdminAuditProperties {
        if (exportPollIntervalMs < 1_000) {
            exportPollIntervalMs = 1_000;
        }
        if (exportExpiryHours < 1) {
            exportExpiryHours = 24;
        } else if (exportExpiryHours > 720) {
            exportExpiryHours = 720;
        }
        if (exportMaxRows < 1) {
            exportMaxRows = HARD_MAX_ROWS;
        } else if (exportMaxRows > HARD_MAX_ROWS) {
            exportMaxRows = HARD_MAX_ROWS;
        }
        if (exportMaxActivePerActor < 1) {
            exportMaxActivePerActor = 5;
        } else if (exportMaxActivePerActor > 50) {
            exportMaxActivePerActor = 50;
        }
        if (exportMaxContentBytes < MIN_CONTENT_BYTES) {
            exportMaxContentBytes = MIN_CONTENT_BYTES;
        } else if (exportMaxContentBytes > HARD_MAX_CONTENT_BYTES) {
            exportMaxContentBytes = HARD_MAX_CONTENT_BYTES;
        }
    }
}
