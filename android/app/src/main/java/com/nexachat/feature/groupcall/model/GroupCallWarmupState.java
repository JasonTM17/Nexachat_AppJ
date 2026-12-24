package com.nexachat.feature.groupcall.model;

/**
 * Pure single-shot state machine for the proactive group-call WebView warmup.
 *
 * <p>A process starts {@code IDLE}. The idle warmup timer can be scheduled once
 * ({@code SCHEDULED}); while pending it can be postponed on user interaction,
 * cancelled when the call screen opens (back to {@code IDLE} so it can be
 * scheduled again after the call screen closes), or run immediately when the
 * app backgrounds. The first warmup attempt, or the first real room WebView,
 * moves the process to {@code DONE} permanently.
 */
public final class GroupCallWarmupState {
    public enum Phase { IDLE, SCHEDULED, DONE }

    private Phase phase = Phase.IDLE;

    /** Schedules the one-shot idle warmup if it has not run or been scheduled yet. */
    public boolean schedule() {
        if (phase != Phase.IDLE) return false;
        phase = Phase.SCHEDULED;
        return true;
    }

    /** True while a pending timer should be pushed back for user interaction. */
    public boolean postponeOnInteraction() {
        return phase == Phase.SCHEDULED;
    }

    /** Requests an immediate (background) run unless warmup already completed. */
    public boolean requestImmediate() {
        if (phase == Phase.DONE) return false;
        phase = Phase.SCHEDULED;
        return true;
    }

    /**
     * Claims the warmup runnable. Returns false for a stale or cancelled
     * runnable; a successful claim permanently moves the process to {@code DONE}.
     */
    public boolean beginRun() {
        if (phase != Phase.SCHEDULED) return false;
        phase = Phase.DONE;
        return true;
    }

    /** Cancels a pending warmup when the call screen opens; it may be rescheduled later. */
    public boolean cancelForActivity() {
        if (phase != Phase.SCHEDULED) return false;
        phase = Phase.IDLE;
        return true;
    }

    /** Marks the process warm when the real room creates its WebView and drops any pending run. */
    public boolean cancelForRoom() {
        boolean pending = phase == Phase.SCHEDULED;
        phase = Phase.DONE;
        return pending;
    }

    public Phase phase() {
        return phase;
    }
}
