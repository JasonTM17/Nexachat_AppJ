package com.nexachat.feature.ask.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
/** Pure interaction and copy rules for the Ask sheet header and composer. */
public final class AskSheetPolicy {

    private AskSheetPolicy() {
    }

    /** More than one turn makes New thread destructive enough to confirm first. */
    public static boolean confirmNewThread(int turnCount) {
        return turnCount > 1;
    }

    /** Follow-ups use their own composer counter label instead of "Question". */
    @StringRes
    public static int counterLabelRes(boolean hasTurns) {
        return hasTurns ? R.string.ask_follow_up_counter : R.string.ask_question_counter;
    }

    /**
     * Chat-name subtitle under the sheet title: the normalized conversation/peer name when
     * present, otherwise the generic fallback; blank when neither is available so the
     * subtitle view hides instead of leaving an empty line.
     */
    @NonNull
    public static String conversationSubtitle(@Nullable String conversationName,
                                              @Nullable String fallback) {
        String name = AskSuggestions.normalizeConversationName(conversationName);
        if (!name.isEmpty()) {
            return name;
        }
        return fallback == null ? "" : fallback.trim();
    }
}
