package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Contract checks for the emoji tab in the chat picker. The app has no
 * Robolectric dependency, so the picker/composer wiring is pinned the same
 * way the other chat a11y/layout contracts are: layout XML attributes plus
 * source-level assertions on the callbacks and insertion path.
 */
public final class EmojiPickerContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void emojiCellKeepsTouchTargetAndScalesWithoutFixedHeight() throws Exception {
        Element cell = element(parse("layout/item_emoji.xml"), "emojiText");
        assertEquals("TextView", cell.getTagName());
        assertEquals("true", cell.getAttributeNS(ANDROID, "clickable"));
        assertEquals("true", cell.getAttributeNS(ANDROID, "focusable"));
        assertEquals("match_parent", cell.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", cell.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@dimen/min_touch_target", cell.getAttributeNS(ANDROID, "minWidth"));
        assertTrue("minHeight must keep the 48dp touch target",
                dp(cell.getAttributeNS(ANDROID, "minHeight")) >= 48);
        String textSize = cell.getAttributeNS(ANDROID, "textSize");
        assertTrue("emoji text must scale in sp, was " + textSize, textSize.endsWith("sp"));
        double sp = Double.parseDouble(textSize.substring(0, textSize.length() - 2));
        assertTrue("emoji text size should stay near 26-28sp, was " + sp, sp >= 26 && sp <= 28);
        assertFalse("layout must not hardcode emoji text", cell.hasAttributeNS(ANDROID, "text"));
    }

    @Test
    public void emojiTabMatchesPackStripMetricsAndHasAnIndicator() throws Exception {
        Document tab = parse("layout/item_emoji_tab.xml");
        Element root = tab.getDocumentElement();
        assertEquals("56dp", root.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("56dp", root.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("true", root.getAttributeNS(ANDROID, "clickable"));
        assertEquals("true", root.getAttributeNS(ANDROID, "focusable"));
        Element glyph = element(tab, "emojiTabGlyph");
        assertEquals("TextView", glyph.getTagName());
        assertTrue(glyph.getAttributeNS(ANDROID, "textSize").endsWith("sp"));
        assertFalse("tab glyph is set from the catalog, not hardcoded",
                glyph.hasAttributeNS(ANDROID, "text"));
        Element indicator = element(tab, "emojiTabIndicator");
        assertEquals("gone", indicator.getAttributeNS(ANDROID, "visibility"));
    }

    @Test
    public void pickerLayoutHostsEmojiAndStickerGrids() throws Exception {
        Document layout = parse("layout/view_sticker_picker.xml");
        Element strip = element(layout, "packStrip");
        assertEquals("androidx.recyclerview.widget.RecyclerView", strip.getTagName());
        Element emojiGrid = element(layout, "emojiGrid");
        assertEquals("androidx.recyclerview.widget.RecyclerView", emojiGrid.getTagName());
        assertEquals("@dimen/sticker_grid_height", emojiGrid.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("gone", emojiGrid.getAttributeNS(ANDROID, "visibility"));
        Element stickerGrid = element(layout, "stickerGrid");
        assertEquals("androidx.recyclerview.widget.RecyclerView", stickerGrid.getTagName());
        assertEquals("@dimen/sticker_grid_height", stickerGrid.getAttributeNS(ANDROID, "layout_height"));
    }

    @Test
    public void pickerDefaultsToEmojiTabAndKeepsStickerPath() throws Exception {
        String source = readSource("feature/chat/sticker/adapter/StickerPickerView.java");
        String setPacks = between(source, "public void setPacks", "public void setOnStickerSelectedListener");
        assertTrue("setPacks must open on the emoji tab", setPacks.contains("showEmojis();"));
        assertFalse("setPacks must not preselect a sticker pack", setPacks.contains("showPack("));
        assertTrue(source.contains("public void showEmojis()"));
        assertTrue(source.contains("R.layout.item_emoji_tab"));
        assertTrue(source.contains("R.string.emoji_tab_cd"));
        assertTrue(source.contains("R.id.emojiTabIndicator"));
        assertTrue("emoji tab sits at strip position 0", source.contains("position == 0 ? TAB_EMOJI : TAB_PACK"));
        assertTrue("strip count includes the leading emoji tab", source.contains("return items.size() + 1;"));
        assertTrue("pack clicks map past the emoji tab", source.contains("showPack(adapterPosition - 1)"));
        assertTrue("emoji tab selection keeps a visible selected state",
                source.contains("itemView.setSelected(emojiSelected)"));
        assertTrue(source.contains("new EmojiAdapter"));
        assertTrue(source.contains("EmojiCatalog.all()"));
        assertTrue(source.contains("emojiListener.onEmojiSelected(emoji)"));
        assertTrue(source.contains("R.id.emojiGrid"));
        assertTrue("sticker sends stay on the existing callback", source.contains("listener.onStickerSelected(sticker)"));
        assertTrue("sticker grid is shown for packs", source.contains("stickerGrid.setVisibility(View.VISIBLE)"));
        assertTrue("emoji grid hides for packs", source.contains("emojiGrid.setVisibility(View.GONE)"));
    }

    @Test
    public void emojiAdapterAnnouncesEmojiAndReportsClicks() throws Exception {
        String source = readSource("feature/chat/sticker/adapter/EmojiAdapter.java");
        assertTrue(source.contains("R.layout.item_emoji"));
        assertTrue(source.contains("text.setText(emoji)"));
        assertTrue(source.contains("R.string.emoji_cell_cd"));
        assertTrue(source.contains("text.setContentDescription"));
        assertTrue(source.contains("listener.onEmojiClick(emoji)"));
    }

    @Test
    public void composerInsertsEmojiAtCursorAndKeepsPanelOpen() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        assertTrue(source.contains("setOnEmojiSelectedListener"));
        assertTrue(source.contains("insertEmoji(emoji)"));
        assertTrue(source.contains("EmojiInsertion.insert("));
        assertTrue(source.contains("EmojiInsertion.DEFAULT_MAX_LENGTH"));
        assertTrue(source.contains("editable.replace(result.getReplacedStart(), result.getReplacedEnd(), emoji)"));
        assertTrue(source.contains("Selection.setSelection(editable"));
        assertTrue("sticker tap still sends shared content",
                source.contains("viewModel.sendSharedContent(sticker)"));
        String insertEmoji = between(source, "private void insertEmoji", "void hideStickerPanel()");
        assertFalse("emoji insertion must not close the panel", insertEmoji.contains("hideStickerPanel("));
        assertFalse("emoji insertion must not steal focus (focusing the input closes the panel)",
                insertEmoji.contains("requestFocus("));
    }

    @Test
    public void composerGuardsPanelAgainstLocksAndHiddenTools() throws Exception {
        String source = readSource("feature/chat/model/ChatComposer.java");
        String guard = between(source, "private boolean canOpenStickerPanel()", "private void showStickerPanel()");
        assertTrue(guard.contains("viewModel.isEditing()"));
        assertTrue(guard.contains("recordingOverlay.getVisibility() == View.VISIBLE"));
        assertTrue(guard.contains("state.isSendingPaused()"));
        assertTrue(guard.contains("getRoot().getVisibility() != View.VISIBLE"));
        String show = between(source, "private void showStickerPanel()", "private void insertEmoji");
        assertTrue("opening the panel always lands on emojis", show.contains("showEmojis()"));
        assertTrue(source.contains("if (binding.stickerPanel.getVisibility() == View.VISIBLE && !canOpenStickerPanel())"));
        assertTrue("tools hidden closes the panel", source.contains("if (!tools && binding.stickerPanel.getVisibility() == View.VISIBLE)"));
        assertTrue("recording start closes the panel", source.contains("recordingOverlay.addOnLayoutChangeListener"));
    }

    @Test
    public void emojiAndButtonStringsExistInBothLocales() throws Exception {
        String en = read("src/main/res/values/strings_stickers.xml");
        String vi = read("src/main/res/values-vi/strings_stickers.xml");
        assertTrue(en.contains("<string name=\"cd_sticker_button\">Emoji and stickers</string>"));
        assertTrue(vi.contains("<string name=\"cd_sticker_button\">Biểu cảm và nhãn dán</string>"));
        assertTrue(en.contains("<string name=\"emoji_tab_cd\">Emoji</string>"));
        assertTrue(vi.contains("<string name=\"emoji_tab_cd\">Biểu cảm</string>"));
        assertTrue(en.contains("<string name=\"emoji_cell_cd\">Emoji %1$s</string>"));
        assertTrue(vi.contains("<string name=\"emoji_cell_cd\">Biểu cảm %1$s</string>"));
        assertTrue(en.contains("<string name=\"sticker_panel_cd\">Emoji and stickers panel</string>"));
        assertTrue(vi.contains("<string name=\"sticker_panel_cd\">Bảng biểu cảm và nhãn dán</string>"));
    }

    @Test
    public void composerSmileyButtonPointsAtTheCombinedLabel() throws Exception {
        Element button = element(parse("layout/include_chat_composer_bar.xml"), "stickerButton");
        assertEquals("ImageButton", button.getTagName());
        assertEquals("@string/cd_sticker_button", button.getAttributeNS(ANDROID, "contentDescription"));
        assertEquals("@drawable/ic_sticker_24", button.getAttributeNS(ANDROID, "src"));
    }

    private static double dp(String value) {
        assertNotNull(value);
        assertTrue("expected dp value, was " + value, value.endsWith("dp"));
        return Double.parseDouble(value.substring(0, value.length() - 2));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("missing marker: " + start, from >= 0);
        assertTrue("missing marker: " + end, to > from);
        return source.substring(from, to);
    }

    private static Document parse(String relativeResPath) throws Exception {
        for (String candidate : new String[]{
                "src/main/res/", "app/src/main/res/", "android/app/src/main/res/", "../app/src/main/res/"}) {
            File file = new File(candidate + relativeResPath);
            if (file.isFile()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(file);
            }
        }
        throw new IllegalStateException("Could not locate " + relativeResPath);
    }

    private static Element element(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing view id " + id);
    }

    private static String readSource(String relativePath) throws Exception {
        return read("src/main/java/com/nexachat/" + relativePath);
    }

    private static String read(String relativePath) throws Exception {
        for (String candidate : new String[]{
                "", "app/", "android/app/", "../app/"}) {
            File file = new File(candidate + relativePath);
            if (file.isFile()) {
                return new String(Files.readAllBytes(Path.of(file.getPath())), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
