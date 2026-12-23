package com.nexachat.feature.ask;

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
}
