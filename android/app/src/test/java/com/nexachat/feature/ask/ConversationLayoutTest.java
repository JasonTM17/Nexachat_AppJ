package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;

public final class ConversationLayoutTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    private static Element view(String layout, String id) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var nodes = factory.newDocumentBuilder().parse(new File("src/main/res/layout/" + layout + ".xml"))
                .getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) return node;
        }
        throw new AssertionError("Missing " + id + " in " + layout);
    }

    @Test public void citationKeepsPreviewSeparateFromSender() throws Exception {
        assertNotNull(view("item_ask_citation", "citationDetail"));
        Element preview = view("item_ask_citation", "citationSnippet");
        assertEquals("wrap_content", preview.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", preview.getAttributeNS(ANDROID, "maxLines"));
        assertEquals("", preview.getAttributeNS(ANDROID, "ellipsize"));
    }

    @Test public void startersCanShowWholeExample() throws Exception {
        Element preview = view("item_ask_suggestion", "suggestionExample");
        assertEquals("wrap_content", preview.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", preview.getAttributeNS(ANDROID, "ellipsize"));
    }

    @Test public void structuredAnswerRowsAndChipsWrapWithoutTruncation() throws Exception {
        Element paragraph = view("item_ask_answer_paragraph", "askParagraphText");
        assertEquals("wrap_content", paragraph.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", paragraph.getAttributeNS(ANDROID, "maxLines"));
        assertEquals("", paragraph.getAttributeNS(ANDROID, "ellipsize"));
        Element bullet = view("item_ask_bullet_row", "askBulletText");
        assertEquals("wrap_content", bullet.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", bullet.getAttributeNS(ANDROID, "maxLines"));
        assertEquals("", bullet.getAttributeNS(ANDROID, "ellipsize"));
        Element chip = view("item_ask_chip", "askChip");
        assertEquals("@dimen/min_touch_target", chip.getAttributeNS(ANDROID, "minHeight"));
        assertEquals("wrap_content", chip.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", chip.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", chip.getAttributeNS(ANDROID, "maxLines"));
    }

    @Test public void hiddenComposerShortcutsRemainInPicker() throws Exception {
        for (String id : new String[]{"pickCameraRow", "pickStickerRow"}) {
            Element row = view("sheet_attachment_picker", id);
            assertEquals("true", row.getAttributeNS(ANDROID, "clickable"));
            assertEquals("true", row.getAttributeNS(ANDROID, "focusable"));
        }
    }

    @Test public void emptyNotesKeepOneAccessibleAction() throws Exception {
        Element write = view("view_notes_rail", "notesWrite");
        assertEquals("@string/notes_write", write.getAttributeNS(ANDROID, "text"));
        assertEquals("@dimen/min_touch_target", write.getAttributeNS(ANDROID, "minHeight"));
    }
}
