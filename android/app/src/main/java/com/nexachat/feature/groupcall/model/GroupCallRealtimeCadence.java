package com.nexachat.feature.groupcall.model;

/**
 * Pure STOMP-connection cadence state machine for active group-call discovery.
 *
 * <p>The first observed connection state selects the cadence without requesting
 * an extra reconcile (each screen already refreshes once on resume). A
 * disconnected -> connected transition requests one immediate reconciliation
 * for updates missed during the outage and then the 30 s cadence; a
 * connected -> disconnected transition returns to the 3 s fallback without an
 * extra immediate request. Repeated identical states are no-ops.
 */
public final class GroupCallRealtimeCadence {
    /** Result of observing one STOMP connection state. */
    public record Step(long intervalMs, boolean changed, boolean reconcileNow) {
    }

    private boolean initialized;
    private boolean connected;

    public void reset() {
        initialized = false;
        connected = false;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public boolean isConnected() {
        return connected;
    }

    public long currentIntervalMs() {
        return GroupCallDiscoveryPolicy.pollIntervalMs(connected);
    }

    public Step onConnectionState(boolean nowConnected) {
        boolean wasInitialized = initialized;
        boolean wasConnected = connected;
        initialized = true;
        connected = nowConnected;
        boolean changed = !wasInitialized || wasConnected != nowConnected;
        boolean reconcileNow = wasInitialized && !wasConnected && nowConnected;
        return new Step(
                GroupCallDiscoveryPolicy.pollIntervalMs(nowConnected), changed, reconcileNow);
    }
}
