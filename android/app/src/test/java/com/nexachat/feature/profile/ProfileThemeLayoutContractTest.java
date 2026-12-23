package com.nexachat.feature.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;

/** Layout contract for profile theme control and header alignment. */
public final class ProfileThemeLayoutContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void accountIsFirstAndActivityDoesNotShareThePrivacyCard() throws Exception {
        Element column = requireId("fragment_profile.xml", "profileColumn");
        NodeList children = column.getChildNodes();
        java.util.List<String> sections = new java.util.ArrayList<>();
        java.util.Map<String, String> rows = new java.util.HashMap<>();
        String current = "";
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element child)) continue;
            if ("true".equals(child.getAttributeNS(ANDROID, "accessibilityHeading"))) {
                current = child.getAttributeNS(ANDROID, "text");
                sections.add(current);
            }
            NodeList views = child.getElementsByTagName("*");
            for (int j = 0; j < views.getLength(); j++) {
                rows.put(((Element) views.item(j)).getAttributeNS(ANDROID, "id"), current);
            }
        }
        assertEquals("@string/settings_section_account", sections.get(0));
        assertEquals("@string/settings_section_account", rows.get("@+id/changePassword"));
        assertEquals("@string/profile_section_activity", rows.get("@+id/starredMessagesRow"));
        assertEquals("@string/profile_section_activity", rows.get("@+id/streakRow"));
        assertEquals("@string/settings_section_privacy", rows.get("@+id/blockedUsersRow"));
        assertEquals("@string/settings_section_session", rows.get("@+id/logoutRow"));
    }

    @Test
    public void qrIsInTheToolbarAndEditorsCanWrapOnNarrowScreens() throws Exception {
        Element qr = requireId("fragment_profile.xml", "myQrButton");
        assertEquals("@+id/profileToolbar", ((Element) qr.getParentNode()).getAttributeNS(ANDROID, "id"));
        assertEquals("@dimen/min_touch_target", qr.getAttributeNS(ANDROID, "layout_height"));
        for (String id : new String[] {"bioActions", "nameActions"}) {
            Element actions = requireId("fragment_profile.xml", id);
            Element flow = (Element) actions.getElementsByTagName(
                    "androidx.constraintlayout.helper.widget.Flow").item(0);
            assertNotNull(flow);
            assertEquals("chain", flow.getAttributeNS(APP, "flow_wrapMode"));
        }
    }

    @Test
    public void toolbarUsesNexaTitleLargeAppearance() throws Exception {
        Element toolbar = requireId("fragment_profile.xml", "profileToolbar");
        String appearance = toolbar.getAttributeNS(APP, "titleTextAppearance");
        assertEquals("?attr/textAppearanceTitleLarge", appearance);
    }

    @Test
    public void heroNameIsCenteredWhenWrapped() throws Exception {
        Element name = requireId("fragment_profile.xml", "profileName");
        assertEquals("match_parent", name.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("center", name.getAttributeNS(ANDROID, "gravity"));
    }

    @Test
    public void themeChipsUseCardHorizontalInsetNotRowIndent() throws Exception {
        Element chips = requireId("fragment_profile.xml", "themeQuickChips");
        String marginStart = chips.getAttributeNS(ANDROID, "layout_marginStart");
        assertTrue(
                "Chips should not use the 72dp settings-row indent",
                marginStart.isEmpty() || !marginStart.contains("72"));
        assertEquals("@dimen/space_md", chips.getAttributeNS(ANDROID, "layout_marginHorizontal"));
    }

    @Test
    public void themeChipsWrapSoDarkIsNotClippedAtLargeFontScale() throws Exception {
        Element chips = requireId("fragment_profile.xml", "themeQuickChips");
        assertEquals(
                "The match_parent chip group must wrap; single-line clips the Dark chip at font scale 1.3",
                "false", chips.getAttributeNS(APP, "singleLine"));
    }

    @Test
    public void amoledRowUsesCompactXmlInsets() throws Exception {
        Element row = requireId("fragment_profile.xml", "amoledBlackRow");
        assertEquals("top", row.getAttributeNS(ANDROID, "gravity"));
        assertEquals("@dimen/space_xs", row.getAttributeNS(ANDROID, "paddingHorizontal"));
        Element tile = requireId("fragment_profile.xml", "amoledBlackIconTile");
        assertEquals("28dp", tile.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("28dp", tile.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@dimen/space_sm", tile.getAttributeNS(ANDROID, "layout_marginEnd"));
    }

    private static Element requireId(String file, String id) throws Exception {
        Element element = view(file, id);
        assertNotNull(element);
        return element;
    }

    private static Element view(String file, String id) throws Exception {
        Document document = parse("layout/" + file);
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing " + id + " in " + file);
    }

    private static Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(Path.of("src/main/res", relative).toFile());
    }
}
