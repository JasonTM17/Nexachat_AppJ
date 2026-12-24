package com.nexachat.summary.model;

/** Stable client-side error categories for summary and consent requests. */
public enum SummaryError {
    TOO_FEW,
    RATE_LIMITED,
    NOT_MEMBER,
    CONSENT_CHANGED,
    E2EE_UNAVAILABLE,
    INVALID_TIME_ZONE,
    LOCAL_MODE_UNAVAILABLE,
    NETWORK,
    UNKNOWN
}
