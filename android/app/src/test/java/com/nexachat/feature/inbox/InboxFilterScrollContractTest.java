package com.nexachat.feature.inbox;

import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * The filter and label chip row stays ONE horizontally scrollable carousel at every
 * font scale and width (UX-03: wrapping at 1.3x/1.5x previously produced five stacked
 * rows and pushed the conversation list into the lower half). It must keep its edge
 * fade, leave both chip groups single-line, and reveal selected chips by scrolling.
 */
public final class InboxFilterScrollContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void chipScrollerHintsOffscreenContentWithAnEdgeFade() throws Exception {
        Element scroller = requireId("inboxFilterScroll");
        String fade = scroller.getAttributeNS(ANDROID, "requiresFadingEdge");
        assertTrue("chip scroller must fade horizontally, was " + fade,
                fade.contains("horizontal"));
        String length = scroller.getAttributeNS(ANDROID, "fadingEdgeLength");
        assertTrue("fadingEdgeLength must be a positive dimension, was " + length,
                length.endsWith("dp") && parseDimension(length) > 0);
    }

    @Test
    public void runtimeLabelChipsMustBeClickable() throws Exception {
        // Chips built via `new Chip(context, null, R.style.X)` never apply the
        // style's android:clickable (the ctor arg is a defStyleAttr), and
        // setCheckable alone leaves them non-clickable, so taps are swallowed
        // by the scroll container and the label filter can never be selected.
        String source = readSource();
        assertTrue("the 'All labels' chip must be clickable",
                source.contains("all.setClickable(true)"));
        assertTrue("each label filter chip must be clickable",
                source.contains("chip.setClickable(true)"));
    }

    @Test
    public void chipRowStaysOneScrollableLineAtLargeFontScalesAndNarrowWidths() throws Exception {
        Element row = requireId("inboxFilterRow");
        assertTrue("filter row must host the two chip groups",
                "LinearLayout".equals(row.getTagName()));
        String orientation = row.getAttributeNS(ANDROID, "orientation");
        assertTrue("filter row must stay horizontal, was " + orientation,
                orientation.isEmpty() || "horizontal".equals(orientation));
        for (String groupId : new String[] {"inboxFilterChips", "labelFilterChips"}) {
            Element group = requireId(groupId);
            assertTrue(groupId + " must keep single-line mode so the header never grows rows",
                    "true".equals(group.getAttributeNS("http://schemas.android.com/apk/res-auto",
                            "singleLine")));
        }
        String source = readSource();
        assertTrue("selected chips must still be scrolled into view",
                source.contains("revealFilter("));
        assertTrue("InboxFragment must not switch the filter row to a stacked vertical layout",
                !source.contains("inboxFilterRow.setOrientation(LinearLayout.VERTICAL)"));
        assertTrue("InboxFragment must not turn the chip groups multi-line at large text",
                !source.contains("group.setSingleLine(false)"));
    }

    private static int parseDimension(String length) {
        return Integer.parseInt(length.substring(0, length.length() - 2));
    }

    private static Element requireId(String id) throws Exception {
        File root = new File("src/main/res/layout");
        if (!root.isDirectory()) root = new File("app/src/main/res/layout");
        if (!root.isDirectory()) root = new File("android/app/src/main/res/layout");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        NodeList nodes = factory.newDocumentBuilder()
                .parse(new File(root, "fragment_inbox.xml")).getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing fragment_inbox.xml:" + id);
    }

    private static String readSource() throws Exception {
        File[] candidates = new File[] {
                new File("src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java"),
                new File("app/src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java"),
                new File("android/app/src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java")
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate InboxFragment.java");
    }
}
