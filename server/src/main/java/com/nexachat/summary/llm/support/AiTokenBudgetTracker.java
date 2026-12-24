package com.nexachat.summary.llm.support;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.rag.support.RagStats;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import com.nexachat.summary.llm.config.HardeningP6Properties;
/**
 * Tracks LLM token usage in {@link RagStats} and enforces the configurable daily
 * per-user AI token budget backed by {@link QuotaStore} ({@code rate_quota_counters}).
 */
@Component
public class AiTokenBudgetTracker {

    private static final String BUCKET_PREFIX = "ai:tokens:user:";
    private static final Duration DAY_WINDOW = Duration.ofDays(1);

    private final QuotaStore quotaStore;
    private final HardeningP6Properties properties;
    private final RagStats stats;

    public AiTokenBudgetTracker(QuotaStore quotaStore, HardeningP6Properties properties, RagStats stats) {
        this.quotaStore = quotaStore;
        this.properties = properties == null ? new HardeningP6Properties() : properties;
        this.stats = stats;
    }

    @Autowired
    public AiTokenBudgetTracker(
            ObjectProvider<QuotaStore> quotaStoreProvider,
            HardeningP6Properties properties,
            ObjectProvider<RagStats> statsProvider) {
        this(
                quotaStoreProvider != null ? quotaStoreProvider.getIfAvailable() : null,
                properties,
                statsProvider != null ? statsProvider.getIfAvailable() : null);
    }

    /**
     * Fails fast with {@code 429 RATE_LIMITED} and {@code Retry-After} when the user has
     * exhausted their configured daily AI token budget.
     */
    public void checkBudget(UUID userId) {
        long budget = properties.getDailyUserTokenBudget();
        if (userId == null || budget <= 0L || quotaStore == null) {
            return;
        }
        RateLimitService.Consumption consumption = quotaStore.checkBudget(bucketKey(userId), budget, DAY_WINDOW);
        if (!consumption.allowed()) {
            throw ApiException.of(
                    ApiErrorCode.RATE_LIMITED,
                    "Daily AI token budget exceeded",
                    Map.of("retryAfterSeconds", Math.max(1L, consumption.retryAfterSeconds())));
        }
    }

    /**
     * Propagates observed provider token usage to aggregate metrics and the caller's daily
     * {@link QuotaStore} bucket.
     */
    public void recordUsage(UUID userId, Integer promptTokens, Integer completionTokens) {
        if (stats != null) {
            stats.recordTokenUsage(promptTokens, completionTokens);
        }
        long prompt = promptTokens != null && promptTokens > 0 ? promptTokens : 0L;
        long completion = completionTokens != null && completionTokens > 0 ? completionTokens : 0L;
        long total = prompt + completion;
        if (total > 0L && userId != null && quotaStore != null) {
            quotaStore.recordUnits(bucketKey(userId), total, DAY_WINDOW);
        }
    }

    public static String bucketKey(UUID userId) {
        return BUCKET_PREFIX + userId;
    }
}
