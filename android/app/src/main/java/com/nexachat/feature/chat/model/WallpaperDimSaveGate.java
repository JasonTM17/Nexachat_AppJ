package com.nexachat.feature.chat.model;

/**
 * Keeps wallpaper dim saves to one per user action across touch, keyboard and
 * accessibility paths. Touch drags are committed by their stop callback;
 * other user-driven changes commit immediately.
 *
 * <p>Material's slider can dispatch a user change from ACTION_DOWN before
 * calling onStartTrackingTouch, so callers must {@link #beginTouch()} before
 * the slider handles the down event. {@link #endTouch()} clears the armed
 * state once, which makes a posted UP/CANCEL cleanup or a duplicate stop
 * callback harmless.
 */
public final class WallpaperDimSaveGate {
    private boolean syncing;
    private boolean touchTracking;

    public void beginSync() { syncing = true; }
    public void endSync() { syncing = false; }

    public void beginTouch() { touchTracking = true; }

    /**
     * Ends an armed touch gesture and reports whether this call should commit.
     * Returns false when no touch is armed (the stop callback already ran) so
     * cleanup, cancellation and duplicate stop callbacks cannot save twice.
     */
    public boolean endTouch() {
        if (!touchTracking) {
            return false;
        }
        touchTracking = false;
        return !syncing;
    }

    public boolean changeFromUser(boolean fromUser) {
        return fromUser && !syncing && !touchTracking;
    }
}
