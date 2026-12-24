package com.nexachat.feature.groupcall.model;

import android.util.Log;
/**
 * Structured lifecycle/error logs for the group-call room. Never log tokens,
 * session ids, signal payloads, user names, or raw response bodies.
 *
 * <p>Android's {@code Log} is a stub in local JVM tests, so calls are guarded.
 */
public final class GroupCallLog {
    public static final String TAG = "GroupCall";

    private GroupCallLog() {
    }

    public static void d(String event) {
        try {
            Log.d(TAG, event);
        } catch (RuntimeException ignored) {
            // JVM unit tests run against the stubbed Android Log.
        }
    }

    public static void w(String event) {
        try {
            Log.w(TAG, event);
        } catch (RuntimeException ignored) {
        }
    }
}
