package com.nexachat.feature.chat.sticker.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
/**
 * Pins the curated unicode emoji catalog: a useful breadth of common emojis,
 * every entry a single-display glyph (one base code point plus an optional
 * U+FE0F selector), no duplicates, and column counts that keep 48dp targets.
 */
public final class EmojiCatalogTest {

    private static final int MIN_EXPECTED = 120;
    private static final int MAX_EXPECTED = 160;

    @Test
    public void catalogHasCuratedCommonEmojisWithinTheExpectedRange() {
        List<String> all = EmojiCatalog.all();
        assertTrue("expected at least " + MIN_EXPECTED + " emojis, got " + all.size(),
                all.size() >= MIN_EXPECTED);
        assertTrue("expected at most " + MAX_EXPECTED + " emojis, got " + all.size(),
                all.size() <= MAX_EXPECTED);
        assertEquals(156, all.size());
    }

    @Test
    public void everyEmojiIsANonEmptySingleDisplayGlyph() {
        for (String emoji : EmojiCatalog.all()) {
            assertTrue("emoji must not be null or empty", emoji != null && !emoji.isEmpty());
            assertFalse("emoji must not contain whitespace", emoji.chars().anyMatch(Character::isWhitespace));
            int count = emoji.codePointCount(0, emoji.length());
            assertTrue("unexpected code point count for " + emoji + ": " + count,
                    count == 1 || count == 2);
            int first = emoji.codePointAt(0);
            assertTrue("not an emoji base code point: " + emoji,
                    isEmojiBase(first));
            if (count == 2) {
                assertEquals("only a trailing U+FE0F selector may follow the base",
                        0xFE0F, emoji.codePointAt(Character.charCount(first)));
            }
        }
    }

    @Test
    public void catalogHasNoDuplicates() {
        List<String> all = EmojiCatalog.all();
        Set<String> unique = new HashSet<>(all);
        assertEquals("duplicate emoji in catalog", all.size(), unique.size());
    }

    @Test
    public void variantSelectorEmojisAreIncluded() {
        List<String> all = EmojiCatalog.all();
        assertTrue("❤️ with U+FE0F must be available", all.contains("❤️"));
        assertTrue("✌️ with U+FE0F must be available", all.contains("✌️"));
        assertTrue("☀️ with U+FE0F must be available", all.contains("☀️"));
        String heart = "❤️";
        assertEquals(2, heart.length());
        assertEquals(0xFE0F, heart.charAt(1));
    }

    @Test
    public void tabGlyphIsTheFirstSmiley() {
        assertEquals("😀", EmojiCatalog.tabGlyph());
        assertEquals(EmojiCatalog.tabGlyph(), EmojiCatalog.all().get(0));
    }

    @Test
    public void spanCountStaysBetweenFourAndSixColumns() {
        assertEquals(4, EmojiCatalog.spanCountForWidthDp(0));
        assertEquals(4, EmojiCatalog.spanCountForWidthDp(-10));
        assertEquals(4, EmojiCatalog.spanCountForWidthDp(200));
        assertEquals(4, EmojiCatalog.spanCountForWidthDp(240));
        assertEquals(5, EmojiCatalog.spanCountForWidthDp(280));
        assertEquals(5, EmojiCatalog.spanCountForWidthDp(320));
        assertEquals(6, EmojiCatalog.spanCountForWidthDp(360));
        assertEquals(6, EmojiCatalog.spanCountForWidthDp(412));
        assertEquals(6, EmojiCatalog.spanCountForWidthDp(800));
    }

    private static boolean isEmojiBase(int codePoint) {
        return (codePoint >= 0x1F000 && codePoint <= 0x1FAFF)
                || (codePoint >= 0x2600 && codePoint <= 0x27BF)
                || (codePoint >= 0x2B00 && codePoint <= 0x2BFF);
    }
}
