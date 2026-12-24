package com.nexachat.feature.ask.model;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.R;
import java.util.List;
/** Reason-specific abstain copy, clarification hints, and safe fallback chips. */
public final class AskNotFoundCopy {
    public enum ReasonKind { NO_EVIDENCE, LOW_SCORE, CONTEXT_SUPPRESSED, OTHER }

    private AskNotFoundCopy() {
    }

    public static ReasonKind kind(@Nullable String reason) {
        if (reason == null) {
            return ReasonKind.OTHER;
        }
        return switch (reason.trim()) {
            case "NO_EVIDENCE" -> ReasonKind.NO_EVIDENCE;
            case "LOW_SCORE" -> ReasonKind.LOW_SCORE;
            case "CONTEXT_SUPPRESSED" -> ReasonKind.CONTEXT_SUPPRESSED;
            default -> ReasonKind.OTHER;
        };
    }

    public static int statusRes(@Nullable String reason) {
        return switch (kind(reason)) {
            case NO_EVIDENCE -> R.string.ask_not_found_no_evidence;
            case LOW_SCORE -> R.string.ask_not_found_low_score;
            case CONTEXT_SUPPRESSED -> R.string.ask_not_found_context_suppressed;
            case OTHER -> R.string.ask_not_found;
        };
    }

    public static int defaultHintRes(@Nullable String reason) {
        return switch (kind(reason)) {
            case NO_EVIDENCE -> R.string.ask_clarify_hint_no_evidence;
            case LOW_SCORE -> R.string.ask_clarify_hint_low_score;
            case CONTEXT_SUPPRESSED -> R.string.ask_clarify_hint_context_suppressed;
            case OTHER -> R.string.ask_clarify_hint_default;
        };
    }

    public static List<Integer> fallbackSuggestionRes(@Nullable String reason) {
        return switch (kind(reason)) {
            case LOW_SCORE -> List.of(R.string.ask_fallback_who, R.string.ask_fallback_when);
            case CONTEXT_SUPPRESSED -> List.of(R.string.ask_fallback_recent, R.string.ask_fallback_when);
            case NO_EVIDENCE, OTHER -> List.of(R.string.ask_fallback_when, R.string.ask_fallback_who);
        };
    }

    public static String serverHint(@NonNull AskTurn turn) {
        String hint = turn.getClarificationHint();
        return hint == null ? "" : hint.trim();
    }

    public static CharSequence clarificationText(@NonNull Context context, @NonNull AskTurn turn) {
        String hint = serverHint(turn);
        if (!hint.isEmpty()) {
            return hint;
        }
        return context.getString(defaultHintRes(turn.getNoAnswerReason()));
    }
}
