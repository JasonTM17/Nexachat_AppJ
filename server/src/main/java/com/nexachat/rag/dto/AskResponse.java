package com.nexachat.rag.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import com.nexachat.rag.model.AskExtraction;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskProvenance;
import com.nexachat.rag.model.AskReason;
import com.nexachat.rag.model.RagCitation;
/**
 * Ask result. {@code contextOmitted} is a neutral caller-facing flag: some
 * eligible messages were left out of the retrieval context because a member
 * opted out of AI processing. It never identifies which member opted out.
 *
 * <p>The reason, retry, provenance, extraction and relevance-aware omission
 * fields are additive metadata. Older clients can ignore them and continue to
 * use only {@code answer}, {@code citations}, {@code mode}, {@code contextOmitted}
 * and {@code usage}.</p>
 *
 * <p>{@code suggestedQuestions} and {@code clarificationHint} are additive
 * guidance fields: at most three short localized follow-up prompts on answers,
 * and a localized explanation plus rephrasing direction on not-found results.
 * They are generated from fixed localized templates, never from message bodies
 * or excluded/opted-out content.</p>
 */
public record AskResponse(
        @JsonInclude(JsonInclude.Include.ALWAYS) String answer,
        List<RagCitation> citations,
        AskMode mode,
        boolean contextOmitted,
        Usage usage,
        AskReason notFoundReason,
        AskReason degradationReason,
        boolean retryable,
        Integer retryAfterSeconds,
        AskProvenance provenance,
        boolean evidenceOmitted,
        boolean retrievalAffected,
        boolean sensitiveContentRedacted,
        AskExtraction extraction,
        @JsonInclude(JsonInclude.Include.NON_NULL) String historyReceipt,
        @JsonInclude(JsonInclude.Include.ALWAYS) List<String> suggestedQuestions,
        @JsonInclude(JsonInclude.Include.ALWAYS) String clarificationHint) {

    private static final int MAX_SUGGESTED_QUESTIONS = 3;
    private static final int MAX_SUGGESTED_QUESTION_CHARS = 120;

    public AskResponse {
        citations = citations == null ? List.of() : List.copyOf(citations);
        suggestedQuestions = sanitizeSuggestions(suggestedQuestions);
        clarificationHint = clarificationHint == null || clarificationHint.isBlank()
                ? null : clarificationHint.strip();
    }

    private static List<String> sanitizeSuggestions(List<String> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) {
            return List.of();
        }
        return suggestions.stream()
                .filter(suggestion -> suggestion != null && !suggestion.isBlank())
                .map(String::strip)
                .map(suggestion -> suggestion.length() > MAX_SUGGESTED_QUESTION_CHARS
                        ? suggestion.substring(0, MAX_SUGGESTED_QUESTION_CHARS).strip() : suggestion)
                .filter(suggestion -> !suggestion.isEmpty())
                .limit(MAX_SUGGESTED_QUESTIONS)
                .toList();
    }

    public AskResponse(String answer, List<RagCitation> citations, AskMode mode, boolean contextOmitted,
                       Usage usage, AskReason notFoundReason, AskReason degradationReason, boolean retryable,
                       Integer retryAfterSeconds, AskProvenance provenance, boolean evidenceOmitted,
                       boolean retrievalAffected, boolean sensitiveContentRedacted, AskExtraction extraction,
                       String historyReceipt) {
        this(answer, citations, mode, contextOmitted, usage, notFoundReason, degradationReason,
                retryable, retryAfterSeconds, provenance, evidenceOmitted, retrievalAffected,
                sensitiveContentRedacted, extraction, historyReceipt, List.of(), null);
    }

    public AskResponse(String answer, List<RagCitation> citations, AskMode mode, boolean contextOmitted,
                       Usage usage, AskReason notFoundReason, AskReason degradationReason, boolean retryable,
                       Integer retryAfterSeconds, AskProvenance provenance, boolean evidenceOmitted,
                       boolean retrievalAffected, boolean sensitiveContentRedacted, AskExtraction extraction) {
        this(answer, citations, mode, contextOmitted, usage, notFoundReason, degradationReason,
                retryable, retryAfterSeconds, provenance, evidenceOmitted, retrievalAffected,
                sensitiveContentRedacted, extraction, null, List.of(), null);
    }

    /** Compatibility constructor for callers that do not report extended metadata. */
    public AskResponse(String answer, List<RagCitation> citations, AskMode mode, Usage usage) {
        this(answer, citations, mode, false, usage);
    }

    /** Compatibility constructor before reason/provenance metadata existed. */
    public AskResponse(
            String answer,
            List<RagCitation> citations,
            AskMode mode,
            boolean contextOmitted,
            Usage usage) {
        this(answer, citations, mode, contextOmitted, usage,
                mode == AskMode.NOT_FOUND ? AskReason.NO_EVIDENCE : null,
                null, false, null, null, false, false, false, null);
    }

    public static AskResponse notFound(boolean contextOmitted) {
        return notFound(contextOmitted, AskReason.NO_EVIDENCE, false, null, false, false);
    }

    public static AskResponse notFound(
            boolean contextOmitted,
            AskReason reason,
            boolean retryable,
            Integer retryAfterSeconds,
            boolean evidenceOmitted,
            boolean llmAttempted) {
        return new AskResponse(
                null,
                List.of(),
                AskMode.NOT_FOUND,
                contextOmitted,
                new Usage(0, 0, false),
                reason,
                null,
                retryable,
                retryAfterSeconds,
                AskProvenance.attemptOnly(llmAttempted),
                evidenceOmitted,
                evidenceOmitted,
                false,
                null);
    }

    public AskResponse withEvidenceOmission(boolean omittedEvidence) {
        return new AskResponse(answer, citations, mode, contextOmitted, usage,
                notFoundReason, degradationReason, retryable, retryAfterSeconds, provenance,
                omittedEvidence, omittedEvidence, sensitiveContentRedacted, extraction, historyReceipt,
                suggestedQuestions, clarificationHint);
    }

    public AskResponse withProvenance(AskProvenance updated) {
        return new AskResponse(answer, citations, mode, contextOmitted, usage,
                notFoundReason, degradationReason, retryable, retryAfterSeconds, updated,
                evidenceOmitted, retrievalAffected, sensitiveContentRedacted, extraction, historyReceipt,
                suggestedQuestions, clarificationHint);
    }

    public AskResponse withHistoryReceipt(String receipt) {
        return new AskResponse(answer, citations, mode, contextOmitted, usage,
                notFoundReason, degradationReason, retryable, retryAfterSeconds, provenance,
                evidenceOmitted, retrievalAffected, sensitiveContentRedacted, extraction, receipt,
                suggestedQuestions, clarificationHint);
    }

    public AskResponse withGuidance(List<String> suggestions, String hint) {
        return new AskResponse(answer, citations, mode, contextOmitted, usage,
                notFoundReason, degradationReason, retryable, retryAfterSeconds, provenance,
                evidenceOmitted, retrievalAffected, sensitiveContentRedacted, extraction, historyReceipt,
                suggestions, hint);
    }

    public record Usage(int llmCalls, int inputChars, boolean cached, String provider) {

        public Usage(int llmCalls, int inputChars, boolean cached) {
            this(llmCalls, inputChars, cached, null);
        }
    }
}
