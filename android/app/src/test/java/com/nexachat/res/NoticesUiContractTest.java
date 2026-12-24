package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Contract for the F-3 staff-notices reader: shared loading/empty/error
 * states, an explicit acknowledge action with a 48dp target, localized copy,
 * and a Profile entry wired to the navigation destination.
 */
public final class NoticesUiContractTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";

    private File resDir;

    @Before
    public void setUp() {
        File[] candidates = new File[] {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"),
                new File("../app/src/main/res")
        };
        for (File candidate : candidates) {
            if (candidate.isDirectory() && new File(candidate, "values/colors_nexachat.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void noticesScreenUsesTheSharedStateViewsAndLoadingLabel() throws Exception {
        Document doc = parse("layout/fragment_notices.xml");
        Element empty = requireId(doc, "noticesEmpty");
        assertEquals("com.nexachat.core.ui.components.EmptyStateView", empty.getTagName());
        Element error = requireId(doc, "noticesError");
        assertEquals("com.nexachat.core.ui.components.ErrorStateView", error.getTagName());
        Element progress = requireId(doc, "noticesProgress");
        assertEquals("@string/loading_status", attr(progress, "contentDescription"));
    }

    @Test
    public void noticeCardKeepsAccessibleAcknowledgeAction() throws Exception {
        Document doc = parse("layout/item_notice.xml");
        Element button = requireId(doc, "noticeMarkRead");
        assertEquals("com.google.android.material.button.MaterialButton", button.getTagName());
        assertEquals("@string/notices_mark_read", attr(button, "text"));
        assertEquals("@dimen/min_touch_target", attr(button, "minHeight"));
        Element badge = requireId(doc, "noticeUnreadBadge");
        assertEquals("@string/notices_badge_new", attr(badge, "text"));
        Element icon = requireId(doc, "noticeIcon");
        assertEquals("no", attr(icon, "importantForAccessibility"));
        for (String id : new String[] {"noticeTitle", "noticeTime", "noticeBody"}) {
            assertNotNull("item_notice.xml missing @" + id, findById(doc.getDocumentElement(), id));
        }
        assertTrue("notice body must not be clipped at large font scales",
                attr(requireId(doc, "noticeBody"), "maxLines").isEmpty());
        assertTrue("notice title must not be clipped at large font scales",
                attr(requireId(doc, "noticeTitle"), "maxLines").isEmpty());
    }

    @Test
    public void noticesStringsExistInBothLocales() throws Exception {
        String[] keys = {
                "notices_title", "notices_kind_warning", "notices_kind_generic",
                "notices_badge_new", "notices_mark_read", "notices_empty",
                "notices_empty_hint", "notices_error", "notices_mark_read_failed"};
        Map<String, String> en = loadStrings(new File(resDir, "values/strings_safety.xml"));
        Map<String, String> vi = loadStrings(new File(resDir, "values-vi/strings_safety.xml"));
        for (String key : keys) {
            assertTrue("values/strings_safety.xml missing " + key, en.containsKey(key));
            assertTrue("values-vi/strings_safety.xml missing " + key, vi.containsKey(key));
            assertTrue(key + " must not be blank in either locale",
                    !en.get(key).trim().isEmpty() && !vi.get(key).trim().isEmpty());
        }
        assertTrue("values/strings_safety.xml missing plural notices_unread_badge",
                hasPlural(new File(resDir, "values/strings_safety.xml"), "notices_unread_badge"));
        assertTrue("values-vi/strings_safety.xml missing plural notices_unread_badge",
                hasPlural(new File(resDir, "values-vi/strings_safety.xml"), "notices_unread_badge"));
    }

    @Test
    public void profileEntryAndNavigationAreWired() throws Exception {
        Document profile = parse("layout/fragment_profile.xml");
        Element row = requireId(profile, "noticesRow");
        assertEquals("com.nexachat.core.ui.components.SettingsRowView", row.getTagName());
        Document nav = parse("navigation/nav_main.xml");
        Element destination = findById(nav.getDocumentElement(), "noticesFragment");
        assertNotNull("nav_main.xml missing noticesFragment", destination);
        assertEquals("@+id/noticesFragment", attr(destination, "id"));
        assertEquals("com.nexachat.feature.notices.ui.NoticesFragment", attr(destination, "name"));
        assertEquals("@string/notices_title", attr(destination, "label"));

        String profileSource = readSource("feature/profile/ui/ProfileFragment.java").replaceAll("\\s+", " ");
        assertTrue("ProfileFragment must navigate to the notices destination",
                profileSource.contains("safeNavigate(R.id.noticesFragment)"));
        assertTrue("ProfileFragment must refresh the notices badge on resume",
                profileSource.contains("noticesBadgeViewModel.refresh()"));
        assertTrue("ProfileFragment must render the notices unread badge",
                profileSource.contains("R.plurals.notices_unread_badge"));

        String fragmentSource = readSource("feature/notices/ui/NoticesFragment.java").replaceAll("\\s+", " ");
        assertTrue("NoticesFragment must acknowledge via the view model",
                fragmentSource.contains("new NoticeAdapter(viewModel::markRead)"));
        assertTrue("NoticesFragment must surface failed acknowledgements",
                fragmentSource.contains("R.string.notices_mark_read_failed"));
        String adapterSource = readSource("feature/notices/adapter/NoticeAdapter.java").replaceAll("\\s+", " ");
        assertTrue("unread state must drive the badge and bold title",
                adapterSource.contains("holder.badge.setVisibility(unread ? View.VISIBLE : View.GONE)"));
        assertTrue("unread state must show the acknowledge button",
                adapterSource.contains("holder.markRead.setVisibility(unread ? View.VISIBLE : View.GONE)"));
    }

    private static boolean hasPlural(File file, String name) throws Exception {
        DocumentBuilder builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        Document doc = builder.parse(file);
        NodeList nodes = doc.getDocumentElement().getElementsByTagName("plurals");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (name.equals(((Element) nodes.item(i)).getAttribute("name"))) {
                return true;
            }
        }
        return false;
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilder builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        return builder.parse(new File(resDir, relative));
    }

    private Element requireId(Document doc, String id) {
        Element found = findById(doc.getDocumentElement(), id);
        assertNotNull("missing @" + id, found);
        return found;
    }

    private static Element findById(Element el, String id) {
        String value = attr(el, "id");
        if (("@+id/" + id).equals(value)) {
            return el;
        }
        NodeList children = el.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() != org.w3c.dom.Node.ELEMENT_NODE) {
                continue;
            }
            Element found = findById((Element) children.item(i), id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static String attr(Element el, String localName) {
        String value = el.getAttributeNS(NS_ANDROID, localName);
        if (value == null || value.isEmpty()) {
            value = el.getAttribute("android:" + localName);
        }
        return value == null ? "" : value;
    }

    private static String readSource(String relative) throws Exception {
        Path[] candidates = new Path[] {
                Path.of("src/main/java/com/nexachat", relative),
                Path.of("app/src/main/java/com/nexachat", relative),
                Path.of("android/app/src/main/java/com/nexachat", relative),
        };
        for (Path path : candidates) {
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }

    private static Map<String, String> loadStrings(File file) throws Exception {
        Map<String, String> map = new HashMap<>();
        DocumentBuilder builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        Document doc = builder.parse(file);
        NodeList nodes = doc.getDocumentElement().getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            map.put(el.getAttribute("name"), el.getTextContent());
        }
        return map;
    }
}
