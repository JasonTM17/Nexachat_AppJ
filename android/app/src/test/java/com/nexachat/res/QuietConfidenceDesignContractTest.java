package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * "Quiet Confidence" refresh contract: neutral graphite/porcelain canvases with
 * hairline outlines and one restrained plum accent, refined asymmetric bubble
 * radii, deterministic multi-hue avatars, calmer inbox chrome, a neutral
 * composer with an accent send button, and hairline dock/profile surfaces.
 */
public final class QuietConfidenceDesignContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    private File resDir;

    @Before
    public void setUp() {
        File[] candidates = {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res")
        };
        for (File candidate : candidates) {
            if (new File(candidate, "values/colors_nexachat.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void canvasesAreNeutralPorcelainAndGraphiteInsteadOfPlumWash() throws Exception {
        Map<String, String> day = themeColors(false);
        Map<String, String> night = themeColors(true);
        String[] surfaces = {
                "colorBackground", "colorSurface", "colorSurfaceContainerLow",
                "colorSurfaceContainer", "colorSurfaceContainerHigh",
                "colorSurfaceContainerHighest", "colorSurfaceVariant", "bubble_other"
        };
        for (String role : surfaces) {
            assertNeutral(role + " light", day.get(role), 10);
            assertNeutral(role + " dark", night.get(role), 10);
        }
        // Graphite night canvas and porcelain light canvas match the design direction.
        assertEquals("#FFF6F6F8", day.get("colorBackground"));
        assertEquals("#FF0B0C0F", night.get("colorBackground"));
        // The brand accent stays in the plum family (red and blue above green).
        for (Map.Entry<String, Map<String, String>> entry : List.of(
                Map.entry("light", day), Map.entry("dark", night))) {
            int primary = argb(entry.getValue().get("colorPrimary"));
            int red = (primary >> 16) & 0xFF;
            int green = (primary >> 8) & 0xFF;
            int blue = primary & 0xFF;
            assertTrue(entry.getKey() + " primary must stay plum",
                    red > green + 20 && blue > green + 10);
            assertTrue(entry.getKey() + " accent must read on canvas",
                    ContrastUnitTest.computeContrastRatio(
                            entry.getValue().get("colorPrimary"),
                            entry.getValue().get("colorSurface")) >= 4.5);
            assertTrue(entry.getKey() + " outgoing text must read on own bubbles",
                    ContrastUnitTest.computeContrastRatio(
                            entry.getValue().get("chat_bubble_outgoing_text"),
                            entry.getValue().get("bubble_mine")) >= 4.5);
        }
        // Own bubbles use distinct rich tones per scheme rather than one muddy fill.
        assertFalse("own bubble tone must adapt between schemes",
                day.get("bubble_mine").equals(night.get("bubble_mine")));
    }

    @Test
    public void groupReceiptDropsBelowTheTimestampRowInsteadOfInline() throws Exception {
        Document meta = parse("layout/include_message_bubble_meta.xml");
        Element root = meta.getDocumentElement();
        assertEquals("LinearLayout", root.getTagName());
        assertEquals("@+id/bubbleMetaRow", root.getAttributeNS(ANDROID, "id"));
        assertEquals("vertical meta block", "vertical", root.getAttributeNS(ANDROID, "orientation"));
        assertEquals("meta children align to the bubble end", "end", root.getAttributeNS(ANDROID, "gravity"));
        assertEquals("end", root.getAttributeNS(ANDROID, "layout_gravity"));

        Element statusRow = byId(meta, "bubbleMetaStatusRow");
        assertEquals("LinearLayout", statusRow.getTagName());
        assertEquals("horizontal time/status row", "horizontal",
                statusRow.getAttributeNS(ANDROID, "orientation"));
        assertEquals("center_vertical", statusRow.getAttributeNS(ANDROID, "gravity"));
        assertTrue("status row must be a direct child of bubbleMetaRow",
                root == statusRow.getParentNode());

        String[] statusIds = {
                "starIcon", "editedLabel", "timeLabel", "timerIcon", "sendingProgress",
                "deliveryIcon", "seenAvatar1", "deliveryStatusText"};
        int previousIndex = -1;
        for (String id : statusIds) {
            Element child = byId(meta, id);
            assertTrue(id + " belongs to the horizontal time/status row",
                    statusRow == child.getParentNode());
            int index = childIndex(statusRow, child);
            assertTrue(id + " keeps its order in the status row", index > previousIndex);
            previousIndex = index;
        }
        Element time = byId(meta, "timeLabel");
        assertEquals("tabular timestamp", "tnum", time.getAttributeNS(ANDROID, "fontFeatureSettings"));

        Element receipt = byId(meta, "groupReceiptText");
        assertTrue("receipt sits under the meta row, not beside the timestamp",
                root == receipt.getParentNode());
        assertEquals("status row is the first meta line", 0, childIndex(root, statusRow));
        assertEquals("receipt is the second meta line below the time/status row",
                1, childIndex(root, receipt));
        assertEquals("end", receipt.getAttributeNS(ANDROID, "gravity"));
        assertEquals("end", receipt.getAttributeNS(ANDROID, "ellipsize"));
        assertEquals("3", receipt.getAttributeNS(ANDROID, "maxLines"));
        assertEquals("@dimen/bubble_meta_status_max_width",
                receipt.getAttributeNS(ANDROID, "maxWidth"));
        assertEquals("receipt keeps a small top gap below the time row",
                "@dimen/space_xxs", receipt.getAttributeNS(ANDROID, "layout_marginTop"));
        assertFalse("receipt must not keep the old side-by-side start margin",
                "@dimen/space_xs".equals(receipt.getAttributeNS(ANDROID, "layout_marginStart")));
    }

    @Test
    public void bubblesUseTheRefinedAsymmetricRadiusScale() throws Exception {
        Document dimens = parse("values/dimens_nexachat.xml");
        assertEquals("18dp", dimen(dimens, "corner_bubble_outer"));
        assertEquals("6dp", dimen(dimens, "corner_bubble_join"));
        assertEquals("4dp", dimen(dimens, "corner_bubble_tail"));
        assertEquals("16dp", dimen(dimens, "corner_bubble_media"));
        assertEquals("12dp", dimen(dimens, "corner_bubble_quote"));
        assertEquals("8dp", dimen(dimens, "bubble_vertical_inset"));
        assertTrue("tail corner must stay visibly smaller than the outer radius",
                Integer.parseInt(dimen(dimens, "corner_bubble_tail").replace("dp", ""))
                        < Integer.parseInt(dimen(dimens, "corner_bubble_outer").replace("dp", "")));

        for (String side : new String[]{"incoming", "outgoing"}) {
            Document bubble = parse("drawable/bg_message_bubble_" + side + ".xml");
            Element corners = (Element) bubble.getElementsByTagName("corners").item(0);
            assertEquals("@dimen/corner_bubble_outer", corners.getAttributeNS(ANDROID, "radius"));
        }
        Document incoming = parse("drawable/bg_message_bubble_incoming.xml");
        Element solid = (Element) incoming.getElementsByTagName("solid").item(0);
        Element stroke = (Element) incoming.getElementsByTagName("stroke").item(0);
        assertEquals("@color/bubble_other", solid.getAttributeNS(ANDROID, "color"));
        assertEquals("?attr/colorOutlineVariant", stroke.getAttributeNS(ANDROID, "color"));
    }

    @Test
    public void avatarPaletteIsDeterministicMultiHueWithReadableInitials() throws Exception {
        Map<String, String> colors = themeColors(false);
        colors.putAll(loadColors("values/colors_avatar.xml"));
        String[] hues = {"indigo", "blue", "cyan", "teal", "emerald", "amber", "rose", "purple"};
        Set<String> lightContainers = new HashSet<>();
        Set<String> darkContainers = new HashSet<>();
        for (String hue : hues) {
            String container = colors.get("avatar_" + hue + "_container");
            String on = colors.get("avatar_" + hue + "_on");
            String darkContainer = colors.get("avatar_" + hue + "_container_dark");
            String darkOn = colors.get("avatar_" + hue + "_on_dark");
            assertNotNull(hue + " container", container);
            assertNotNull(hue + " on", on);
            assertNotNull(hue + " dark container", darkContainer);
            assertNotNull(hue + " dark on", darkOn);
            lightContainers.add(container);
            darkContainers.add(darkContainer);
            assertTrue("light " + hue + " initials contrast",
                    ContrastUnitTest.computeContrastRatio(on, container) >= 4.5);
            assertTrue("dark " + hue + " initials contrast",
                    ContrastUnitTest.computeContrastRatio(darkOn, darkContainer) >= 4.5);
        }
        assertEquals("eight distinct light avatar fills", 8, lightContainers.size());
        assertEquals("eight distinct dark avatar fills", 8, darkContainers.size());
        // Same name maps to the same swatch; different names spread across swatches.
        assertEquals(com.nexachat.core.ui.components.AvatarPalette.avatarPaletteIndex("An"),
                com.nexachat.core.ui.components.AvatarPalette.avatarPaletteIndex("  an "));
        Set<Integer> used = new HashSet<>();
        for (String name : new String[]{"An", "Binh", "Chi", "Dung", "Lan", "Minh", "Nam", "Oanh"}) {
            used.add(com.nexachat.core.ui.components.AvatarPalette.avatarPaletteIndex(name));
        }
        assertTrue("names must not collapse onto one avatar hue: " + used, used.size() >= 4);
    }

    @Test
    public void inboxChromeUsesQuietNeutralTypographyAndHairlines() throws Exception {
        Document inbox = parse("layout/fragment_inbox.xml");
        Element brand = byId(inbox, "inboxBrandTitle");
        assertEquals("?attr/textAppearanceTitleMedium",
                brand.getAttributeNS(ANDROID, "textAppearance"));
        assertEquals("?attr/colorOnSurface", brand.getAttributeNS(ANDROID, "textColor"));
        Element search = byId(inbox, "inboxSearchPill");
        assertEquals("@dimen/corner_lg", search.getAttributeNS(APP, "cardCornerRadius"));
        assertEquals("@dimen/control_stroke_width", search.getAttributeNS(APP, "strokeWidth"));
        assertEquals("?attr/colorOutlineVariant", search.getAttributeNS(APP, "strokeColor"));
        assertEquals("0dp", search.getAttributeNS(APP, "cardElevation"));

        Document row = parse("layout/item_inbox_conversation.xml");
        Element time = byId(row, "time");
        assertEquals("tnum", time.getAttributeNS(ANDROID, "fontFeatureSettings"));
        boolean neutralDivider = false;
        NodeList views = row.getElementsByTagName("View");
        for (int i = 0; i < views.getLength(); i++) {
            Element view = (Element) views.item(i);
            if ("1dp".equals(view.getAttributeNS(ANDROID, "layout_height"))
                    && "?attr/colorOutlineVariant".equals(
                            view.getAttributeNS(ANDROID, "background"))) {
                neutralDivider = true;
            }
        }
        assertTrue("inbox rows draw a hairline outlineVariant divider", neutralDivider);
    }

    @Test
    public void composerKeepsOneAccentSendButtonWithQuietSecondaryActions() throws Exception {
        Document composer = parse("layout/include_chat_composer_bar.xml");
        for (String id : new String[]{"attachButton", "cameraButton", "stickerButton"}) {
            assertEquals(id + " uses the neutral secondary tint",
                    "?attr/colorOnSurfaceVariant", byId(composer, id).getAttributeNS(APP, "tint"));
        }
        assertEquals("?attr/colorOnPrimaryContainer",
                byId(composer, "micButton").getAttributeNS(APP, "tint"));
        Document mic = parse("drawable/bg_mic_button.xml");
        assertEquals("?attr/colorSurfaceContainerHigh", firstSolid(mic));
        Element micStroke = (Element) mic.getElementsByTagName("stroke").item(0);
        assertNotNull("mic button needs a hairline outline", micStroke);
        assertEquals("?attr/colorOutlineVariant", micStroke.getAttributeNS(ANDROID, "color"));
        Document send = parse("drawable/bg_send_button.xml");
        assertTrue("send stays a round accent button",
                send.getDocumentElement().getElementsByTagName("shape").getLength() > 0
                        && firstSolid(send).equals("?attr/nexaAccentFill"));
    }

    @Test
    public void dockProfileAndSheetsUseHairlineNeutralSurfaces() throws Exception {
        Document dock = parse("drawable/bg_navigation_dock.xml");
        assertEquals("?attr/colorSurfaceContainerLowest", firstSolid(dock));
        Element dockStroke = (Element) dock.getElementsByTagName("stroke").item(0);
        assertNotNull("dock needs a hairline outline", dockStroke);
        assertEquals("?attr/colorOutlineVariant", dockStroke.getAttributeNS(ANDROID, "color"));
        Element dockCorners = (Element) dock.getElementsByTagName("corners").item(0);
        assertEquals("@dimen/corner_2xl", dockCorners.getAttributeNS(ANDROID, "radius"));

        Document ring = parse("drawable/bg_profile_ring.xml");
        assertEquals("profile halo must not use a gradient", 0,
                ring.getElementsByTagName("gradient").getLength());

        Document profile = parse("values/styles_profile_screen.xml");
        Element title = style(profile, "ProfileSectionTitle");
        assertEquals("?attr/textAppearanceLabelMedium", item(title, "android:textAppearance"));
        assertEquals("?attr/colorOnSurfaceVariant", item(title, "android:textColor"));
        assertEquals("0.08", item(title, "android:letterSpacing"));
        Element cardBase = style(profile, "ProfileCardBase");
        assertEquals("@dimen/control_stroke_width", item(cardBase, "strokeWidth"));
        assertEquals("?attr/colorOutlineVariant", item(cardBase, "strokeColor"));
        assertEquals("0dp", item(cardBase, "cardElevation"));
        Element divider = style(profile, "ProfileDivider");
        assertEquals("?attr/colorOutlineVariant", item(divider, "android:background"));
    }

    // ---- helpers -------------------------------------------------------------------------

    private static void assertNeutral(String label, String argbHex, int maxSpread) {
        assertNotNull(label + " was not defined", argbHex);
        int argb = argb(argbHex);
        int red = (argb >> 16) & 0xFF;
        int green = (argb >> 8) & 0xFF;
        int blue = argb & 0xFF;
        int spread = Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue));
        assertTrue(label + " must be a neutral graphite/porcelain surface, spread=" + spread
                + " (" + argbHex + ")", spread <= maxSpread);
    }

    private static int argb(String hex) {
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        return (int) Long.parseLong(clean, 16);
    }

    private Map<String, String> themeColors(boolean night) throws Exception {
        Map<String, String> raw = new HashMap<>();
        loadColors("values", raw);
        if (night) {
            loadColors("values-night", raw);
        }
        Map<String, String> resolved = new HashMap<>();
        for (String key : raw.keySet()) {
            resolved.put(key, resolveColor(key, raw, new HashSet<>()));
        }
        return resolved;
    }

    private Map<String, String> loadColors(String relative) throws Exception {
        Map<String, String> result = new HashMap<>();
        File file = new File(resDir, relative);
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
        NodeList colors = doc.getElementsByTagName("color");
        for (int i = 0; i < colors.getLength(); i++) {
            Element color = (Element) colors.item(i);
            if (color.hasAttribute("name")) {
                result.put(color.getAttribute("name"), color.getTextContent().trim());
            }
        }
        return result;
    }

    private void loadColors(String directory, Map<String, String> into) throws Exception {
        File[] files = new File(resDir, directory).listFiles((dir, name) -> name.endsWith(".xml"));
        if (files == null) {
            return;
        }
        for (File file : files) {
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
            NodeList colors = doc.getElementsByTagName("color");
            for (int i = 0; i < colors.getLength(); i++) {
                Element color = (Element) colors.item(i);
                if (color.hasAttribute("name")) {
                    into.put(color.getAttribute("name"), color.getTextContent().trim());
                }
            }
        }
    }

    private static String resolveColor(String name, Map<String, String> raw, Set<String> stack) {
        assertTrue("color alias cycle at " + name, stack.add(name));
        String value = raw.get(name);
        assertNotNull("unknown color " + name, value);
        if (value.startsWith("@color/")) {
            String resolved = resolveColor(value.substring("@color/".length()), raw, stack);
            stack.remove(name);
            return resolved;
        }
        stack.remove(name);
        return value;
    }

    private static String firstSolid(Document doc) {
        Element solid = (Element) doc.getElementsByTagName("solid").item(0);
        assertNotNull("missing solid", solid);
        return solid.getAttributeNS(ANDROID, "color");
    }

    private static String dimen(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("dimen");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (name.equals(node.getAttribute("name"))) {
                return node.getTextContent().trim();
            }
        }
        throw new AssertionError("Missing dimen " + name);
    }

    private static Element style(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("style");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (name.equals(node.getAttribute("name"))) {
                return node;
            }
        }
        throw new AssertionError("Missing style " + name);
    }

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

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            String value = node.getAttributeNS(ANDROID, "id");
            if (("@+id/" + id).equals(value) || ("@id/" + id).equals(value)) {
                return node;
            }
        }
        throw new AssertionError("Missing view " + id);
    }

    /** Index of {@code child} among its parent's direct element children. */
    private static int childIndex(Element parent, Element child) {
        int index = 0;
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() != org.w3c.dom.Node.ELEMENT_NODE) {
                continue;
            }
            if (children.item(i) == child) {
                return index;
            }
            index++;
        }
        throw new AssertionError("Element is not a direct child of " + parent.getTagName());
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }
}
