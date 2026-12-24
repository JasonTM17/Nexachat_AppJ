package com.nexachat.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
/** Properties for Phase 2 hardening: durable quota counters and fail-closed bounds. */
@ConfigurationProperties(prefix = "nexachat.hardening.p2")
public class HardeningP2Properties {

    private final QuotaStoreProperties quotaStore = new QuotaStoreProperties();

    public QuotaStoreProperties getQuotaStore() {
        return quotaStore;
    }

    public enum QuotaStoreMode {
        OFF, DRY_RUN, ENFORCE
    }

    public static class QuotaStoreProperties {
        // Durable by default: the in-memory RateLimitService evicts buckets after
        // 15 idle minutes, which silently reset daily feed quotas (M-03).
        private QuotaStoreMode mode = QuotaStoreMode.ENFORCE;
        private int maxEntries = 50_000;
        private long flushIntervalMs = 5_000L;

        public QuotaStoreMode getMode() {
            return mode;
        }

        public void setMode(String mode) {
            if (mode == null || mode.isBlank()) {
                this.mode = QuotaStoreMode.ENFORCE;
                return;
            }
            this.mode = QuotaStoreMode.valueOf(mode.trim().toUpperCase().replace('-', '_'));
        }

        public void setModeEnum(QuotaStoreMode mode) {
            this.mode = mode != null ? mode : QuotaStoreMode.ENFORCE;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = Math.max(1, maxEntries);
        }

        public long getFlushIntervalMs() {
            return flushIntervalMs;
        }

        public void setFlushIntervalMs(long flushIntervalMs) {
            this.flushIntervalMs = Math.max(100L, flushIntervalMs);
        }
    }
}
