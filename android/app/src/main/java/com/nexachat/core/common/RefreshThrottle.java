package com.nexachat.core.common;

import androidx.annotation.NonNull;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Clock-injected refresh throttle for resume/foreground refresh triggers.
 * One instance tracks the last refresh attempt of one owner (a ViewModel).
 */
public final class RefreshThrottle {

    private final LongSupplier clock;
    private long lastRefreshAtMs;
    private boolean refreshed;

    public RefreshThrottle(@NonNull LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Returns true when at least {@code minIntervalMs} elapsed since the last
     * accepted refresh (or no refresh happened yet), and records this attempt.
     * A backward clock jump counts as elapsed so the screen can still recover.
     */
    public synchronized boolean shouldRefresh(long minIntervalMs) {
        long now = clock.getAsLong();
        if (!refreshed || elapsed(now, lastRefreshAtMs) >= Math.max(0L, minIntervalMs)) {
            refreshed = true;
            lastRefreshAtMs = now;
            return true;
        }
        return false;
    }

    /** Records a refresh triggered through another path (startup, pull-to-refresh, retry). */
    public synchronized void markRefreshed() {
        refreshed = true;
        lastRefreshAtMs = clock.getAsLong();
    }

    public synchronized void reset() {
        refreshed = false;
        lastRefreshAtMs = 0L;
    }

    private static long elapsed(long now, long since) {
        return now < since ? Long.MAX_VALUE : now - since;
    }
}
