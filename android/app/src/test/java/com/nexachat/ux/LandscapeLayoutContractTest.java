package com.nexachat.ux;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Landscape layouts for Inbox and Contacts must keep all identifiers and usable list viewports. */
public final class LandscapeLayoutContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void landscapeVariantKeepsEveryPortraitViewIdForViewBinding() throws Exception {
        for (String layout : new String[] {"fragment_inbox.xml", "fragment_contacts.xml"}) {
            Document portrait = parse("layout/" + layout);
            Document land = parse("layout-land/" + layout);
            Set<String> portraitIds = ids(portrait);
            Set<String> landIds = ids(land);
            Set<String> missing = new HashSet<>(portraitIds);
            missing.removeAll(landIds);
            assertTrue(layout + " landscape missing ids: " + missing, missing.isEmpty());
        }
    }

    @Test
    public void landscapeInboxUsesOneCompactHeaderRowAndHidesSocialRails() throws Exception {
        Document land = parse("layout-land/fragment_inbox.xml");
        Element header = findById(land, "inboxCompactHeader");
        assertEquals("horizontal", attr(header, ANDROID, "orientation"));
        assertTrue(header.getElementsByTagName("HorizontalScrollView").getLength() >= 1);
        Element filter = findById(land, "inboxFilterScroll");
        assertEquals("0dp", attr(filter, ANDROID, "layout_width"));
        assertEquals(header, filter.getParentNode());
        Element search = findById(land, "inboxSearchPill");
        assertEquals(header, search.getParentNode().getParentNode());
        assertEquals("gone", attr(findById(land, "inboxNotes"), ANDROID, "visibility"));
        assertEquals("gone", attr(findById(land, "activeNowSection"), ANDROID, "visibility"));
        Element viewport = findById(land, "inboxListViewport");
        assertEquals("0dp", attr(viewport, ANDROID, "layout_height"));
        assertEquals("1", attr(viewport, ANDROID, "layout_weight"));
    }

    @Test
    public void landscapeContactsMovesActionsIntoAScrollableSidePaneBesideTheList() throws Exception {
        Document land = parse("layout-land/fragment_contacts.xml");
        Element header = findById(land, "contactsHeader");
        Element scroll = (Element) header.getParentNode();
        assertEquals("androidx.core.widget.NestedScrollView", scroll.getTagName());
        Element body = (Element) scroll.getParentNode();
        assertEquals("horizontal", attr(body, ANDROID, "orientation"));
        Element list = findById(land, "contactList");
        Element pane = (Element) list.getParentNode();
        assertEquals(body, pane.getParentNode());
        assertEquals("0dp", attr(pane, ANDROID, "layout_width"));
        assertEquals("1", attr(pane, ANDROID, "layout_weight"));
        for (String id : new String[] {
                "searchPill", "friendsEntry", "addContactEntry", "scanQrEntry", "createGroupEntry"}) {
            Element child = findById(land, id);
            assertTrue(id + " must be reachable inside the scrolling side pane",
                    isDescendantOf(child, scroll));
        }
        assertEquals("gone", attr(findById(land, "loadingState"), ANDROID, "visibility"));
        assertEquals("gone", attr(findById(land, "errorState"), ANDROID, "visibility"));
        assertEquals("gone", attr(findById(land, "emptyState"), ANDROID, "visibility"));
    }

    @Test
    public void inboxFragmentSuppressesRailsInLandscape() throws Exception {
        String source = Files.readString(locate(
                "src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java").toPath());
        assertTrue(source.contains("&& !isLandscape()"));
        assertTrue(source.contains("&& !isLandscape();"));
        assertTrue(source.contains("ORIENTATION_LANDSCAPE"));
    }

    private static boolean isDescendantOf(Element child, Element ancestor) {
        org.w3c.dom.Node node = child.getParentNode();
        while (node != null) {
            if (node == ancestor) return true;
            node = node.getParentNode();
        }
        return false;
    }

    private static Set<String> ids(Document document) {
        Set<String> result = new HashSet<>();
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String id = attr(element, ANDROID, "id");
            if (id.startsWith("@+id/")) {
                result.add(id.substring("@+id/".length()));
            }
        }
        return result;
    }

    private static Document parse(String relative) throws Exception {
        File file = locate("src/main/res/" + relative);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static File locate(String relative) {
        for (Path root : new Path[] {
                Path.of("."), Path.of("app"), Path.of("android/app"), Path.of("../app")}) {
            Path candidate = root.resolve(relative);
            if (Files.isRegularFile(candidate)) {
                return candidate.toFile();
            }
        }
        throw new AssertionError("Missing " + relative);
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (("@+id/" + id).equals(attr(element, ANDROID, "id"))) {
                return element;
            }
        }
        assertNotNull("Missing id " + id, null);
        return null;
    }

    private static String attr(Element element, String namespace, String name) {
        return element.getAttributeNS(namespace, name);
    }
}
