package com.nexachat.feature.chat;

/**
 * Keeps wallpaper dim saves to one per user action across touch, keyboard and
 * accessibility paths. Touch drags are committed by their stop callback;
 * other user-driven changes commit immediately.
 */
final class WallpaperDimSaveGate {
    private boolean syncing;
    private boolean touchTracking;

    void beginSync() { syncing = true; }
    void endSync() { syncing = false; }

    void beginTouch() { touchTracking = true; }

    boolean endTouch() {
        touchTracking = false;
        return !syncing;
    }

    boolean changeFromUser(boolean fromUser) {
        return fromUser && !syncing && !touchTracking;
    }
}
