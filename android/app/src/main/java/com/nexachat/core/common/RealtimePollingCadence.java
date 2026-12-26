package com.nexachat.core.common;

import androidx.annotation.NonNull;

/**
 * STOMP-aware cadence for the REST fallback polls used by Inbox, in-chat inbox refreshes and
 * Contacts.
 *
 * <p>While the realtime socket is open, conversation and member changes arrive as STOMP events
 * (and {@code ConversationRepository.watchPushTriggers()} refreshes the inbox), so periodic REST
 * polling slows down to a bounded reconcile. While the socket is closed or reconnecting the 30 s
 * fallback poll stays active. The transition back to connected asks for one immediate refresh to
 * catch up on changes missed during the outage; the first observed state never asks for an extra
 * refresh because the screen already refreshes on resume.
 *
 * <p>Mirrors {@code GroupCallRealtimeCadence}; the clock-dependent tick decision lives here so
 * the "connected means no 30 s REST tick" rule is unit-testable without Android handlers.
 */
public final class RealtimePollingCadence {

    /** Slow reconcile for inbox/contacts while STOMP pushes live updates (5 minutes). */
    public static final long RECONCILE_INTERVAL_MS = 300_000L;
    /** Notes have no STOMP push on the server, so they reconcile faster while connected (2 minutes). */
    public static final long NOTES_RECONCILE_INTERVAL_MS = 120_000L;

    /** Result of observing one STOMP connection state. */
    public record ConnectionStep(long intervalMs, boolean changed, boolean refreshNow) {
    }

    /** Result of one periodic timer tick: whether to poll REST now and when to tick again. */
    public record TickStep(long nextDelayMs, boolean refreshNow) {
    }

    private boolean initialized;
    private boolean connected;
    private long windowStartedAtMs;

    public synchronized void reset() {
        initialized = false;
        connected = false;
        windowStartedAtMs = 0L;
    }

    public synchronized boolean isInitialized() {
        return initialized;
    }

    public synchronized boolean isConnected() {
        return connected;
    }

    /** Poll delay for the given connection state: fallback when offline, reconcile when open. */
    public static long intervalMs(boolean connected, long fallbackIntervalMs, long connectedIntervalMs) {
        return connected ? connectedIntervalMs : fallbackIntervalMs;
    }

    public synchronized long currentIntervalMs(long fallbackIntervalMs, long connectedIntervalMs) {
        return intervalMs(connected, fallbackIntervalMs, connectedIntervalMs);
    }

    /**
     * Observes a STOMP connection state at {@code nowMs}. The first observation selects the
     * cadence without an extra refresh; disconnected -> connected requests one immediate refresh;
     * connected -> disconnected swaps back to the fallback delay without an extra refresh. Every
     * transition restarts the connected reconcile window so a fallback timer posted before the
     * transition cannot trigger a REST tick while connected.
     */
    @NonNull
    public synchronized ConnectionStep onConnectionState(
            boolean nowConnected, long fallbackIntervalMs, long connectedIntervalMs, long nowMs) {
        boolean wasInitialized = initialized;
        boolean wasConnected = connected;
        initialized = true;
        connected = nowConnected;
        boolean changed = !wasInitialized || wasConnected != nowConnected;
        boolean refreshNow = wasInitialized && !wasConnected && nowConnected;
        if (changed) {
            windowStartedAtMs = nowMs;
        }
        return new ConnectionStep(
                intervalMs(nowConnected, fallbackIntervalMs, connectedIntervalMs),
                changed,
                refreshNow);
    }

    /**
     * Decides what a periodic timer tick should do. While disconnected every fallback tick polls
     * REST. While connected a tick only polls once the reconcile interval elapsed since the
     * window started (the last connection transition or accepted reconcile tick), so a fallback
     * timer that fires around a reconnect never issues a 30 s REST call; it is re-armed for the
     * remaining reconcile delay instead.
     */
    @NonNull
    public synchronized TickStep onTimerTick(
            long nowMs, long fallbackIntervalMs, long connectedIntervalMs) {
        long interval = intervalMs(connected, fallbackIntervalMs, connectedIntervalMs);
        if (!initialized || !connected) {
            windowStartedAtMs = nowMs;
            return new TickStep(interval, true);
        }
        boolean due = nowMs < windowStartedAtMs
                || nowMs - windowStartedAtMs >= connectedIntervalMs;
        if (due) {
            windowStartedAtMs = nowMs;
            return new TickStep(interval, true);
        }
        long remaining = connectedIntervalMs - (nowMs - windowStartedAtMs);
        return new TickStep(Math.max(1L, Math.min(interval, remaining)), false);
    }
}
