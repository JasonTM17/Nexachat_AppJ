package com.nexachat.feature.ask;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Response body for the conversation ask endpoint. */
public final class AskResponse {
    @Nullable private final String answer;
    @Nullable private final List<AskCitation> citations;
    @Nullable private final String mode;
    @Nullable private final AskUsage usage;
    private final boolean contextOmitted;
    @Nullable private final String notFoundReason;
    private final boolean retryable;
    @Nullable private final Long retryAfterSeconds;
    @Nullable private final String historyReceipt;

    AskResponse() {
        this(null, Collections.emptyList(), null, null);
    }

    public AskResponse(
            @Nullable String answer,
            @Nullable List<AskCitation> citations,
            @Nullable String mode,
            @Nullable AskUsage usage) {
        this(answer, citations, mode, usage, false);
    }

    public AskResponse(
            @Nullable String answer,
            @Nullable List<AskCitation> citations,
            @Nullable String mode,
            @Nullable AskUsage usage,
            boolean contextOmitted) {
        this(answer, citations, mode, usage, contextOmitted, null, false);
    }

    AskResponse(
            @Nullable String answer,
            @Nullable List<AskCitation> citations,
            @Nullable String mode,
            @Nullable AskUsage usage,
            boolean contextOmitted,
            @Nullable String notFoundReason,
            boolean retryable) {
        this(answer, citations, mode, usage, contextOmitted, notFoundReason, retryable, null);
    }

    AskResponse(
            @Nullable String answer,
            @Nullable List<AskCitation> citations,
            @Nullable String mode,
            @Nullable AskUsage usage,
            boolean contextOmitted,
            @Nullable String notFoundReason,
            boolean retryable,
            @Nullable String historyReceipt) {
        this.answer = answer;
        this.citations = citations == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(citations));
        this.mode = mode;
        this.usage = usage;
        this.contextOmitted = contextOmitted;
        this.notFoundReason = notFoundReason;
        this.retryable = retryable;
        this.retryAfterSeconds = null;
        this.historyReceipt = historyReceipt;
    }

    @Nullable
    public String getAnswer() {
        return answer;
    }

    public List<AskCitation> getCitations() {
        return citations == null ? Collections.emptyList() : citations;
    }

    @Nullable
    public String getMode() {
        return mode;
    }

    @Nullable
    public AskUsage getUsage() {
        return usage;
    }

    @Nullable
    public String getHistoryReceipt() {
        return historyReceipt;
    }

    boolean isContextChanged() {
        return "NOT_FOUND".equals(mode) && "CONTEXT_CHANGED".equals(notFoundReason);
    }

    boolean requiresExternalConsent() {
        return "NOT_FOUND".equals(mode) && "CONSENT_REQUIRED".equals(notFoundReason);
    }

    @Nullable String getNotFoundReason() { return notFoundReason; }

    boolean isRetryable() { return retryable; }

    @Nullable
    Long getRetryAfterSeconds() {
        return retryAfterSeconds != null && retryAfterSeconds > 0
                && retryAfterSeconds <= Integer.MAX_VALUE ? retryAfterSeconds : null;
    }

    /**
     * Neutral flag from the server: some eligible messages were left out of the
     * retrieval context. It never identifies the member whose messages were omitted.
     */
    public boolean isContextOmitted() {
        return contextOmitted;
    }

    boolean reportsMissingEvidence() {
        return "NOT_FOUND".equals(mode) && !retryable && (
                "NO_EVIDENCE".equals(notFoundReason) || "LOW_SCORE".equals(notFoundReason)
                        || "CONTEXT_SUPPRESSED".equals(notFoundReason));
    }
}
