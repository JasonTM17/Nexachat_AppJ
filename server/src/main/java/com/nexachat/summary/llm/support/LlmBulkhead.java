package com.nexachat.summary.llm.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.rag.support.RagStats;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import com.nexachat.summary.llm.config.HardeningP6Properties;
/**
 * Shared fair semaphore across external AI outbound lanes (Ask LLM, Summary LLM,
 * Translation LLM, and External Embeddings) to prevent Tomcat worker thread
 * exhaustion on constrained nodes.
 */
@Component
public class LlmBulkhead {

    private static final Permit NOOP_PERMIT = () -> {};

    private final boolean enabled;
    private final long acquireTimeoutMs;
    private final Semaphore semaphore;
    private final RagStats stats;

    public LlmBulkhead(HardeningP6Properties properties) {
        this(properties, (RagStats) null);
    }

    public LlmBulkhead(HardeningP6Properties properties, RagStats stats) {
        HardeningP6Properties effective = properties == null ? new HardeningP6Properties() : properties;
        this.enabled = effective.isSharedBulkhead();
        this.acquireTimeoutMs = Math.max(1L, effective.getBulkheadAcquireTimeoutMs());
        this.semaphore = new Semaphore(Math.max(1, effective.getLlmPermits()), true);
        this.stats = stats;
    }

    @Autowired
    public LlmBulkhead(HardeningP6Properties properties, ObjectProvider<RagStats> statsProvider) {
        this(properties, statsProvider != null ? statsProvider.getIfAvailable() : null);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int availablePermits() {
        return semaphore.availablePermits();
    }

    /**
     * Acquires one outbound permit or fails fast with {@code 503 AI_BUSY} and
     * {@code Retry-After: 1}.
     */
    public Permit acquireOrThrow() {
        return acquireOrThrow(acquireTimeoutMs, null);
    }

    public Permit acquireOrThrow(Runnable onReject) {
        return acquireOrThrow(acquireTimeoutMs, onReject);
    }

    public Permit acquireOrThrow(long waitMs, Runnable onReject) {
        Permit permit = tryAcquire(waitMs, onReject);
        if (permit == null) {
            throw busyException();
        }
        return permit;
    }

    /**
     * Attempts to acquire an outbound permit within the configured timeout,
     * returning {@code null} (and invoking {@code onReject} when provided) on
     * contention or interrupt.
     */
    public Permit tryAcquire() {
        return tryAcquire(acquireTimeoutMs, null);
    }

    public Permit tryAcquire(Runnable onReject) {
        return tryAcquire(acquireTimeoutMs, onReject);
    }

    public Permit tryAcquire(long waitMs, Runnable onReject) {
        if (!enabled) {
            return NOOP_PERMIT;
        }
        long effectiveWaitMs = Math.max(0L, waitMs);
        try {
            if (!semaphore.tryAcquire(effectiveWaitMs, TimeUnit.MILLISECONDS)) {
                recordRejection(onReject);
                return null;
            }
            return new SemaphorePermit(semaphore);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            recordRejection(onReject);
            return null;
        }
    }

    private void recordRejection(Runnable onReject) {
        if (stats != null) {
            stats.recordLlmBulkheadRejection();
        }
        if (onReject != null) {
            onReject.run();
        }
    }

    public static ApiException busyException() {
        return ApiException.of(
                ApiErrorCode.AI_BUSY,
                "AI service is busy; retry shortly",
                Map.of("retryAfterSeconds", 1L));
    }

    @FunctionalInterface
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    private static final class SemaphorePermit implements Permit {
        private final Semaphore semaphore;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private SemaphorePermit(Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                semaphore.release();
            }
        }
    }
}
