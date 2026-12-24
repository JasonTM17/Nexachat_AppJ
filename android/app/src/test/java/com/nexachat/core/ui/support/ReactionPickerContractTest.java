package com.nexachat.core.ui.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import com.nexachat.core.ui.policy.ReactionPickerRules;
/**
 * Contract checks for the expanded reaction picker. The app has no Robolectric dependency, so the
 * popup wiring, accessibility labels and string resources are pinned with source-level assertions
 * plus the pure rules covered by {@link ReactionPickerRulesTest}.
 */
public final class ReactionPickerContractTest {

    @Test public void baseTrayPinsTheTrailingMoreTileOutsideTheScrollingRow() throws Exception {
        String source = readSource("core/ui/support/ReactionPicker.java");
        assertTrue(source.contains("ReactionPickerRules.MORE_GLYPH"));
        assertTrue(source.contains("R.string.reaction_more"));
        assertTrue(source.contains("ReactionPickerRules.baseTileCount"));
        assertTrue(source.contains("tray.addView(moreButton, moreParams)"));
        assertTrue("the base tray stays horizontally scrollable for narrow screens",
                source.contains("strip = new HorizontalScrollView(context)"));
        int moreAdd = source.indexOf("tray.addView(moreButton, moreParams)");
        int stripAdd = source.indexOf("tray.addView(strip");
        assertTrue("more tile is added after the scrolling strip", stripAdd > 0 && moreAdd > stripAdd);
        assertTrue("more tile opens the expanded layer without closing the base tray",
                source.contains("moreButton.setOnClickListener(ignored -> openMore(anchor))"));
    }

    @Test public void expandedLayerShowsEveryExtraInAGridAndPicksThroughOnPick() throws Exception {
        String source = readSource("core/ui/support/ReactionPicker.java");
        assertTrue(source.contains("ReactionExtraCatalog.all()"));
        assertTrue(source.contains("new GridLayout(context)"));
        assertTrue(source.contains("grid.setColumnCount(columns)"));
        assertTrue(source.contains("new ScrollView(context)"));
        assertTrue(source.contains("ReactionPickerRules.moreColumnCount"));
        assertTrue(source.contains("ReactionPickerRules.moreRowCount"));
        assertTrue(source.contains("ReactionPickerRules.moreListHeightPx"));
        String tile = between(source, "private TextView buildExtraTile", "private boolean handleMoreKey");
        assertTrue("extra tile invokes the same onPick callback", tile.contains("onPick.accept(emoji)"));
        assertTrue("picking an extra dismisses both layers before calling back",
                tile.indexOf("dismiss();") >= 0 && tile.indexOf("dismiss();") < tile.indexOf("onPick.accept(emoji)"));
        assertTrue("extra tiles keep 48dp targets",
                source.contains("params.width = target") && source.contains("params.height = target"));
        assertTrue("expanded grid uses the theme surface drawable",
                source.contains("R.drawable.bg_feed_reaction_more"));
    }

    @Test public void expandedLayerDismissesBeforeTheBasePicker() throws Exception {
        String source = readSource("core/ui/support/ReactionPicker.java");
        String expanded = between(source, "private void openMore(View anchor)", "private TextView buildExtraTile");
        assertTrue("expanded layer is its own focusable popup above the tray",
                expanded.contains("new PopupWindow(panel, width, totalHeight, true)"));
        assertTrue("outside touches dismiss the expanded layer first",
                expanded.contains("expanded.setOutsideTouchable(true)"));
        assertTrue("expanded layer wires key handling", expanded.contains("handleMoreKey(code, event)"));
        String keys = between(source, "private boolean handleMoreKey", "public void onViewAttachedToWindow");
        assertTrue("escape dismisses the expanded layer first", keys.contains("KeyEvent.KEYCODE_ESCAPE"));
        assertTrue("back dismisses the expanded layer first", keys.contains("KeyEvent.KEYCODE_BACK"));
        assertTrue("dismissing the expanded layer closes only itself", keys.contains("closeMore()"));
        String close = between(source, "private void closeMore()", "public void onViewAttachedToWindow");
        assertTrue(close.contains("open.dismiss()"));
        assertTrue("dismissing the expanded layer returns focus to the more tile",
                expanded.contains("moreTile.requestFocus()"));
        String dismiss = between(source, "private void dismissMore()", "private void releaseParent()");
        assertTrue("dismissing the base tray closes the expanded layer too", dismiss.contains("open.dismiss()"));
        assertTrue("recycling the base popup closes the expanded layer", source.contains("dismissMore();"));
    }

    @Test public void expandedLayerIsAccessibleAndThemeAware() throws Exception {
        String source = readSource("core/ui/support/ReactionPicker.java");
        assertTrue("more tile has a localized accessible name",
                source.contains("moreButton.setContentDescription(context.getString(R.string.reaction_more))"));
        assertTrue("expanded layer exposes a pane title",
                source.contains("ViewCompat.setAccessibilityPaneTitle(panel, titleText)"));
        assertTrue("heading text uses the title style",
                source.contains("TextViewCompat.setTextAppearance(title, R.style.TextAppearance_NexaChat_TitleMedium)"));
        String tile = between(source, "private TextView buildExtraTile", "private boolean handleMoreKey");
        assertTrue("extra emoji glyph is the content description", tile.contains("tile.setContentDescription("));
        assertTrue("a selected extra announces removal", tile.contains("R.string.feed_remove_reaction"));
        assertTrue("selected extra shows its mine state", tile.contains("tile.setSelected(selected)"));
        assertTrue("emoji glyphs are sized like icons so 200% text stays inside 48dp targets",
                source.contains("TILE_GLYPH_RATIO"));
        assertFalse("expanded layer must not bake hardcoded light/dark colors",
                source.contains("Color.WHITE") || source.contains("Color.BLACK"));
    }

    @Test public void pickerTilesDeriveSelectedAndRemovalCopyFromTheMinePredicate() throws Exception {
        String source = readSource("core/ui/support/ReactionPicker.java");
        String base = between(source, "private boolean open(View anchor)", "private void openMore");
        assertTrue("base tray tiles select from the mine predicate",
                base.contains("tile.setSelected(mine.test(emoji));"));
        assertTrue("selected base tiles announce the remove action",
                base.contains("tile.isSelected()")
                        && base.contains("R.string.feed_remove_reaction"));
        String extra = between(source, "private TextView buildExtraTile", "private boolean handleMoreKey");
        assertTrue(extra.contains("boolean selected = mine.test(emoji);"));
        assertTrue(extra.contains("tile.setSelected(selected);"));
        assertTrue(extra.contains("R.string.feed_remove_reaction, emoji) : emoji"));
    }

    @Test public void moreTileStringsExistInBothLocales() throws Exception {
        String en = read("src/main/res/values/strings_reactions.xml");
        String vi = read("src/main/res/values-vi/strings_reactions.xml");
        assertTrue(en.contains("<string name=\"reaction_more\">More reactions</string>"));
        assertTrue(vi.contains("<string name=\"reaction_more\">Thêm cảm xúc</string>"));
        String drawable = read("src/main/res/drawable/bg_feed_reaction_more.xml");
        assertTrue(drawable.contains("?attr/colorSurfaceContainerHigh"));
        assertTrue(drawable.contains("?attr/colorOutlineVariant"));
    }

    @Test public void feedPolicyRoutesExtraAndUnknownReactionsCorrectly() throws Exception {
        String feed = readSource("feature/feed/model/FeedRules.java");
        assertTrue(feed.contains("public static boolean isReactionSupported("));
        assertTrue(feed.contains("ReactionExtraCatalog.contains(emoji)"));
        String removal = between(feed, "static String removalOnlyEmoji", "static boolean canToggleReaction");
        assertTrue(removal.contains("!isReactionSupported(reaction.emoji())"));
        String toggle = between(feed, "static boolean canToggleReaction", "public static boolean hasReaction");
        assertTrue(toggle.contains("isReactionSupported(emoji) || hasReaction(reactions, emoji)"));
        assertEquals(true, ReactionPickerRules.isOffered("✨"));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("missing marker: " + start, from >= 0);
        assertTrue("missing marker: " + end, to > from);
        return source.substring(from, to);
    }

    private static String readSource(String relativePath) throws Exception {
        return read("src/main/java/com/nexachat/" + relativePath);
    }

    private static String read(String relativePath) throws Exception {
        for (String candidate : new String[]{"", "app/", "android/app/", "../app/"}) {
            File file = new File(candidate + relativePath);
            if (file.isFile()) {
                return new String(Files.readAllBytes(Path.of(file.getPath())), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
