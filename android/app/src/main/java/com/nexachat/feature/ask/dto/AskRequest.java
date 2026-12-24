package com.nexachat.feature.ask.dto;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
/** Request body for the conversation ask endpoint. */
public final class AskRequest {
    private final String question;
    @Nullable private final String language;
    @Nullable private final List<AskPriorTurn> priorTurns;
    @Nullable private final List<AskVerifiedPriorTurn> verifiedPriorTurns;

    public AskRequest(@NonNull String question, @Nullable String language) {
        this(question, language, null);
    }

    public AskRequest(
            @NonNull String question,
            @Nullable String language,
            @Nullable List<AskPriorTurn> priorTurns) {
        this(question, language, priorTurns, null);
    }

    private AskRequest(
            @NonNull String question,
            @Nullable String language,
            @Nullable List<AskPriorTurn> priorTurns,
            @Nullable List<AskVerifiedPriorTurn> verifiedPriorTurns) {
        this.question = Objects.requireNonNull(question, "question");
        this.language = language;
        this.priorTurns = priorTurns == null || priorTurns.isEmpty()
                ? null
                : Collections.unmodifiableList(new ArrayList<>(priorTurns));
        this.verifiedPriorTurns = verifiedPriorTurns == null || verifiedPriorTurns.isEmpty()
                ? null
                : Collections.unmodifiableList(new ArrayList<>(verifiedPriorTurns));
    }

    @NonNull
    public static AskRequest withVerifiedPriorTurns(
            @NonNull String question,
            @Nullable String language,
            @NonNull List<AskVerifiedPriorTurn> verifiedPriorTurns) {
        return new AskRequest(question, language, null, verifiedPriorTurns);
    }

    @NonNull
    public AskRequest withQuestion(@NonNull String normalizedQuestion) {
        return new AskRequest(normalizedQuestion, language, priorTurns, verifiedPriorTurns);
    }

    @NonNull
    public String getQuestion() {
        return question;
    }

    @Nullable
    public String getLanguage() {
        return language;
    }

    @Nullable
    public List<AskPriorTurn> getPriorTurns() {
        return priorTurns;
    }

    @NonNull
    public List<AskVerifiedPriorTurn> getVerifiedPriorTurns() {
        return verifiedPriorTurns == null ? List.of() : verifiedPriorTurns;
    }
}
