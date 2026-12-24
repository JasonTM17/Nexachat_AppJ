package com.nexachat.call.model;

/** Terminal reason reported by the server or inferred from a local failure. */
public enum CallEndReason {
    COMPLETED,
    REJECTED,
    CANCELLED,
    MISSED,
    BUSY,
    FAILED
}
