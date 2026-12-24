package com.nexachat.core.ui.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
/** Pins the curated extra reaction catalog behind the picker's trailing more tile. */
public final class ReactionExtraCatalogTest {

    private static final int MIN_EXPECTED = 40;

    @Test public void catalogHasCuratedReactionsIncludingTheReportedEmojis() {
        List<String> all = ReactionExtraCatalog.all();
        assertTrue("expected at least " + MIN_EXPECTED + " extra reactions, got " + all.size(),
                all.size() >= MIN_EXPECTED);
        assertEquals(all.size(), ReactionExtraCatalog.size());
        assertTrue("sparkles must be offered", all.contains("✨"));
        assertTrue("trophy must be offered", all.contains("🏆"));
        assertTrue("orange heart must be offered", all.contains("🧡"));
        assertTrue(ReactionExtraCatalog.contains("✨"));
        assertTrue(ReactionExtraCatalog.contains("🏆"));
        assertTrue(ReactionExtraCatalog.contains("🧡"));
    }

    @Test public void extraCatalogNeverRepeatsAPrimaryReaction() {
        for (int i = 0; i < ReactionSet.size(); i++) {
            String primary = ReactionSet.emoji(i);
            assertFalse("primary reaction leaked into extras: " + primary,
                    ReactionExtraCatalog.contains(primary));
        }
        assertFalse(ReactionExtraCatalog.contains(null));
        assertFalse(ReactionExtraCatalog.contains(""));
        assertFalse(ReactionExtraCatalog.contains("🦖"));
    }

    @Test public void everyExtraReactionIsANonEmptySingleDisplayGlyph() {
        for (String emoji : ReactionExtraCatalog.all()) {
            assertTrue("emoji must not be null or empty", emoji != null && !emoji.isEmpty());
            assertFalse("emoji must not contain whitespace",
                    emoji.chars().anyMatch(Character::isWhitespace));
            int count = emoji.codePointCount(0, emoji.length());
            assertTrue("unexpected code point count for " + emoji + ": " + count,
                    count == 1 || count == 2);
            int first = emoji.codePointAt(0);
            assertTrue("not an emoji base code point: " + emoji, isEmojiBase(first));
            if (count == 2) {
                assertEquals("only a trailing U+FE0F selector may follow the base",
                        0xFE0F, emoji.codePointAt(Character.charCount(first)));
            }
        }
    }

    @Test public void catalogHasNoDuplicatesAndIsImmutable() {
        List<String> all = ReactionExtraCatalog.all();
        Set<String> unique = new HashSet<>(all);
        assertEquals("duplicate emoji in extra catalog", all.size(), unique.size());
        try {
            all.add("🦖");
            throw new AssertionError("expected an immutable list");
        } catch (UnsupportedOperationException expected) {
            assertEquals(all.size(), ReactionExtraCatalog.size());
        }
    }

    private static boolean isEmojiBase(int codePoint) {
        return (codePoint >= 0x1F000 && codePoint <= 0x1FAFF)
                || (codePoint >= 0x2600 && codePoint <= 0x27BF)
                || (codePoint >= 0x2B00 && codePoint <= 0x2BFF);
    }
}
