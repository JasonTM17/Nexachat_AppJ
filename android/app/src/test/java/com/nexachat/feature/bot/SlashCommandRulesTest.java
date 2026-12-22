package com.nexachat.feature.bot;

import static org.junit.Assert.*;

import com.nexachat.feature.chat.MentionDraft;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class SlashCommandRulesTest {
    private static final SlashCommandRules.Eligibility ELIGIBLE =
            new SlashCommandRules.Eligibility(false, false, false, false, false);

    @Test public void suggestionsUseInstalledCatalogAndQualifiedCommandTargetPrefixes() {
        ConversationBotsDto state = state(true, true);
        assertEquals(List.of("/help@helper_bot", "/echo@helper_bot", "/help@dice_bot", "/roll@dice_bot"),
                tokens(SlashCommandRules.suggestions("/", 1, state, ELIGIBLE)));
        assertEquals(List.of("/help@helper_bot", "/help@dice_bot"),
                tokens(SlashCommandRules.suggestions("/he", 3, state, ELIGIBLE)));
        assertEquals(List.of("/help@helper_bot"),
                tokens(SlashCommandRules.suggestions("/HELP@HE", 8, state, ELIGIBLE)));
        assertEquals(List.of("/help@dice_bot", "/roll@dice_bot"),
                tokens(SlashCommandRules.suggestions("/", 1, state(false, true), ELIGIBLE)));
    }

    @Test public void emptyCatalogAndNoMatchRemainEligibleForOpenBotsAction() {
        assertTrue(SlashCommandRules.isSlashQuery("/", 1, ELIGIBLE));
        assertTrue(SlashCommandRules.isSlashQuery("/unknown", 8, ELIGIBLE));
        assertTrue(SlashCommandRules.suggestions("/", 1, state(false, false), ELIGIBLE).isEmpty());
        assertTrue(SlashCommandRules.suggestions("/unknown", 8, state(true, true), ELIGIBLE).isEmpty());
    }

    @Test public void unavailableAndIneligibleComposerStatesHaveNoSuggestions() {
        ConversationBotsDto unavailable = new ConversationBotsDto(state(true, true).getBots(), false, false, "E2EE");
        assertTrue(SlashCommandRules.suggestions("/", 1, unavailable, ELIGIBLE).isEmpty());
        for (int index = 0; index < 5; index++) {
            var eligibility = new SlashCommandRules.Eligibility(index == 0, index == 1,
                    index == 2, index == 3, index == 4);
            assertFalse(SlashCommandRules.isSlashQuery("/", 1, eligibility));
            assertTrue(SlashCommandRules.suggestions("/", 1, state(true, true), eligibility).isEmpty());
        }
    }

    @Test public void ordinaryTextArgumentEditingAndMalformedTokensAreHidden() {
        for (String text : List.of("hello /he", " /he", "/he!", "/help@a@b", "/@he",
                "/" + "a".repeat(33), "/help@" + "a".repeat(33))) {
            assertFalse(text, SlashCommandRules.isSlashQuery(text, text.length(), ELIGIBLE));
        }
        assertFalse(SlashCommandRules.isSlashQuery("/echo hello", 8, ELIGIBLE));
        assertTrue(SlashCommandRules.isSlashQuery("/echo hello", 5, ELIGIBLE));
        assertEquals(List.of("/echo@helper_bot"),
                tokens(SlashCommandRules.suggestions("/echo hello", 3, state(true, true), ELIGIBLE)));
    }

    @Test public void suggestionsAreStableAndCappedAtTwelve() {
        List<BotDto.Command> commands = new ArrayList<>();
        for (int i = 0; i < 20; i++) commands.add(new BotDto.Command("c" + i, "Command " + i, "/c" + i + "@many_bot"));
        var many = new BotDto("many", "many_bot", "Many", "Many commands", true, commands);
        var state = new ConversationBotsDto(List.of(many), true, true, null);
        var suggestions = SlashCommandRules.suggestions("/", 1, state, ELIGIBLE);
        assertEquals(12, suggestions.size());
        assertEquals("/c0@many_bot", suggestions.get(0).getQualifiedCommand());
        assertEquals("/c11@many_bot", suggestions.get(11).getQualifiedCommand());
    }

    @Test public void insertionPreservesUnicodeArgumentsAndExtraWhitespace() {
        String before = "/ec   tiếng Việt 🌸";
        var insertion = SlashCommandRules.insert(before, echo());
        assertEquals("/echo@helper_bot   tiếng Việt 🌸", insertion.getText());
        assertEquals("/echo@helper_bot ".length(), insertion.getCaretPosition());
        assertEquals(0, insertion.getReplacementStart());
        assertEquals(4, insertion.getReplacementEnd());
        assertEquals("/echo@helper_bot ".length(), insertion.getReplacementLength());
        assertEquals("/echo@helper_bot ", SlashCommandRules.insert("/ec", echo()).getText());
    }

    @Test public void replacementRangePreservesRealMentionDraftOffsets() {
        String before = "/ec hi @Bob";
        MentionDraft draft = MentionDraft.empty(before).withMention(before, "bob", before.indexOf("@Bob"), 4);
        var insertion = SlashCommandRules.insert(before, echo());
        MentionDraft next = draft.afterEdit(insertion.getReplacementStart(),
                insertion.getReplacementEnd() - insertion.getReplacementStart(),
                insertion.getReplacementLength(), insertion.getText());
        assertEquals(1, next.getMentions().size());
        var mention = next.getMentions().get(0);
        assertEquals("bob", mention.getUserId());
        assertEquals(insertion.getText().indexOf("@Bob"), mention.getOffset());
        assertEquals("@Bob", insertion.getText().substring(mention.getOffset(), mention.getOffset() + mention.getLength()));
    }

    @Test public void helpInsertionPreservesAnOrdinaryDraftAsArguments() {
        var insertion = SlashCommandRules.insert("hello 🌸", echo());
        assertEquals("/echo@helper_bot hello 🌸", insertion.getText());
        assertEquals(0, insertion.getReplacementEnd());
        assertEquals("/echo@helper_bot ".length(), insertion.getCaretPosition());
        assertEquals("/echo@helper_bot text", SlashCommandRules.insert("/ec\ttext", echo()).getText());
    }

    private static SlashCommandRules.Candidate echo() {
        return SlashCommandRules.suggestions("/ec", 3, state(true, true), ELIGIBLE).get(0);
    }
    private static List<String> tokens(List<SlashCommandRules.Candidate> values) {
        return values.stream().map(SlashCommandRules.Candidate::getQualifiedCommand).toList();
    }
    private static ConversationBotsDto state(boolean helper, boolean dice) {
        return new ConversationBotsDto(List.of(
                new BotDto("helper", "helper_bot", "Helper Bot", "Help", helper, List.of(
                        new BotDto.Command("help", "Help", "/help@helper_bot"),
                        new BotDto.Command("echo", "Echo", "/echo@helper_bot <text>"))),
                new BotDto("dice", "dice_bot", "Dice Bot", "Dice", dice, List.of(
                        new BotDto.Command("help", "Help", "/help@dice_bot"),
                        new BotDto.Command("roll", "Roll", "/roll@dice_bot [sides]")))), true, true, null);
    }
}
