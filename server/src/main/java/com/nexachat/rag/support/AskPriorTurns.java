package com.nexachat.rag.support;

import java.util.ArrayList;
import java.util.List;
import com.nexachat.rag.model.AskPriorTurn;
/** Bounds legacy request fields for wire compatibility. */
public final class AskPriorTurns {
    public static final int MAX = 3;
    public static final int MAX_ANSWER_CHARS = 2_000;

    private AskPriorTurns() {
    }

    public static List<AskPriorTurn> sanitize(List<AskPriorTurn> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<AskPriorTurn> clean = new ArrayList<>();
        for (AskPriorTurn turn : raw) {
            if (turn == null) {
                continue;
            }
            String question = turn.question() == null ? "" : turn.question().strip();
            String answer = turn.answer() == null ? "" : turn.answer().strip();
            if (question.isEmpty() || answer.isEmpty()) {
                continue;
            }
            if (question.length() > 500) {
                question = question.substring(0, 500);
            }
            if (answer.length() > MAX_ANSWER_CHARS) {
                answer = answer.substring(0, MAX_ANSWER_CHARS);
            }
            clean.add(new AskPriorTurn(question, answer));
            if (clean.size() == MAX) {
                break;
            }
        }
        return List.copyOf(clean);
    }

}
