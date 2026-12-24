package com.nexachat.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
/** Phase 3 hardening toggles: STOMP outbound frame batching mode (off | dry-run | enforce). */
@ConfigurationProperties(prefix = "nexachat.hardening.p3")
public class HardeningP3Properties {

    private final StompBatchProperties stompBatch = new StompBatchProperties();

    public StompBatchProperties getStompBatch() {
        return stompBatch;
    }

    public enum Mode {
        OFF, DRY_RUN, ENFORCE
    }

    public static class StompBatchProperties {
        private Mode mode = Mode.OFF;
        private int cacheMaxEntries = 2048;
        private long cacheTtlMs = 2000L;

        public Mode getMode() {
            return mode;
        }

        public void setMode(String mode) {
            if (mode == null || mode.isBlank()) {
                this.mode = Mode.OFF;
                return;
            }
            this.mode = Mode.valueOf(mode.trim().toUpperCase().replace('-', '_'));
        }

        public int getCacheMaxEntries() {
            return cacheMaxEntries;
        }

        public void setCacheMaxEntries(int cacheMaxEntries) {
            this.cacheMaxEntries = Math.max(1, cacheMaxEntries);
        }

        public long getCacheTtlMs() {
            return cacheTtlMs;
        }

        public void setCacheTtlMs(long cacheTtlMs) {
            this.cacheTtlMs = Math.max(100L, cacheTtlMs);
        }
    }
}
