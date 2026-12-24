package com.nexachat.feature.ask.dto;

import androidx.annotation.NonNull;
import java.util.Objects;
/** The exact saved question and answer proved by the server-issued receipt. */
public final class AskVerifiedPriorTurn {
    private final String question;
    private final String answer;
    private final String receipt;

    public AskVerifiedPriorTurn(@NonNull String question, @NonNull String answer, @NonNull String receipt) {
        this.question = Objects.requireNonNull(question, "question");
        this.answer = Objects.requireNonNull(answer, "answer");
        this.receipt = Objects.requireNonNull(receipt, "receipt");
    }

    @NonNull
    public String getQuestion() {
        return question;
    }

    @NonNull
    public String getAnswer() {
        return answer;
    }

    @NonNull
    public String getReceipt() {
        return receipt;
    }
}
