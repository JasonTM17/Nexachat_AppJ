package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** E-4: every note card reserves the same two-line text block so rows align. */
public final class NoteCardLayoutContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void noteCardTextReservesTwoLinesAtEveryFontScale() throws Exception {
        Element text = byId("layout/item_note_card.xml", "@+id/noteCardText");
        assertEquals("2", text.getAttributeNS(ANDROID, "minLines"));
        assertEquals("2", text.getAttributeNS(ANDROID, "maxLines"));
        assertEquals("wrap_content", text.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", text.getAttributeNS(ANDROID, "minHeight"));
        assertTrue("ellipsis keeps long notes bounded",
                text.getAttributeNS(ANDROID, "ellipsize").length() > 0);
    }

    private static Element byId(String layoutRelative, String id) throws Exception {
        File root = new File("src/main/res");
        if (!root.isDirectory()) root = new File("app/src/main/res");
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document doc = factory.newDocumentBuilder()
                .parse(new File(root, layoutRelative));
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element e = (Element) nodes.item(i);
            if (id.equals(e.getAttributeNS(ANDROID, "id"))) {
                return e;
            }
        }
        throw new AssertionError("Missing " + id);
    }
}
