package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.R;
import java.util.List;
import org.junit.Test;

public final class AskSuggestionsTest {
    @Test public void groupAndDirectSheetsOfferDifferentQuestionSets() {
        assertEquals(List.of(R.string.ask_suggestion_timing, R.string.ask_suggestion_place,
                        R.string.ask_suggestion_people, R.string.ask_suggestion_deadline),
                questions(true, null));
        assertEquals(List.of(R.string.ask_suggestion_recent, R.string.ask_suggestion_media,
                        R.string.ask_suggestion_personal_plan, R.string.ask_suggestion_reminder),
                questions(false, null));
    }

    @Test public void directChatWithPeerNameOffersPeerPromptFirst() {
        assertEquals(List.of(R.string.ask_suggestion_recent_peer, R.string.ask_suggestion_media,
                        R.string.ask_suggestion_personal_plan, R.string.ask_suggestion_reminder),
                questions(false, "Khánh Linh"));
        List<AskSuggestions.Suggestion> personalized =
                AskSuggestions.forConversation(false, "  Khánh   Linh  ");
        assertTrue(personalized.get(0).usesConversationName());
        assertFalse(personalized.get(1).usesConversationName());
        assertEquals(List.of(R.string.ask_suggestion_timing, R.string.ask_suggestion_place,
                        R.string.ask_suggestion_people, R.string.ask_suggestion_deadline),
                questions(true, "Khánh Linh"));
    }

    @Test public void blankPeerNameFallsBackToGenericDirectStarters() {
        assertEquals(List.of(R.string.ask_suggestion_recent, R.string.ask_suggestion_media,
                        R.string.ask_suggestion_personal_plan, R.string.ask_suggestion_reminder),
                questions(false, "   "));
        assertEquals(List.of(R.string.ask_suggestion_recent, R.string.ask_suggestion_media,
                        R.string.ask_suggestion_personal_plan, R.string.ask_suggestion_reminder),
                questions(false, null));
    }

    @Test public void conversationNameAndChipDraftAreSanitizedAndBounded() {
        assertEquals("Khánh Linh", AskSuggestions.normalizeConversationName("  Khánh\n\tLinh  "));
        assertEquals("", AskSuggestions.normalizeConversationName(null));
        String longName = "A".repeat(200);
        assertEquals(AskSuggestions.MAX_CONVERSATION_NAME_CHARS,
                AskSuggestions.normalizeConversationName(longName).length());
        assertEquals("Short question?", AskSuggestions.clampDraft("  Short question?  "));
        assertEquals(AskSuggestions.MAX_DRAFT_CHARS,
                AskSuggestions.clampDraft("q".repeat(800)).length());
        assertEquals("", AskSuggestions.clampDraft(null));
    }

    private static List<Integer> questions(boolean group, String conversationName) {
        return AskSuggestions.forConversation(group, conversationName).stream()
                .map(AskSuggestions.Suggestion::question)
                .collect(java.util.stream.Collectors.toList());
    }
}
