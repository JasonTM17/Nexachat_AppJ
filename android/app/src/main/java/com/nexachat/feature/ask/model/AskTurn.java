package com.nexachat.feature.ask.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import com.nexachat.feature.ask.dto.AskResponse;
/** One completed question in the in-memory ask sheet thread. */
public final class AskTurn {
    public enum Status {
        ANSWER,
        NOT_FOUND,
        ERROR,
        RATE_LIMITED,
        CONSENT_REQUIRED
    }

    public enum Feedback {
        NONE,
        HELPFUL,
        NOT_HELPFUL
    }

    private final String question;
    private final Status status;
    @Nullable private final AskResponse response;
    @Nullable private final AskError error;
    @Nullable private final Long retryAfterSeconds;
    private final long retryAvailableAtMillis;
    private final boolean contextOmitted;
    private final boolean citationStale;
    private final Feedback feedback;
    @Nullable private final String noAnswerReason;
    @Nullable private final String clarificationHint;
    private final List<String> suggestedQuestions;

    private AskTurn(
            String question,
            Status status,
            @Nullable AskResponse response,
            @Nullable AskError error,
            @Nullable Long retryAfterSeconds,
            long retryAvailableAtMillis,
            boolean contextOmitted) {
        this(question, status, response, error, retryAfterSeconds, retryAvailableAtMillis,
                contextOmitted, false, Feedback.NONE, null, null, List.of());
    }

    private AskTurn(
            String question,
            Status status,
            @Nullable AskResponse response,
            @Nullable AskError error,
            @Nullable Long retryAfterSeconds,
            long retryAvailableAtMillis,
            boolean contextOmitted,
            boolean citationStale,
            Feedback feedback,
            @Nullable String noAnswerReason,
            @Nullable String clarificationHint,
            @Nullable List<String> suggestedQuestions) {
        this.question = Objects.requireNonNull(question, "question");
        this.status = Objects.requireNonNull(status, "status");
        this.response = response;
        this.error = error;
        this.retryAfterSeconds = retryAfterSeconds;
        this.retryAvailableAtMillis = retryAvailableAtMillis;
        this.contextOmitted = contextOmitted;
        this.citationStale = citationStale;
        this.feedback = Objects.requireNonNull(feedback, "feedback");
        this.noAnswerReason = noAnswerReason;
        this.clarificationHint = clarificationHint;
        this.suggestedQuestions = suggestedQuestions == null
                ? List.of() : List.copyOf(suggestedQuestions);
    }

    public static AskTurn answer(@NonNull String question, @NonNull AskResponse response) {
        Objects.requireNonNull(response, "response");
        return new AskTurn(question, Status.ANSWER, response, null, null, 0,
                response.isContextOmitted(), false, Feedback.NONE, null, null,
                response.getSuggestedQuestions());
    }

    public static AskTurn notFound(@NonNull String question, boolean contextOmitted) {
        return new AskTurn(question, Status.NOT_FOUND, null, null, null, 0, contextOmitted);
    }

    public static AskTurn notFound(
            @NonNull String question, @NonNull AskResponse response, @NonNull LongSupplier elapsedRealtime) {
        Objects.requireNonNull(response, "response");
        AskError reason = AskErrorMapper.fromNoAnswerReason(response.getNotFoundReason());
        boolean retryable = reason != null && reason.isTransientNoAnswer() && response.isRetryable();
        Long seconds = retryable ? response.getRetryAfterSeconds() : null;
        return new AskTurn(question, retryable ? Status.ERROR : Status.NOT_FOUND, null, reason,
                seconds, retryAvailableAt(seconds, elapsedRealtime), response.isContextOmitted(),
                false, Feedback.NONE, response.getNotFoundReason(),
                response.getClarificationHint(), response.getSuggestedQuestions());
    }

    public static AskTurn error(@NonNull String question, @NonNull AskError error) {
        return new AskTurn(question, Status.ERROR, null, error, null, 0, false);
    }

    public static AskTurn rateLimited(
            @NonNull String question, @Nullable Long retryAfterSeconds, @NonNull LongSupplier elapsedRealtime) {
        return new AskTurn(question, Status.RATE_LIMITED, null, AskError.RATE_LIMITED,
                retryAfterSeconds, retryAvailableAt(retryAfterSeconds, elapsedRealtime), false);
    }

    private static long retryAvailableAt(@Nullable Long seconds, LongSupplier elapsedRealtime) {
        return seconds == null ? 0 : elapsedRealtime.getAsLong() + seconds * 1000;
    }

    public static AskTurn consentRequired(@NonNull String question) {
        return new AskTurn(question, Status.CONSENT_REQUIRED, null, AskError.CONSENT_REQUIRED,
                null, 0, false);
    }

    @NonNull
    public String getQuestion() {
        return question;
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    @Nullable
    public AskResponse getResponse() {
        return response;
    }

    @Nullable
    public AskError getError() {
        return error;
    }

    @Nullable
    public Long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public boolean canRetry() {
        return status == Status.RATE_LIMITED || (status == Status.ERROR && error != null
                && (error == AskError.NETWORK || error == AskError.UNKNOWN || error.isTransientNoAnswer()));
    }

    public long remainingRetryMillis(long nowMillis) {
        return Math.max(0, retryAvailableAtMillis - nowMillis);
    }

    public boolean isContextOmitted() {
        return contextOmitted;
    }

    public boolean isCitationStale() {
        return citationStale;
    }

    /** Raw server abstain reason ({@code NO_EVIDENCE}, {@code LOW_SCORE}, ...); null otherwise. */
    @Nullable
    public String getNoAnswerReason() {
        return noAnswerReason;
    }

    /** Server-supplied clarification guidance for abstains; null when absent. */
    @Nullable
    public String getClarificationHint() {
        return clarificationHint;
    }

    /** Sanitized follow-up or clarification suggestions attached to this turn. */
    public List<String> getSuggestedQuestions() {
        return suggestedQuestions;
    }

    @NonNull
    public AskTurn withCitationStale(boolean stale) {
        if (this.citationStale == stale) {
            return this;
        }
        return new AskTurn(question, status, response, error, retryAfterSeconds,
                retryAvailableAtMillis, contextOmitted, stale, feedback,
                noAnswerReason, clarificationHint, suggestedQuestions);
    }

    @NonNull
    public Feedback getFeedback() {
        return feedback;
    }

    @NonNull
    public AskTurn withFeedback(@NonNull Feedback next) {
        Objects.requireNonNull(next, "next");
        if (this.feedback == next) {
            return this;
        }
        return new AskTurn(question, status, response, error, retryAfterSeconds,
                retryAvailableAtMillis, contextOmitted, citationStale, next,
                noAnswerReason, clarificationHint, suggestedQuestions);
    }
}
