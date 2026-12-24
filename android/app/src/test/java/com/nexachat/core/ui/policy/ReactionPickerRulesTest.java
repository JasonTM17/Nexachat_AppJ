package com.nexachat.core.ui.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import org.junit.Test;
import com.nexachat.core.ui.support.ReactionExtraCatalog;
import com.nexachat.core.ui.support.ReactionSet;
/** Pins the pure policy and layout math behind {@link ReactionPicker}'s base tray and more layer. */
public final class ReactionPickerRulesTest {

    @Test public void primaryReactionsStayFirstAndUnchanged() {
        String[] expected = {"👍", "❤️", "😂", "😮", "😢", "🙏"};
        assertEquals(expected.length, ReactionSet.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], ReactionSet.emoji(i));
            assertEquals(i, ReactionSet.indexOf(expected[i]));
            assertTrue(ReactionPickerRules.isOffered(expected[i]));
            assertFalse("primary reactions are not duplicated in the extra catalog",
                    ReactionExtraCatalog.contains(expected[i]));
        }
        assertEquals(R.string.reaction_like, ReactionSet.label(0));
        assertEquals(R.string.reaction_love, ReactionSet.label(1));
        assertEquals(R.string.reaction_laugh, ReactionSet.label(2));
        assertEquals(R.string.reaction_surprised, ReactionSet.label(3));
        assertEquals(R.string.reaction_sad, ReactionSet.label(4));
        assertEquals(R.string.reaction_thanks, ReactionSet.label(5));
    }

    @Test public void extraCatalogEmojisAreOfferedByThePicker() {
        for (String emoji : ReactionExtraCatalog.all()) {
            assertTrue(emoji, ReactionPickerRules.isOffered(emoji));
            assertFalse("extras are first-class choices, not undo-only tiles",
                    ReactionPickerRules.isRemovalOnly(emoji, true));
            assertFalse(ReactionPickerRules.isRemovalOnly(emoji, false));
        }
    }

    @Test public void unknownEmojisAreNotOfferedAndOnlyRemovableWhenOwned() {
        assertFalse(ReactionPickerRules.isOffered(null));
        assertFalse(ReactionPickerRules.isOffered(""));
        assertFalse(ReactionPickerRules.isOffered("🦖"));
        assertTrue(ReactionPickerRules.isRemovalOnly("🦖", true));
        assertFalse(ReactionPickerRules.isRemovalOnly("🦖", false));
        assertFalse(ReactionPickerRules.isRemovalOnly(null, true));
        assertFalse(ReactionPickerRules.isRemovalOnly("👍", true));
    }

    @Test public void baseTrayCountsPrimaryUndoAndMoreTiles() {
        assertEquals("⋯", ReactionPickerRules.MORE_GLYPH);
        assertEquals("six primary reactions plus the trailing more tile",
                7, ReactionPickerRules.baseTileCount(false));
        assertEquals("undo-only tile sits before the primary six, more stays last",
                8, ReactionPickerRules.baseTileCount(true));
    }

    @Test public void baseTrayWidthFitsTilesAndClampsToTheVisibleFrame() {
        assertEquals(344, ReactionPickerRules.basePanelWidthPx(48, 4, 7, 344));
        assertEquals(304, ReactionPickerRules.basePanelWidthPx(48, 4, 7, 304));
        assertEquals(344, ReactionPickerRules.basePanelWidthPx(48, 4, 8, 344));
        assertEquals(392, ReactionPickerRules.basePanelWidthPx(48, 4, 8, 392));
        assertEquals("wide screens keep the intrinsic tray width",
                344, ReactionPickerRules.basePanelWidthPx(48, 4, 7, 800));
        assertEquals(0, ReactionPickerRules.basePanelWidthPx(48, 4, 7, 0));
    }

    @Test public void expandedGridKeeps48dpColumnsWithinTheSameWidthConstraint() {
        assertEquals(6, ReactionPickerRules.moreColumnCount(336, 48));
        assertEquals(6, ReactionPickerRules.moreColumnCount(288, 48));
        assertEquals(5, ReactionPickerRules.moreColumnCount(280, 48));
        assertEquals(4, ReactionPickerRules.moreColumnCount(216, 48));
        assertEquals(1, ReactionPickerRules.moreColumnCount(20, 48));
        assertEquals(1, ReactionPickerRules.moreColumnCount(300, 0));
        int gap = 8;
        int padding = 4;
        int target = 48;
        int maxWidth = 360 - 2 * gap;
        int columns = ReactionPickerRules.moreColumnCount(maxWidth - 2 * padding, target);
        int width = ReactionPickerRules.morePanelWidthPx(columns, target, padding);
        assertEquals(6, columns);
        assertEquals(296, width);
        assertTrue("expanded panel stays inside the frame margins", width <= maxWidth);
        assertEquals("grid cells fill whole 48dp columns", width - 2 * padding, columns * target);
        int narrowColumns = ReactionPickerRules.moreColumnCount(224 - 2 * padding, target);
        int narrowWidth = ReactionPickerRules.morePanelWidthPx(narrowColumns, target, padding);
        assertEquals(4, narrowColumns);
        assertTrue(narrowWidth <= 224);
    }

    @Test public void expandedGridScrollsOnlyWhenRowsExceedTheVisibleFrame() {
        assertEquals(14, ReactionPickerRules.moreRowCount(82, 6));
        assertEquals(11, ReactionPickerRules.moreRowCount(61, 6));
        assertEquals(1, ReactionPickerRules.moreRowCount(1, 6));
        assertEquals(0, ReactionPickerRules.moreRowCount(0, 6));
        assertEquals(0, ReactionPickerRules.moreRowCount(0, 0));
        // Natural height for 14 rows: 14 * 48 + 4 = 676; a short frame caps it.
        assertEquals(300, ReactionPickerRules.moreListHeightPx(14, 48, 4, 300));
        // A short catalog keeps its natural height instead of padding out to the cap.
        assertEquals(148, ReactionPickerRules.moreListHeightPx(3, 48, 4, 300));
        // A tiny frame still shows one full row plus bottom padding so a tile stays reachable.
        assertEquals(52, ReactionPickerRules.moreListHeightPx(14, 48, 4, 10));
    }
}
