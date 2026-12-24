package com.nexachat.feature.ask.model;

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

    @Test public void starterGridUsesTwoColumnsOnlyWhenCardsStayReadable() {
        // 360dp phone: 328dp content fits two 160dp cards; 320dp phone: 288dp falls back.
        assertEquals(2, AskSuggestions.gridColumns(328, 1f));
        assertEquals(2, AskSuggestions.gridColumns(304, 1f));
        assertEquals(1, AskSuggestions.gridColumns(303, 1f));
        assertEquals(1, AskSuggestions.gridColumns(288, 1f));
        // Larger text keeps two columns up to 130% and collapses to one at 150% / 200%.
        assertEquals(2, AskSuggestions.gridColumns(328, 1.3f));
        assertEquals(1, AskSuggestions.gridColumns(328, 1.5f));
        assertEquals(1, AskSuggestions.gridColumns(328, 2f));
        // Wide tablets keep two columns; unmeasured or nonsense widths fall back to one.
        assertEquals(2, AskSuggestions.gridColumns(608, 1f));
        assertEquals(1, AskSuggestions.gridColumns(0, 1f));
        assertEquals(1, AskSuggestions.gridColumns(-20, 1f));
    }

    private static List<Integer> questions(boolean group, String conversationName) {
        return AskSuggestions.forConversation(group, conversationName).stream()
                .map(AskSuggestions.Suggestion::question)
                .collect(java.util.stream.Collectors.toList());
    }
}
