package com.nexachat.feature.ask.dto;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
/** Response body for the conversation ask endpoint. */
public final class AskResponse {
    public static final int MAX_SUGGESTED_QUESTIONS = 3;
    public static final int MAX_SUGGESTED_QUESTION_CHARS = 120;
    public static final int MAX_CLARIFICATION_HINT_CHARS = 300;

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
    @Nullable private final List<String> suggestedQuestions;
    @Nullable private final String clarificationHint;

    public AskResponse() {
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

    public AskResponse(
            @Nullable String answer,
            @Nullable List<AskCitation> citations,
            @Nullable String mode,
            @Nullable AskUsage usage,
            boolean contextOmitted,
            @Nullable String notFoundReason,
            boolean retryable) {
        this(answer, citations, mode, usage, contextOmitted, notFoundReason, retryable, null);
    }

    public AskResponse(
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

    public AskResponse(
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
        this.suggestedQuestions = null;
        this.clarificationHint = null;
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

    public boolean isContextChanged() {
        return "NOT_FOUND".equals(mode) && "CONTEXT_CHANGED".equals(notFoundReason);
    }

    public boolean requiresExternalConsent() {
        return "NOT_FOUND".equals(mode) && "CONSENT_REQUIRED".equals(notFoundReason);
    }

    @Nullable public String getNotFoundReason() { return notFoundReason; }

    public boolean isRetryable() { return retryable; }

    @Nullable
    public Long getRetryAfterSeconds() {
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

    /**
     * Optional follow-up suggestions from newer backends: sanitized plain text, deduplicated,
     * capped at 3 items of at most 120 characters. Empty on older backends.
     */
    public List<String> getSuggestedQuestions() {
        if (suggestedQuestions == null || suggestedQuestions.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> cleaned = new ArrayList<>(
                Math.min(MAX_SUGGESTED_QUESTIONS, suggestedQuestions.size()));
        for (String raw : suggestedQuestions) {
            if (cleaned.size() >= MAX_SUGGESTED_QUESTIONS) {
                break;
            }
            String text = sanitizePlainText(raw, MAX_SUGGESTED_QUESTION_CHARS);
            if (!text.isEmpty() && !cleaned.contains(text)) {
                cleaned.add(text);
            }
        }
        return cleaned.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(cleaned);
    }

    /**
     * Optional localized clarification guidance for abstains; null on success or older backends.
     */
    @Nullable
    public String getClarificationHint() {
        if (clarificationHint == null) {
            return null;
        }
        String cleaned = sanitizePlainText(clarificationHint, MAX_CLARIFICATION_HINT_CHARS);
        return cleaned.isEmpty() ? null : cleaned;
    }

    public static String sanitizePlainText(@Nullable String raw, int maxChars) {
        if (raw == null || maxChars <= 0) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(raw.length(), maxChars));
        boolean pendingSpace = false;
        for (int index = 0; index < raw.length() && out.length() < maxChars; index++) {
            char value = raw.charAt(index);
            if (Character.isWhitespace(value) || Character.isSpaceChar(value)
                    || Character.isISOControl(value)) {
                if (out.length() > 0) {
                    pendingSpace = true;
                }
            } else {
                if (pendingSpace) {
                    if (out.length() >= maxChars) {
                        break;
                    }
                    out.append(' ');
                    pendingSpace = false;
                }
                out.append(value);
            }
        }
        String cleaned = out.toString().trim();
        if (!cleaned.isEmpty() && Character.isHighSurrogate(cleaned.charAt(cleaned.length() - 1))) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        return cleaned;
    }

    public boolean reportsMissingEvidence() {
        return "NOT_FOUND".equals(mode) && !retryable && (
                "NO_EVIDENCE".equals(notFoundReason) || "LOW_SCORE".equals(notFoundReason)
                        || "CONTEXT_SUPPRESSED".equals(notFoundReason));
    }
}
