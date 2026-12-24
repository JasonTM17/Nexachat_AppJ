package com.nexachat.summary.model;

public enum SummaryFallbackReason {
    NO_CONSENT,
    LLM_DISABLED,
    LLM_TIMEOUT,
    LLM_BAD_OUTPUT,
    LLM_HTTP_ERROR,
    NO_EXTERNAL_CONTEXT
}
