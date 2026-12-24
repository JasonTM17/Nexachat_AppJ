package com.nexachat.feature.ask.model;

/** Stable, presentation-safe error categories for ask requests. */
public enum AskError {
    VALIDATION,
    CHAT_UNAVAILABLE,
    RATE_LIMITED,
    CONSENT_REQUIRED,
    NETWORK,
    E2EE_UNAVAILABLE,
    TIMED_OUT,
    TEMPORARILY_UNAVAILABLE,
    CONTEXT_CHANGED,
    EXTERNAL_AI_UNAVAILABLE,
    FEATURE_UNAVAILABLE,
    BLOCKED,
    UNKNOWN;

    boolean isTransientNoAnswer() {
        return this == TIMED_OUT || this == TEMPORARILY_UNAVAILABLE || this == CONTEXT_CHANGED;
    }
}
