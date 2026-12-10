package com.nexachat.rag;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Phase 8 retrieval upgrade and background indexing knobs.
 */
@Component
@ConfigurationProperties(prefix = "nexachat.hardening.p8")
public class HardeningP8Properties {

    private final HybridFts hybridFts = new HybridFts();
    private boolean backfillExternalEnabled = false;

    public HybridFts getHybridFts() {
        return hybridFts;
    }

    public boolean isBackfillExternalEnabled() {
        return backfillExternalEnabled;
    }

    public void setBackfillExternalEnabled(boolean backfillExternalEnabled) {
        this.backfillExternalEnabled = backfillExternalEnabled;
    }

    public static class HybridFts {
        private boolean enabled = true;
        private int candidateLimit = 100;
        private int rrfK = 60;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getCandidateLimit() {
            return candidateLimit;
        }

        public void setCandidateLimit(int candidateLimit) {
            this.candidateLimit = Math.clamp(candidateLimit, 1, 500);
        }

        public int getRrfK() {
            return rrfK;
        }

        public void setRrfK(int rrfK) {
            this.rrfK = Math.clamp(rrfK, 1, 1000);
        }
    }
}
