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
    @Nullable private final String degradationReason;
    private final boolean evidenceOmitted;
    private final boolean retrievalAffected;
    private final boolean sensitiveContentRedacted;
    @Nullable private final AskProvenance provenance;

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
        this(answer, citations, mode, usage, contextOmitted, notFoundReason, retryable,
                historyReceipt, null, false, false, false, null);
    }

    AskResponse(
            @Nullable String answer,
            @Nullable List<AskCitation> citations,
            @Nullable String mode,
            @Nullable AskUsage usage,
            boolean contextOmitted,
            @Nullable String notFoundReason,
            boolean retryable,
            @Nullable String historyReceipt,
            @Nullable String degradationReason,
            boolean evidenceOmitted,
            boolean retrievalAffected,
            boolean sensitiveContentRedacted,
            @Nullable AskProvenance provenance) {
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
        this.degradationReason = degradationReason;
        this.evidenceOmitted = evidenceOmitted;
        this.retrievalAffected = retrievalAffected;
        this.sensitiveContentRedacted = sensitiveContentRedacted;
        this.provenance = provenance;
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

    /** Machine-readable degradation reason (e.g. {@code PROVIDER_ERROR}); null when none. */
    @Nullable
    public String getDegradationReason() {
        return degradationReason;
    }

    /** True when some eligible evidence was omitted from the retrieval context. */
    public boolean isEvidenceOmitted() {
        return evidenceOmitted;
    }

    /** True when retrieval was affected for this answer (subset of {@link #isEvidenceOmitted()}). */
    public boolean isRetrievalAffected() {
        return retrievalAffected;
    }

    /** True when the server stripped sensitive content (including URLs) from the answer. */
    public boolean isSensitiveContentRedacted() {
        return sensitiveContentRedacted;
    }

    /** Additive answer lineage; null on older backends. */
    @Nullable
    public AskProvenance getProvenance() {
        return provenance;
    }

    boolean reportsMissingEvidence() {
        return "NOT_FOUND".equals(mode) && !retryable && (
                "NO_EVIDENCE".equals(notFoundReason) || "LOW_SCORE".equals(notFoundReason)
                        || "CONTEXT_SUPPRESSED".equals(notFoundReason));
    }
}
