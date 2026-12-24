package com.nexachat.feature.chat.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import com.nexachat.feature.chat.model.EmojiShortcutExpander;
/** Pure JVM rules for Zalo-style emoji text shortcuts in the chat composer. */
public final class EmojiShortcutsTest {

    @Test
    public void ownerReportedShortcutsMapToExpectedEmoji() {
        assertEquals("😂", EmojiShortcuts.emojiFor(":))"));
        assertEquals("😭", EmojiShortcuts.emojiFor(":(("));
        assertEquals("😊", EmojiShortcuts.emojiFor(":)"));
        assertEquals("😊", EmojiShortcuts.emojiFor("=)"));
        assertEquals("😄", EmojiShortcuts.emojiFor(":D"));
        assertEquals("😄", EmojiShortcuts.emojiFor(":d"));
        assertEquals("😆", EmojiShortcuts.emojiFor(":>"));
        assertEquals("😉", EmojiShortcuts.emojiFor(";)"));
        assertEquals("😢", EmojiShortcuts.emojiFor(":("));
        assertEquals("😛", EmojiShortcuts.emojiFor(":P"));
        assertEquals("😛", EmojiShortcuts.emojiFor(":p"));
        assertEquals("😮", EmojiShortcuts.emojiFor(":o"));
        assertEquals("😮", EmojiShortcuts.emojiFor(":O"));
        assertEquals("❤️", EmojiShortcuts.emojiFor("<3"));
        assertEquals("😗", EmojiShortcuts.emojiFor(":3"));
        assertEquals("😕", EmojiShortcuts.emojiFor(":/"));
    }

    @Test
    public void catalogEntriesAreUniqueNonEmptyAndFromTheSupportedAlphabet() {
        List<EmojiShortcuts.Entry> entries = EmojiShortcuts.all();
        assertTrue(entries.size() >= 16);
        Set<String> folded = new HashSet<>();
        for (EmojiShortcuts.Entry entry : entries) {
            assertFalse(entry.getShortcut().isEmpty());
            assertFalse(entry.getEmoji().isEmpty());
            assertTrue("shortcuts stay short ASCII tokens: " + entry.getShortcut(),
                    entry.getShortcut().length() <= 3);
            String key = entry.getShortcut().toLowerCase(java.util.Locale.ROOT);
            assertTrue("duplicate shortcut " + entry.getShortcut(), folded.add(key));
            assertEquals(entry.getEmoji(), EmojiShortcuts.emojiFor(entry.getShortcut()));
        }
        assertNull(EmojiShortcuts.emojiFor(null));
        assertNull(EmojiShortcuts.emojiFor(""));
        assertNull(EmojiShortcuts.emojiFor(":) "));
        assertNull(EmojiShortcuts.emojiFor(":q"));
    }

    @Test
    public void longestShortcutWinsOverItsPrefix() {
        EmojiShortcuts.Token laugh = EmojiShortcuts.matchAt(":))", 0);
        assertNotNull(laugh);
        assertEquals(":))", laugh.getShortcut());
        assertEquals("😂", laugh.getEmoji());
        assertEquals(3, laugh.getEnd());

        EmojiShortcuts.Token cry = EmojiShortcuts.matchAt(":((", 0);
        assertNotNull(cry);
        assertEquals(":((", cry.getShortcut());
        assertEquals("😭", cry.getEmoji());
        assertEquals(3, cry.getEnd());

        EmojiShortcuts.Token single = EmojiShortcuts.matchAt(":)", 0);
        assertNotNull(single);
        assertEquals(":)", single.getShortcut());
        assertEquals(2, single.getEnd());

        EmojiShortcuts.Token ending = EmojiShortcuts.matchEndingAt("hi :))", 6);
        assertNotNull(ending);
        assertEquals(":))", ending.getShortcut());
        assertEquals(3, ending.getStart());
        assertEquals(6, ending.getEnd());

        EmojiShortcuts.Token endingCry = EmojiShortcuts.matchEndingAt("hi :((", 6);
        assertNotNull(endingCry);
        assertEquals(":((", endingCry.getShortcut());
        assertEquals("😭", endingCry.getEmoji());

        EmojiShortcuts.Token cryTear = EmojiShortcuts.matchEndingAt("hi :'(", 6);
        assertNotNull(cryTear);
        assertEquals("😭", cryTear.getEmoji());
    }

    @Test
    public void letterVariantsMatchCaseInsensitively() {
        EmojiShortcuts.Token grinLower = EmojiShortcuts.matchAt(":d", 0);
        EmojiShortcuts.Token grinUpper = EmojiShortcuts.matchAt(":D", 0);
        assertNotNull(grinLower);
        assertNotNull(grinUpper);
        assertEquals("😄", grinLower.getEmoji());
        assertEquals("😄", grinUpper.getEmoji());
        assertEquals("😛", EmojiShortcuts.matchAt(":P", 0).getEmoji());
        assertEquals("😛", EmojiShortcuts.matchAt(":p", 0).getEmoji());
        assertEquals("😮", EmojiShortcuts.matchAt(":o", 0).getEmoji());
        assertEquals("😮", EmojiShortcuts.matchAt(":O", 0).getEmoji());
        assertEquals("😄", EmojiShortcuts.emojiFor(":d"));
        assertEquals("😮", EmojiShortcuts.emojiFor(":O"));
    }

    @Test
    public void startBoundaryIsTextStartOrWhitespace() {
        assertNotNull(EmojiShortcuts.matchAt(":)", 0));
        assertNotNull(EmojiShortcuts.matchAt("hi :)", 3));
        assertNotNull(EmojiShortcuts.matchAt("hi\n:)", 3));
        assertNotNull(EmojiShortcuts.matchAt("hi\t:)", 3));
        assertNotNull("non-breaking space counts as whitespace", EmojiShortcuts.matchAt("hi\u00A0:)", 3));
        assertNotNull(EmojiShortcuts.matchAt("  <3", 2));

        assertNull("glued to a word is not a shortcut", EmojiShortcuts.matchAt("word:)", 4));
        assertNull(EmojiShortcuts.matchAt("abc:D", 3));
        assertNull(EmojiShortcuts.matchAt("(:D", 1));
        assertNull(EmojiShortcuts.matchAt("a<3", 1));
    }

    @Test
    public void endBoundaryIsEndOfTextWhitespaceOrPunctuation() {
        assertNotNull(EmojiShortcuts.matchAt(":)", 0));
        assertNotNull(EmojiShortcuts.matchAt(":) ", 0));
        assertNotNull(EmojiShortcuts.matchAt(":)!", 0));
        assertNotNull(EmojiShortcuts.matchAt(":).", 0));
        assertNotNull(EmojiShortcuts.matchAt(":),ok", 0));
        assertNotNull(EmojiShortcuts.matchAt(":)…", 0));
        assertNotNull(EmojiShortcuts.matchAt("<3!", 0));

        assertNull("shortcut glued to a following word is rejected", EmojiShortcuts.matchAt(":)x", 0));
        assertNull(EmojiShortcuts.matchAt(":D2", 0));
        assertNull(EmojiShortcuts.matchAt(":)é", 0));
        assertNull("a longer prefix failing its boundary must not fall back to :)*",
                EmojiShortcuts.matchAt(":))x", 0));
        assertNull(EmojiShortcuts.matchAt(":((x", 0));
    }

    @Test
    public void neverMatchesInsideUrlsTimesOrEmails() {
        String[] protectedTexts = {
                "http://example.com",
                "https://example.com/a:b",
                "https://example.com/:)",
                "http://10.0.0.1:8080/path",
                "10:30",
                "10:30:45",
                "10:3",
                "12:30pm",
                "a:b@gmail.com",
                "mailto:user@example.com",
                "user:name@example.com",
                "word:)",
                "foo:))bar",
                "x<3y",
                "1<3",
                "ratio:3"
        };
        for (String text : protectedTexts) {
            assertTrue("must not match inside: " + text, EmojiShortcutExpander.findAll(text).isEmpty());
            assertEquals("expandAll must leave untouched: " + text, text,
                    EmojiShortcutExpander.expandAll(text));
        }
        assertNotNull("standalone shortcut after a URL still matches",
                EmojiShortcuts.matchAt("https://example.com :)", 20));
    }

    @Test
    public void findAllReadsBoundarySafeMatchesLeftToRight() {
        String text = "a :) b :)) c <3 d :D e";
        List<EmojiShortcutExpander.Replacement> replacements = EmojiShortcutExpander.findAll(text);
        assertEquals(4, replacements.size());
        assertEquals(":)", replacements.get(0).getShortcut());
        assertEquals(":))", replacements.get(1).getShortcut());
        assertEquals("<3", replacements.get(2).getShortcut());
        assertEquals(":D", replacements.get(3).getShortcut());
        for (EmojiShortcutExpander.Replacement replacement : replacements) {
            assertEquals(replacement.getShortcut(),
                    text.substring(replacement.getStart(), replacement.getEnd()));
        }
        assertTrue(EmojiShortcutExpander.hasShortcut(text));
        assertFalse(EmojiShortcutExpander.hasShortcut("no emoticons here"));
        assertFalse(EmojiShortcutExpander.hasShortcut("http://example.com 10:30"));
    }

    @Test
    public void expandAllConvertsOnlyBoundarySafeShortcuts() {
        assertEquals("hi 😊 😂 😭 ❤️ 😄 10:30 http://x.y word:)",
                EmojiShortcutExpander.expandAll("hi :) :)) :(( <3 :D 10:30 http://x.y word:)"));
        assertEquals("😉 😢 😛 😮 😗 😕 😮",
                EmojiShortcutExpander.expandAll(";) :( :P :o :3 :/ :O"));
        assertEquals("plain text stays", EmojiShortcutExpander.expandAll("plain text stays"));
        assertEquals("", EmojiShortcutExpander.expandAll(null));
        assertEquals("", EmojiShortcutExpander.expandAll(""));
    }

    @Test
    public void replaceEndingAtConvertsChipTapAndPreservesCaret() {
        EmojiShortcutExpander.Edit edit = EmojiShortcutExpander.replaceEndingAt("hello :)", 8, 10_000);
        assertNotNull(edit);
        assertEquals("hello 😊", edit.getText());
        assertEquals(6, edit.getReplacedStart());
        assertEquals(8, edit.getReplacedEnd());
        assertEquals(8, edit.getCaret());
        assertEquals(":)", edit.getShortcut());
        assertEquals("😊", edit.getEmoji());

        EmojiShortcutExpander.Edit middle = EmojiShortcutExpander.replaceEndingAt("hi :) there", 5, 10_000);
        assertNotNull(middle);
        assertEquals("hi 😊 there", middle.getText());
        assertEquals(5, middle.getCaret());

        EmojiShortcutExpander.Edit longest = EmojiShortcutExpander.replaceEndingAt(":))", 3, 0);
        assertNotNull(longest);
        assertEquals("😂", longest.getText());
        assertEquals(2, longest.getCaret());

        assertNull("caret not at the end of a shortcut", EmojiShortcutExpander.replaceEndingAt("hello :)", 7, 10_000));
        assertNull("glued words never convert", EmojiShortcutExpander.replaceEndingAt("word:)", 6, 10_000));
        assertNull(EmojiShortcutExpander.replaceEndingAt("hello", 5, 10_000));
    }

    @Test
    public void replaceRespectsMaxLengthWithoutSplittingSurrogates() {
        assertNull("shortcut of equal length would exceed a tighter filter",
                EmojiShortcutExpander.replaceEndingAt("a :)", 4, 3));
        EmojiShortcutExpander.Edit shrinking = EmojiShortcutExpander.replaceEndingAt("a :))", 5, 4);
        assertNotNull("three-unit shortcut shrinking to an emoji still fits", shrinking);
        assertEquals("a 😂", shrinking.getText());
        assertEquals(4, shrinking.getCaret());

        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("a :) ", 4, 0, 1, 3));
        EmojiShortcutExpander.Edit shrinkingSpace = EmojiShortcutExpander.expandAfterSpaceTyped(":)) ", 3, 0, 1, 3);
        assertNotNull(shrinkingSpace);
        assertEquals("😂 ", shrinkingSpace.getText());
        assertNull("result with trailing space is five units, over the limit",
                EmojiShortcutExpander.expandAfterSpaceTyped("a :)) ", 5, 0, 1, 4));

        assertEquals("😀 :)".length(), 5);
        EmojiShortcutExpander.Edit emoji = EmojiShortcutExpander.replaceEndingAt("😀 :)", 5, 10_000);
        assertNotNull(emoji);
        assertEquals("😀 😊", emoji.getText());
        assertEquals(3, emoji.getReplacedStart());
        assertEquals(5, emoji.getReplacedEnd());
        assertEquals(5, emoji.getCaret());
        assertTrue(EmojiShortcutExpander.isCodePointBoundary("😀", 0));
        assertFalse(EmojiShortcutExpander.isCodePointBoundary("😀", 1));
        assertTrue(EmojiShortcutExpander.isCodePointBoundary("😀", 2));
        assertNull("an emoji glued before the shortcut is not a start boundary",
                EmojiShortcutExpander.replaceEndingAt("😀:)", 4, 10_000));
    }

    @Test
    public void spaceTypedAfterShortcutAutoExpandsAndKeepsCaretAfterSpace() {
        EmojiShortcutExpander.Edit smile = EmojiShortcutExpander.expandAfterSpaceTyped("hello :) ", 8, 0, 1, 10_000);
        assertNotNull(smile);
        assertEquals("hello 😊 ", smile.getText());
        assertEquals(6, smile.getReplacedStart());
        assertEquals(8, smile.getReplacedEnd());
        assertEquals(9, smile.getCaret());

        EmojiShortcutExpander.Edit laugh = EmojiShortcutExpander.expandAfterSpaceTyped(":)) ", 3, 0, 1, 10_000);
        assertNotNull(laugh);
        assertEquals("😂 ", laugh.getText());
        assertEquals(3, laugh.getCaret());

        EmojiShortcutExpander.Edit cry = EmojiShortcutExpander.expandAfterSpaceTyped(":(( ", 3, 0, 1, 10_000);
        assertNotNull(cry);
        assertEquals("😭 ", cry.getText());
        assertEquals(3, cry.getCaret());

        EmojiShortcutExpander.Edit grin = EmojiShortcutExpander.expandAfterSpaceTyped(":D ", 2, 0, 1, 10_000);
        assertNotNull(grin);
        assertEquals("😄 ", grin.getText());
        assertEquals(3, grin.getCaret());

        EmojiShortcutExpander.Edit heart = EmojiShortcutExpander.expandAfterSpaceTyped("yay <3 ", 6, 0, 1, 10_000);
        assertNotNull(heart);
        assertEquals("yay ❤️ ", heart.getText());
        assertEquals(7, heart.getCaret());

        assertNull("not a space", EmojiShortcutExpander.expandAfterSpaceTyped("hello :)x", 8, 0, 1, 10_000));
        assertNull("delimiter is only a single typed space", EmojiShortcutExpander.expandAfterSpaceTyped("hello :) ", 6, 0, 3, 10_000));
        assertNull("replacements (before != 0) are not delimiter typing",
                EmojiShortcutExpander.expandAfterSpaceTyped("hello :) ", 6, 2, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("hello :)", 8, 0, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("hello ", 5, 0, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("word:) ", 6, 0, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("10:3 ", 4, 0, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("https://a.b/:) ", 14, 0, 1, 10_000));
        assertNull("second consecutive space has no shortcut before it",
                EmojiShortcutExpander.expandAfterSpaceTyped("hi :)  ", 6, 0, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped(null, 0, 0, 1, 10_000));
        assertNull(EmojiShortcutExpander.expandAfterSpaceTyped("hi :) ", -1, 0, 1, 10_000));

        assertNotNull(EmojiShortcutExpander.findEndingAt("hi :))", 6));
        assertNull(EmojiShortcutExpander.findEndingAt(null, 0));
    }
}
