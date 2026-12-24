package com.nexachat.feature.bot;


import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import com.nexachat.feature.bot.model.SlashCommandRules;
import static org.junit.Assert.*;

import com.nexachat.feature.chat.model.MentionDraft;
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

    @Test public void suggestionsIncludeInstalledMetadataBeyondFirstFiftyBots() {
        List<BotDto> bots = new ArrayList<>();
        for (int i = 0; i < 55; i++) {
            bots.add(new BotDto("bot-" + i, "many_bot" + i, "Many " + i, "Desc", true,
                    List.of(new BotDto.Command("cmd" + i, "Command " + i,
                            "/cmd" + i + "@many_bot" + i)),
                    BotDto.KIND_EXTERNAL, Boolean.TRUE, 1L));
        }
        ConversationBotsDto state = new ConversationBotsDto(bots, true, true, null);
        List<SlashCommandRules.Candidate> found =
                SlashCommandRules.suggestions("/cmd54", 6, state, ELIGIBLE);
        assertEquals(1, found.size());
        assertEquals("/cmd54@many_bot54", found.get(0).getQualifiedCommand());
        assertEquals(List.of("/cmd54@many_bot54"),
                tokens(SlashCommandRules.suggestions("/cmd54", 6, state, ELIGIBLE)));
    }

    @Test public void disabledAndUninstalledBotsAreNeverSuggestedOrRevalidated() {
        BotDto disabled = new BotDto("disabled", "disabled_bot", "Disabled", "Desc", true,
                List.of(new BotDto.Command("ping", "Ping", "/ping@disabled_bot")),
                BotDto.KIND_EXTERNAL, Boolean.FALSE, 2L);
        BotDto uninstalled = new BotDto("uninstalled", "uninstalled_bot", "Uninstalled", "Desc",
                false, List.of(new BotDto.Command("pong", "Pong", "/pong@uninstalled_bot")),
                BotDto.KIND_EXTERNAL, Boolean.TRUE, 2L);
        ConversationBotsDto state = new ConversationBotsDto(
                List.of(disabled, uninstalled), true, true, null);
        assertTrue(SlashCommandRules.suggestions("/", 1, state, ELIGIBLE).isEmpty());
        assertNull(SlashCommandRules.currentCandidate(state, "disabled", "disabled_bot", "ping"));
        assertNull(SlashCommandRules.currentCandidate(state,
                "uninstalled", "uninstalled_bot", "pong"));
        var candidate = SlashCommandRules.candidate(disabled, disabled.getCommands().get(0));
        assertNull(SlashCommandRules.insertIfCurrent("/pi", candidate, state));
        assertTrue(SlashCommandRules.suggestions("/", 1,
                new ConversationBotsDto(List.of(disabled), true, false, "E2EE"), ELIGIBLE).isEmpty());
        assertNull(SlashCommandRules.insertIfCurrent("/pi", candidate,
                new ConversationBotsDto(List.of(disabled), true, false, "E2EE")));
    }

    @Test public void revalidationUsesLatestIdentityInstallAndCommands() {
        BotDto oldBot = new BotDto("bot-1", "echo_bot", "Echo", "Old desc", true,
                List.of(new BotDto.Command("echo", "Old echo usage", "/echo@echo_bot")),
                BotDto.KIND_EXTERNAL, Boolean.TRUE, 1L);
        SlashCommandRules.Candidate selected = SlashCommandRules.suggestions(
                "/ec", 3, new ConversationBotsDto(List.of(oldBot), true, true, null), ELIGIBLE).get(0);
        BotDto latest = new BotDto("bot-1", "echo_bot", "Echo New", "New desc", true,
                List.of(new BotDto.Command("echo", "Latest echo", "/echo@echo_bot <text>")),
                BotDto.KIND_EXTERNAL, Boolean.TRUE, 4L);
        ConversationBotsDto state = new ConversationBotsDto(List.of(latest), true, true, null);
        SlashCommandRules.Candidate current = SlashCommandRules.revalidate(state, selected);
        assertNotNull(current);
        assertEquals("Latest echo", current.getDescription());
        assertEquals("Echo New", current.getBotName());
        assertEquals("bot-1", current.getBotId());
        assertNull(SlashCommandRules.currentCandidate(state, "other-id", "echo_bot", "echo"));
        assertNull(SlashCommandRules.currentCandidate(state, "bot-1", "other_bot", "echo"));
        assertNull(SlashCommandRules.currentCandidate(state, "bot-1", "echo_bot", "missing"));
        BotDto removed = new BotDto("bot-1", "echo_bot", "Echo New", "New desc", true,
                List.of(new BotDto.Command("roll", "Roll", "/roll@echo_bot")),
                BotDto.KIND_EXTERNAL, Boolean.TRUE, 5L);
        ConversationBotsDto updated = new ConversationBotsDto(List.of(removed), true, true, null);
        assertNull(SlashCommandRules.revalidate(updated, selected));
        assertNull(SlashCommandRules.insertIfCurrent("/ec hi", selected, updated));
    }

    @Test public void insertIfCurrentPreservesArgumentsMentionsAndIneligibility() {
        BotDto echoBot = new BotDto("echo-id", "echo_bot", "Echo", "Echo", true,
                List.of(new BotDto.Command("echo", "Echo args", "/echo@echo_bot <text>")),
                BotDto.KIND_EXTERNAL, Boolean.TRUE, 1L);
        ConversationBotsDto state = new ConversationBotsDto(List.of(echoBot), true, true, null);
        SlashCommandRules.Candidate selected = SlashCommandRules.suggestions(
                "/ec", 3, state, ELIGIBLE).get(0);
        String before = "/ec   tiếng Việt @Bob";
        MentionDraft draft = MentionDraft.empty(before)
                .withMention(before, "bob", before.indexOf("@Bob"), 4);
        SlashCommandRules.Insertion insertion =
                SlashCommandRules.insertIfCurrent(before, selected, state, ELIGIBLE);
        assertNotNull(insertion);
        assertEquals("/echo@echo_bot   tiếng Việt @Bob", insertion.getText());
        assertEquals("/echo@echo_bot ".length(), insertion.getCaretPosition());
        assertEquals(0, insertion.getReplacementStart());
        assertEquals(4, insertion.getReplacementEnd());
        MentionDraft next = draft.afterEdit(insertion.getReplacementStart(),
                insertion.getReplacementEnd() - insertion.getReplacementStart(),
                insertion.getReplacementLength(), insertion.getText());
        assertEquals(1, next.getMentions().size());
        assertEquals("@Bob", insertion.getText().substring(next.getMentions().get(0).getOffset(),
                next.getMentions().get(0).getOffset() + next.getMentions().get(0).getLength()));
        // Ordinary draft/reply context stays untouched arguments; insertion never sends.
        assertEquals("/echo@echo_bot hi @Bob",
                SlashCommandRules.insertIfCurrent("hi @Bob", selected, state).getText());
        String replyDraft = "reply-context";
        SlashCommandRules.Insertion ordinary =
                SlashCommandRules.insertIfCurrent(replyDraft, selected, state);
        assertEquals("/echo@echo_bot reply-context", ordinary.getText());
        assertEquals("reply-context", replyDraft);
        for (int i = 0; i < 5; i++) {
            var ineligible = new SlashCommandRules.Eligibility(i == 0, i == 1, i == 2, i == 3, i == 4);
            assertNull(SlashCommandRules.insertIfCurrent(before, selected, state, ineligible));
        }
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
