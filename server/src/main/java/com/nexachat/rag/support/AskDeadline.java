package com.nexachat.rag.support;

import java.util.concurrent.TimeUnit;
import com.nexachat.rag.exception.AskDeadlineExceededException;
/**
 * Nano-clock deadline for one synchronous ask request. The deadline is a
 * response-selection boundary: work that finishes too late is discarded and the
 * caller receives retryable timeout metadata instead of stale or over-budget output.
 */
public final class AskDeadline {

    private static final long MIN_NETWORK_BUDGET_MS = 100;

    private final long deadlineNanos;

    private AskDeadline(long deadlineNanos) {
        this.deadlineNanos = deadlineNanos;
    }

    public static AskDeadline start(long budgetMs) {
        return new AskDeadline(System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(1, budgetMs)));
    }

    public long remainingMs() {
        return TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
    }

    public boolean expired() {
        return System.nanoTime() - deadlineNanos >= 0;
    }

    public void check() {
        if (expired()) {
            throw new AskDeadlineExceededException();
        }
    }

    /** Remaining budget suitable for a nested network call. */
    public long networkBudgetMs() {
        check();
        long remaining = remainingMs();
        if (remaining < MIN_NETWORK_BUDGET_MS) {
            throw new AskDeadlineExceededException();
        }
        return remaining;
    }
}
