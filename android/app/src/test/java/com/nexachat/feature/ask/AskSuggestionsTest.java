package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;

import com.nexachat.R;
import java.util.List;
import org.junit.Test;

public final class AskSuggestionsTest {
    @Test public void groupAndDirectSheetsOfferDifferentQuestionSets() {
        assertEquals(List.of(R.string.ask_suggestion_timing, R.string.ask_suggestion_place,
                        R.string.ask_suggestion_people, R.string.ask_suggestion_deadline),
                questions(true));
        assertEquals(List.of(R.string.ask_suggestion_recent, R.string.ask_suggestion_media,
                        R.string.ask_suggestion_personal_plan, R.string.ask_suggestion_reminder),
                questions(false));
    }

    private static List<Integer> questions(boolean group) {
        return AskSuggestions.forConversation(group).stream().map(AskSuggestions.Suggestion::question)
                .collect(java.util.stream.Collectors.toList());
    }
}
