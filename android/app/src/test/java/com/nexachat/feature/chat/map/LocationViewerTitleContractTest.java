package com.nexachat.feature.chat.map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import java.io.File;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The location viewer title shows the shared location's label, which can be up
 * to {@code SharedContent.MAX_TEXT_CHARS} characters. It must wrap instead of
 * truncating so large-font users can still read the place name.
 */
public final class LocationViewerTitleContractTest {

    @Test
    public void viewerTitleWrapsLongSharedLocationLabels() throws Exception {
        Document doc = parseLayout("layout/dialog_location_viewer.xml");
        Element title = findById(doc.getDocumentElement(), "viewerTitle");
        assertNotNull("dialog_location_viewer.xml missing @viewerTitle", title);
        assertEquals("TextView", title.getTagName());
        assertEquals("match_parent", title.getAttribute("android:layout_width"));
        assertEquals("wrap_content", title.getAttribute("android:layout_height"));
        assertFalse("viewer title must not clip long shared-location labels with maxLines",
                title.hasAttribute("android:maxLines"));
        assertFalse("viewer title must not ellipsize long shared-location labels",
                title.hasAttribute("android:ellipsize"));
    }

    private static Document parseLayout(String relative) throws Exception {
        File[] candidates = new File[]{
                new File("src/main/res", relative),
                new File("app/src/main/res", relative),
                new File("android/app/src/main/res", relative),
                Path.of("../app/src/main/res", relative).normalize().toFile()
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(candidate);
            }
        }
        throw new IllegalStateException("Could not locate " + relative);
    }

    private static Element findById(Element root, String id) {
        NodeList nodes = root.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (("@+id/" + id).equals(element.getAttribute("android:id"))) {
                return element;
            }
        }
        return null;
    }
}
