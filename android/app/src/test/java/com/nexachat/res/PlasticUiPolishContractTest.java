package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Guards the non-plasticky shape and hierarchy refinements without touching pinned brand tokens. */
public final class PlasticUiPolishContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void dockTabDrawableAvoidsOversizedNineHundredDpCornerBevels() throws Exception {
        Document doc = parse("drawable/bg_dock_tab.xml");
        NodeList corners = doc.getElementsByTagName("corners");
        assertEquals(2, corners.getLength());
        for (int i = 0; i < corners.getLength(); i++) {
            Element c = (Element) corners.item(i);
            assertEquals("@dimen/corner_2xl", c.getAttributeNS(ANDROID, "radius"));
            assertFalse("999dp corner_full skews small pill shapes into bevel polygons",
                    c.getAttributeNS(ANDROID, "radius").equals("@dimen/corner_full"));
        }
    }

    @Test
    public void dockTabDrawableInsetsActivePillToPreventClipping() throws Exception {
        Document doc = parse("drawable/bg_dock_tab.xml");
        NodeList items = doc.getElementsByTagName("item");
        assertEquals(2, items.getLength());
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            assertEquals("10dp", item.getAttributeNS(ANDROID, "top"));
            assertEquals("10dp", item.getAttributeNS(ANDROID, "bottom"));
            assertEquals("6dp", item.getAttributeNS(ANDROID, "left"));
            assertEquals("6dp", item.getAttributeNS(ANDROID, "right"));
        }
    }

    @Test
    public void dockContainerDoesNotClipRoundedTabCorners() throws Exception {
        Document doc = parse("layout/activity_nexa_host.xml");
        Element bottomNav = findById(doc, "bottomNav");
        assertNotNull(bottomNav);
        assertEquals("", attr(bottomNav, "padding"));
        assertEquals("@dimen/space_sm", attr(bottomNav, "paddingHorizontal"));
        assertEquals("0dp", attr(bottomNav, "paddingVertical"));
    }

    @Test
    public void peopleSecondaryActionUsesTextButtonAndPrimaryActionKeepsTouchContract() throws Exception {
        Document doc = parse("layout/item_person.xml");
        Element secondary = findById(doc, "personSecondaryAction");
        assertNotNull(secondary);
        assertEquals("@style/Widget.NexaChat.Button.Text", attr(secondary, "style"));
        assertEquals("@dimen/min_touch_target", attr(secondary, "minHeight"));
        assertEquals("1", attr(secondary, "layout_weight"));
        assertEquals("@dimen/space_sm", attr(secondary, "paddingHorizontal"));

        Element primary = findById(doc, "personPrimaryAction");
        assertEquals("2", attr(primary, "layout_weight"));
        assertEquals("@dimen/min_touch_target", attr(primary, "minHeight"));
    }

    @Test
    public void peopleFilterChipsDropHeavyStrokeRings() throws Exception {
        Document doc = parse("values/people_layout.xml");
        Element style = null;
        NodeList styles = doc.getElementsByTagName("style");
        for (int i = 0; i < styles.getLength(); i++) {
            Element el = (Element) styles.item(i);
            if ("Widget.NexaChat.Chip.PeopleFilter".equals(el.getAttribute("name"))) {
                style = el;
            }
        }
        assertNotNull(style);
        assertEquals("0dp", item(style, "chipStrokeWidth"));
        assertEquals("false", item(style, "checkedIconVisible"));
    }

    @Test
    public void contactsClipPaddingKeepsRowsOutOfLetterRailGutterAndHeadersAlign() throws Exception {
        Document list = parse("layout/fragment_contacts.xml");
        Element contactList = findById(list, "contactList");
        assertEquals("true", attr(contactList, "clipToPadding"));

        Document section = parse("layout/item_contact_section.xml");
        Element root = section.getDocumentElement();
        assertEquals("?android:attr/colorBackground", attr(root, "background"));
        assertEquals("@dimen/space_md", attr(root, "paddingStart"));
        Element letter = findById(section, "sectionLetter");
        assertEquals("32dp", attr(letter, "minWidth"));
        assertEquals("32dp", attr(letter, "minHeight"));
        assertEquals("?attr/textAppearanceLabelMedium", attr(letter, "textAppearance"));
        assertEquals("?attr/colorPrimary", attr(letter, "textColor"));
    }

    @Test
    public void inviteLinkSettingsPackCompactlyAndJoinRequestsRightAlignActions() throws Exception {
        Document manage = parse("layout/fragment_invite_manage.xml");
        Element group = findById(manage, "linkSettingActions");
        assertNotNull(group);
        assertEquals("androidx.constraintlayout.widget.ConstraintLayout", group.getTagName());

        Element expiry = findById(manage, "expiryButton");
        Element maxUses = findById(manage, "maxUsesButton");
        for (Element button : List.of(expiry, maxUses)) {
            assertNotNull(button);
            assertEquals("wrap_content", attr(button, "layout_width"));
            assertEquals("@dimen/min_touch_target", attr(button, "minHeight"));
            assertEquals("@style/Widget.NexaChat.Button.Tonal", attr(button, "style"));
            assertEquals("true", button.getAttributeNS(APP_NS, "layout_constrainedWidth"));
        }

        boolean hasPackedFlow = false;
        NodeList flows = group.getElementsByTagName("androidx.constraintlayout.helper.widget.Flow");
        for (int i = 0; i < flows.getLength(); i++) {
            Element flow = (Element) flows.item(i);
            if ("expiryButton,maxUsesButton".equals(flow.getAttributeNS(APP_NS, "constraint_referenced_ids"))) {
                assertEquals("packed", flow.getAttributeNS(APP_NS, "flow_horizontalStyle"));
                assertEquals("chain", flow.getAttributeNS(APP_NS, "flow_wrapMode"));
                hasPackedFlow = true;
            }
        }
        assertTrue("expiry/maxUses buttons must sit in a packed Flow instead of stacked slabs",
                hasPackedFlow);

        Document request = parse("layout/item_invite_join_request.xml");
        Element approve = findById(request, "approveButton");
        Element reject = findById(request, "rejectButton");
        assertEquals("wrap_content", attr(approve, "layout_width"));
        assertEquals("wrap_content", attr(reject, "layout_width"));
        assertEquals("", attr(approve, "layout_weight"));
        assertEquals("", attr(reject, "layout_weight"));
        Element actions = (Element) approve.getParentNode();
        assertEquals("approve and reject share the action container", actions, reject.getParentNode());
        assertEquals("androidx.constraintlayout.widget.ConstraintLayout", actions.getTagName());
        Element flow = null;
        NodeList actionFlows = actions.getElementsByTagName(
                "androidx.constraintlayout.helper.widget.Flow");
        for (int i = 0; i < actionFlows.getLength(); i++) {
            Element candidate = (Element) actionFlows.item(i);
            if ("approveButton,rejectButton".equals(
                    candidate.getAttributeNS(APP_NS, "constraint_referenced_ids"))) {
                flow = candidate;
            }
        }
        assertNotNull("join request actions need a packed Flow so they wrap at 200% font", flow);
        assertEquals("packed", flow.getAttributeNS(APP_NS, "flow_horizontalStyle"));
        assertEquals("end", flow.getAttributeNS(APP_NS, "flow_horizontalAlign"));
        assertEquals("chain", flow.getAttributeNS(APP_NS, "flow_wrapMode"));
        assertEquals("@dimen/space_xs", flow.getAttributeNS(APP_NS, "flow_verticalGap"));
        assertEquals("@dimen/space_xs", flow.getAttributeNS(APP_NS, "flow_horizontalGap"));
        assertEquals("?attr/textAppearanceTitleMedium",
                attr(findById(request, "requestName"), "textAppearance"));
        assertEquals("@style/Widget.NexaChat.Button.Text", attr(reject, "style"));
        assertEquals("", attr(approve, "style"));
    }

    private static final String APP_NS = "http://schemas.android.com/apk/res-auto";

    private static String item(Element style, String name) {
        NodeList items = style.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            if (name.equals(item.getAttribute("name"))) {
                return item.getTextContent().trim();
            }
        }
        return "";
    }

    private static Document parse(String relative) throws Exception {
        File file = new File(locateRes(), relative);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static File locateRes() {
        for (String path : List.of("src/main/res", "app/src/main/res", "android/app/src/main/res")) {
            File dir = new File(path);
            if (dir.isDirectory()) return dir;
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            String v = el.getAttributeNS(ANDROID, "id");
            if (("@+id/" + id).equals(v) || ("@id/" + id).equals(v)) {
                return el;
            }
        }
        return null;
    }

    private static String attr(Element el, String name) {
        String v = el.getAttributeNS(ANDROID, name);
        if (v.isEmpty()) v = el.getAttribute("android:" + name);
        return v.isEmpty() ? el.getAttribute(name) : v;
    }
}
