package com.nexachat.feature.ask.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import org.junit.Test;
public final class AskSheetPolicyTest {

    @Test
    public void newThreadAsksForConfirmationOnlyWhenMultiTurn() {
        assertFalse(AskSheetPolicy.confirmNewThread(0));
        assertFalse("a single turn clears immediately as before", AskSheetPolicy.confirmNewThread(1));
        assertTrue(AskSheetPolicy.confirmNewThread(2));
        assertTrue(AskSheetPolicy.confirmNewThread(8));
    }

    @Test
    public void composerCounterSwitchesLabelForFollowUps() {
        assertEquals(R.string.ask_question_counter, AskSheetPolicy.counterLabelRes(false));
        assertEquals(R.string.ask_follow_up_counter, AskSheetPolicy.counterLabelRes(true));
    }

    @Test
    public void headerSubtitleUsesTheChatNameOrAFallback() {
        assertEquals("Khánh Linh",
                AskSheetPolicy.conversationSubtitle("  Khánh   Linh  ", "Cuộc trò chuyện"));
        assertEquals("Cuộc trò chuyện", AskSheetPolicy.conversationSubtitle(null, "Cuộc trò chuyện"));
        assertEquals("Cuộc trò chuyện", AskSheetPolicy.conversationSubtitle("   ", "Cuộc trò chuyện"));
        assertEquals("Conversation", AskSheetPolicy.conversationSubtitle("", "  Conversation  "));
        assertEquals("Chat", AskSheetPolicy.conversationSubtitle("Chat", "Cuộc trò chuyện"));
        assertEquals("blank fallback hides the subtitle",
                "", AskSheetPolicy.conversationSubtitle(null, null));
        assertEquals("", AskSheetPolicy.conversationSubtitle(" \n\t ", "   "));
        assertEquals(AskSuggestions.MAX_CONVERSATION_NAME_CHARS,
                AskSheetPolicy.conversationSubtitle("A".repeat(120), "Fallback").length());
    }
}
