package com.nexachat.feature.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Contract for the app-wide accent picker on Profile (matching web's 4x2 grid)
 * and dynamic theme attribute usage across logo, empty states and activities.
 */
public final class ProfileAppColorLayoutContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    private static final String[] CELLS = {
            "appColorSwatchPlum", "appColorSwatchIndigo", "appColorSwatchBlue",
            "appColorSwatchTeal", "appColorSwatchGreen", "appColorSwatchAmber",
            "appColorSwatchRose", "appColorSwatchSlate" };

    @Test
    public void appColorGridSitsBetweenThemeChipsAndChatColor() throws Exception {
        Document doc = parseXml("src/main/res/layout/fragment_profile.xml");
        List<String> order = new ArrayList<>();
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            String id = ((Element) nodes.item(i)).getAttributeNS(ANDROID, "id");
            if (id.equals("@+id/themeQuickChips") || id.equals("@+id/appColorRow")
                    || id.equals("@+id/appColorSwatchArea") || id.equals("@+id/chatColorRow")) {
                order.add(id);
            }
        }
        assertEquals(
                List.of("@+id/themeQuickChips", "@+id/appColorRow",
                        "@+id/appColorSwatchArea", "@+id/chatColorRow"),
                order);
    }

    @Test
    public void appColorGridTilesTwoRowsOfFourWithLabelsAndTouchTargets() throws Exception {
        Element area = requireId("appColorSwatchArea");
        List<Element> rows = elementChildren(area);
        assertEquals("app color grid must have exactly two rows", 2, rows.size());
        for (int r = 0; r < rows.size(); r++) {
            List<Element> cells = elementChildren(rows.get(r));
            assertEquals("row " + r + " must hold four cells", 4, cells.size());
            for (int c = 0; c < cells.size(); c++) {
                Element cell = cells.get(c);
                String expectedId = "@+id/" + CELLS[r * 4 + c];
                assertEquals(expectedId, cell.getAttributeNS(ANDROID, "id"));
                assertEquals("0dp", cell.getAttributeNS(ANDROID, "layout_width"));
                assertEquals("1", cell.getAttributeNS(ANDROID, "layout_weight"));
                assertEquals("true", cell.getAttributeNS(ANDROID, "clickable"));
                assertEquals("@drawable/bg_app_color_tile",
                        cell.getAttributeNS(ANDROID, "background"));
                assertTrue(cell.getAttributeNS(ANDROID, "contentDescription")
                        .startsWith("@string/chat_color_"));
                List<Element> parts = elementChildren(cell);
                assertEquals("cell must contain swatch box and label", 2, parts.size());
                NodeList images = parts.get(0).getElementsByTagName("ImageView");
                assertEquals(2, images.getLength());
                assertEquals("@drawable/bg_chat_color_swatch",
                        ((Element) images.item(0)).getAttributeNS(ANDROID, "background"));
                assertEquals("@drawable/ic_check",
                        ((Element) images.item(1)).getAttributeNS(ANDROID, "src"));
                assertEquals("gone",
                        ((Element) images.item(1)).getAttributeNS(ANDROID, "visibility"));
                assertEquals("TextView", parts.get(1).getTagName());
                assertTrue(parts.get(1).getAttributeNS(ANDROID, "text")
                        .startsWith("@string/chat_color_"));
            }
        }
    }

    @Test
    public void logoPlateAndEmptyChatFollowThemeAccent() throws Exception {
        String plate = Files.readString(Path.of("src/main/res/drawable/bg_brand_logo.xml"));
        assertTrue("bg_brand_logo must follow ?attr/nexaAccentFill",
                plate.contains("?attr/nexaAccentFill"));
        String splash = Files.readString(Path.of("src/main/res/layout/fragment_splash.xml"));
        assertTrue("fragment_splash must tint ic_logo_mark white over the dynamic brand plate",
                splash.contains("app:tint=\"@color/nexa_logo_on_brand\""));
        String emptyChat = Files.readString(Path.of("src/main/res/drawable/ic_empty_chat.xml"));
        assertTrue("ic_empty_chat must follow ?attr/colorPrimary",
                emptyChat.contains("?attr/colorPrimary"));
        assertTrue("ic_empty_chat must follow ?attr/colorPrimaryContainer",
                emptyChat.contains("?attr/colorPrimaryContainer"));
        String accentTheme = Files.readString(Path.of("src/main/res/values/themes_app_accent.xml"));
        assertTrue("accent overlay must theme colorControlActivated",
                accentTheme.contains("name=\"colorControlActivated\""));
    }

    @Test
    public void callAndHostActivitiesApplySelectedAppPalette() throws Exception {
        String[] activities = {
                "src/main/java/com/nexachat/core/ui/activity/NexaHostActivity.java",
                "src/main/java/com/nexachat/notification/ui/ChatBubbleActivity.java",
                "src/main/java/com/nexachat/call/ui/CallActivity.java",
                "src/main/java/com/nexachat/call/ui/IncomingCallActivity.java",
                "src/main/java/com/nexachat/feature/groupcall/ui/GroupCallActivity.java"
        };
        for (String path : activities) {
            String src = Files.readString(Path.of(path));
            assertTrue(path + " must call AppPalette.apply", src.contains("AppPalette.apply("));
        }
    }

    private static List<Element> elementChildren(Element parent) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) {
                result.add(child);
            }
        }
        return result;
    }

    private static Element requireId(String id) throws Exception {
        Document doc = parseXml("src/main/res/layout/fragment_profile.xml");
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        fail("Missing " + id + " in fragment_profile.xml");
        return null;
    }

    private static Document parseXml(String path) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(Path.of(path).toFile());
    }
}
