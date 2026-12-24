package com.nexachat.summary.llm.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
/**
 * Phase 6 operator hardening knobs for cross-lane AI call isolation, bounded
 * batch translation deadlines, single-flight follower waits, per-user daily
 * token caps, and existence-oracle normalization.
 */
@Component
@ConfigurationProperties(prefix = "nexachat.hardening.p6")
public class HardeningP6Properties {

    private boolean sharedBulkhead = true;
    private int llmPermits = 2;
    private long bulkheadAcquireTimeoutMs = 1_000L;
    private long translateBatchDeadlineMs = 60_000L;
    private int translateBatchMaxItems = 20;
    private long singleFlightFollowerWaitMs = 15_000L;
    private long dailyUserTokenBudget = 50_000L;
    private boolean normalizeNotMemberOracle = true;

    public boolean isSharedBulkhead() {
        return sharedBulkhead;
    }

    public void setSharedBulkhead(boolean sharedBulkhead) {
        this.sharedBulkhead = sharedBulkhead;
    }

    public int getLlmPermits() {
        return llmPermits;
    }

    public void setLlmPermits(int llmPermits) {
        this.llmPermits = Math.clamp(llmPermits, 1, 64);
    }

    public long getBulkheadAcquireTimeoutMs() {
        return bulkheadAcquireTimeoutMs;
    }

    public void setBulkheadAcquireTimeoutMs(long bulkheadAcquireTimeoutMs) {
        this.bulkheadAcquireTimeoutMs = Math.clamp(bulkheadAcquireTimeoutMs, 1L, 30_000L);
    }

    public long getTranslateBatchDeadlineMs() {
        return translateBatchDeadlineMs;
    }

    public void setTranslateBatchDeadlineMs(long translateBatchDeadlineMs) {
        this.translateBatchDeadlineMs = Math.clamp(translateBatchDeadlineMs, 1L, 120_000L);
    }

    public int getTranslateBatchMaxItems() {
        return translateBatchMaxItems;
    }

    public void setTranslateBatchMaxItems(int translateBatchMaxItems) {
        this.translateBatchMaxItems = Math.clamp(translateBatchMaxItems, 1, 20);
    }

    public long getSingleFlightFollowerWaitMs() {
        return singleFlightFollowerWaitMs;
    }

    public void setSingleFlightFollowerWaitMs(long singleFlightFollowerWaitMs) {
        this.singleFlightFollowerWaitMs = Math.clamp(singleFlightFollowerWaitMs, 1L, 120_000L);
    }

    public long getDailyUserTokenBudget() {
        return dailyUserTokenBudget;
    }

    public void setDailyUserTokenBudget(long dailyUserTokenBudget) {
        this.dailyUserTokenBudget = Math.max(0L, dailyUserTokenBudget);
    }

    public boolean isNormalizeNotMemberOracle() {
        return normalizeNotMemberOracle;
    }

    public void setNormalizeNotMemberOracle(boolean normalizeNotMemberOracle) {
        this.normalizeNotMemberOracle = normalizeNotMemberOracle;
    }
}
