package com.nexachat.feature.ask;

import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;
import com.nexachat.R;
import java.util.List;

/** Editable question templates shown before the first ask in a sheet session. */
final class AskSuggestions {
    static final List<Suggestion> STARTERS = List.of(
            new Suggestion(R.string.ask_starter_timing, R.string.ask_suggestion_timing,
                    R.string.ask_topic_timing, R.drawable.ic_ask_time),
            new Suggestion(R.string.ask_starter_place, R.string.ask_suggestion_place,
                    R.string.ask_topic_place, R.drawable.ic_location),
            new Suggestion(R.string.ask_starter_people, R.string.ask_suggestion_people,
                    R.string.ask_topic_people, R.drawable.ic_person_outline),
            new Suggestion(R.string.ask_starter_deadline, R.string.ask_suggestion_deadline,
                    R.string.ask_topic_deadline, R.drawable.ic_hourglass_top));

    static final List<Suggestion> PERSONAL_STARTERS = List.of(
            new Suggestion(R.string.ask_starter_recent, R.string.ask_suggestion_recent,
                    R.string.ask_topic_recent, R.drawable.ic_person_outline),
            new Suggestion(R.string.ask_starter_media, R.string.ask_suggestion_media,
                    R.string.ask_topic_media, R.drawable.ic_image),
            new Suggestion(R.string.ask_starter_personal_plan, R.string.ask_suggestion_personal_plan,
                    R.string.ask_topic_personal_plan, R.drawable.ic_ask_time),
            new Suggestion(R.string.ask_starter_reminder, R.string.ask_suggestion_reminder,
                    R.string.ask_topic_reminder, R.drawable.ic_hourglass_top));

    static List<Suggestion> forConversation(boolean group) {
        return group ? STARTERS : PERSONAL_STARTERS;
    }

    record Suggestion(@StringRes int label, @StringRes int question, @StringRes int topic,
                      @DrawableRes int icon) {}

    private AskSuggestions() {
    }
}
