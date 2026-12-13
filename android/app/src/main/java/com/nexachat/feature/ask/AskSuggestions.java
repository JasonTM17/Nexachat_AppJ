package com.nexachat.feature.ask;

import androidx.annotation.StringRes;
import com.nexachat.R;
import java.util.List;

/** Editable question templates shown before the first ask in a sheet session. */
final class AskSuggestions {
    static final List<Suggestion> STARTERS = List.of(
            new Suggestion(R.string.ask_starter_timing, R.string.ask_suggestion_timing,
                    R.string.ask_topic_timing),
            new Suggestion(R.string.ask_starter_place, R.string.ask_suggestion_place,
                    R.string.ask_topic_place),
            new Suggestion(R.string.ask_starter_people, R.string.ask_suggestion_people,
                    R.string.ask_topic_people),
            new Suggestion(R.string.ask_starter_deadline, R.string.ask_suggestion_deadline,
                    R.string.ask_topic_deadline));

    record Suggestion(@StringRes int label, @StringRes int question, @StringRes int topic) {}

    private AskSuggestions() {
    }
}
