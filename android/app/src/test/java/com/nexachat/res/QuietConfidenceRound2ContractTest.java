package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * "Quiet Confidence" round-2 contract: the remaining surfaces outside the core
 * chat canvas (contacts/search, feed &amp; notes, bots, short video chrome, sheets,
 * inputs, auth mode switch, calls, empty states) follow the same neutral
 * porcelain/graphite surfaces, hairline outlines, restrained 12-24dp radii and
 * single plum accent.
 */
public final class QuietConfidenceRound2ContractTest {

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
    public void dockSelectedStateIsAQuietTonalPillInsteadOfASolidPrimarySlab() throws Exception {
        Element pill = firstWithAttr(parse("color/dock_tab_surface.xml"), ANDROID, "state_checked", "true");
        assertEquals("?attr/colorPrimaryContainer", pill.getAttributeNS(ANDROID, "color"));
        Element icon = firstWithAttr(parse("color/nexa_nav_icon_tint.xml"), ANDROID, "state_checked", "true");
        assertEquals("?attr/colorOnPrimaryContainer", icon.getAttributeNS(ANDROID, "color"));

        Map<String, String> day = themeColors(false);
        Map<String, String> night = themeColors(true);
        for (Map.Entry<String, Map<String, String>> scheme : Map.of("light", day, "dark", night).entrySet()) {
            Map<String, String> c = scheme.getValue();
            assertTrue(scheme.getKey() + " selected dock icon contrast",
                    contrast(c.get("colorOnPrimaryContainer"), c.get("colorPrimaryContainer")) >= 4.5);
        }
    }

    @Test
    public void searchFieldsGroupsAndDividersUseTheTwelveDpHairlineRhythm() throws Exception {
        Document search = parse("drawable/bg_search_pill.xml");
        assertEquals("@dimen/corner_lg", corners(search).getAttributeNS(ANDROID, "radius"));
        assertEquals("@dimen/control_stroke_width", stroke(search).getAttributeNS(ANDROID, "width"));
        assertEquals("?attr/colorOutlineVariant", stroke(search).getAttributeNS(ANDROID, "color"));

        for (String name : new String[]{
                "bg_grouped_list_band", "bg_grouped_list_band_top",
                "bg_grouped_list_band_mid", "bg_grouped_list_band_bottom"}) {
            Document band = parse("drawable/" + name + ".xml");
            assertEquals(name + " tonal fill", "?attr/colorSurfaceContainerLowest", firstSolid(band));
            assertEquals(name + " hairline", "@dimen/control_stroke_width",
                    stroke(band).getAttributeNS(ANDROID, "width"));
            assertEquals(name + " hairline color", "?attr/colorOutlineVariant",
                    stroke(band).getAttributeNS(ANDROID, "color"));
        }
        assertEquals("@dimen/corner_xl", corners(parse("drawable/bg_grouped_list_band.xml"))
                .getAttributeNS(ANDROID, "radius"));
        assertEquals("?attr/colorOutlineVariant",
                byId(parse("layout/item_contact.xml"), "rowDivider").getAttributeNS(ANDROID, "background"));
        assertEquals("?attr/colorOutlineVariant",
                byId(parse("layout/item_user_search.xml"), "rowDivider").getAttributeNS(ANDROID, "background"));
        assertEquals("?attr/colorSurfaceContainerLowest",
                firstSolid(parse("drawable/bg_people_card.xml")));
        assertEquals("@dimen/control_stroke_width",
                stroke(parse("drawable/bg_people_card.xml")).getAttributeNS(ANDROID, "width"));
    }

    @Test
    public void feedPostNotesAndSearchUseCalmNeutralChrome() throws Exception {
        Document post = parse("layout/item_feed_post.xml");
        for (String id : new String[]{"postLike", "postComments", "postShare"}) {
            Element button = byId(post, id);
            assertEquals(id + " text stays neutral at rest", "?attr/colorOnSurfaceVariant",
                    button.getAttributeNS(ANDROID, "textColor"));
            assertEquals(id + " icon stays neutral at rest", "?attr/colorOnSurfaceVariant",
                    button.getAttributeNS(APP, "iconTint"));
        }
        Element divider = firstWithAttr(post, ANDROID, "layout_height", "1dp");
        assertEquals("feed action divider is a full hairline", "?attr/colorOutlineVariant",
                divider.getAttributeNS(ANDROID, "background"));
        assertEquals("", divider.getAttributeNS(ANDROID, "alpha"));
        assertEquals("?attr/colorSurface", post.getDocumentElement().getAttributeNS(APP, "cardBackgroundColor"));
        assertEquals("@dimen/corner_xl", post.getDocumentElement().getAttributeNS(APP, "cardCornerRadius"));
        assertEquals("?attr/colorOutlineVariant", post.getDocumentElement().getAttributeNS(APP, "strokeColor"));

        Document comment = parse("layout/item_feed_comment.xml");
        for (String id : new String[]{"commentLike", "commentReply"}) {
            assertEquals(id + " stays neutral", "?attr/colorOnSurfaceVariant",
                    byId(comment, id).getAttributeNS(ANDROID, "textColor"));
        }

        for (String relative : new String[]{
                "layout/fragment_public_feed.xml", "layout-land/fragment_public_feed.xml"}) {
            Element card = byId(parse(relative), "feedSearchCard");
            assertEquals(relative + " search radius", "@dimen/corner_lg",
                    card.getAttributeNS(APP, "cardCornerRadius"));
            assertEquals(relative + " search hairline", "@dimen/control_stroke_width",
                    card.getAttributeNS(APP, "strokeWidth"));
            assertEquals(relative + " search outline", "?attr/colorOutlineVariant",
                    card.getAttributeNS(APP, "strokeColor"));
        }

        Element heading = byId(parse("layout/view_notes_rail.xml"), "notesHeading");
        assertEquals("?attr/textAppearanceLabelMedium", heading.getAttributeNS(ANDROID, "textAppearance"));
        assertEquals("0.08", heading.getAttributeNS(ANDROID, "letterSpacing"));
        assertEquals("true", heading.getAttributeNS(ANDROID, "textAllCaps"));
        Element write = byId(parse("layout/view_notes_rail.xml"), "notesWrite");
        assertEquals("?attr/colorOnSurfaceVariant", write.getAttributeNS(ANDROID, "textColor"));
        assertEquals("?attr/colorOnSurfaceVariant", write.getAttributeNS(APP, "iconTint"));

        Element noteCard = (Element) parse("layout/item_note_card.xml")
                .getElementsByTagName("com.google.android.material.card.MaterialCardView").item(0);
        assertEquals("0dp", noteCard.getAttributeNS(APP, "cardElevation"));
        assertEquals("@dimen/control_stroke_width", noteCard.getAttributeNS(APP, "strokeWidth"));
    }

    @Test
    public void botRowsAndSheetUseQuietCards() throws Exception {
        Document item = parse("layout/item_bot.xml");
        Element root = item.getDocumentElement();
        assertEquals("@drawable/bg_people_card", root.getAttributeNS(ANDROID, "background"));
        assertEquals("true", root.getAttributeNS(ANDROID, "clipToOutline"));
        assertEquals("@dimen/space_md", root.getAttributeNS(ANDROID, "layout_marginStart"));
        assertEquals("@dimen/space_md", root.getAttributeNS(ANDROID, "paddingStart"));
        assertEquals("@dimen/space_md", root.getAttributeNS(ANDROID, "paddingEnd"));
        assertEquals("@dimen/space_sm", root.getAttributeNS(ANDROID, "paddingTop"));
        assertEquals("@dimen/space_sm", root.getAttributeNS(ANDROID, "paddingBottom"));

        Document owner = parse("layout/item_bot_owner.xml");
        assertEquals("androidx.constraintlayout.widget.ConstraintLayout", owner.getDocumentElement().getTagName());
        assertEquals("@drawable/bg_quiet_card_ripple", owner.getDocumentElement().getAttributeNS(ANDROID, "background"));
        Document ripple = parse("drawable/bg_quiet_card_ripple.xml");
        assertEquals("?attr/colorSurfaceContainerLowest", firstSolid(ripple));
        assertEquals("?attr/colorOutlineVariant", stroke(ripple).getAttributeNS(ANDROID, "color"));
        assertEquals("@dimen/corner_xl", corners(ripple).getAttributeNS(ANDROID, "radius"));
        assertEquals("@style/Widget.NexaChat.TextInputLayout",
                byId(parse("layout/sheet_bots.xml"), "botsSearchLayout").getAttribute("style"));
    }

    @Test
    public void shortVideoPaletteIsGraphiteWithASinglePastelPlumAccent() throws Exception {
        Map<String, String> colors = loadColors("values/colors_nexachat.xml");
        String[] neutralTokens = {
                "nexa_short_video_surface", "nexa_short_video_overlay",
                "nexa_short_video_scrim", "nexa_short_video_scrim_mid",
                "nexa_short_video_scrim_edge", "nexa_short_video_muted_text",
                "nexa_short_video_share", "nexa_short_video_sheet_surface",
                "nexa_short_video_sheet_row", "nexa_short_video_sheet_field",
                "nexa_short_video_sheet_divider", "nexa_short_video_sheet_on_surface",
                "nexa_short_video_sheet_muted"
        };
        for (String token : neutralTokens) {
            assertNeutral(token, colors.get(token), 18);
        }
        // The focus ring and sheet accent remain the single plum accent.
        assertEquals("#FFE9B8DC", colors.get("nexa_short_video_tab_focus"));
        assertEquals("#FFE9B8DC", colors.get("nexa_short_video_sheet_accent"));
        assertEquals("#FF4B2946", colors.get("nexa_short_video_sheet_accent_container"));
        assertEquals("#FFFBDAF1", colors.get("nexa_short_video_sheet_on_accent_container"));
        assertTrue("comments sheet accent reads on its surface",
                contrast(colors.get("nexa_short_video_sheet_accent"),
                        colors.get("nexa_short_video_sheet_surface")) >= 4.5);
        assertTrue("comments sheet body text reads on its surface",
                contrast(colors.get("nexa_short_video_sheet_on_surface"),
                        colors.get("nexa_short_video_sheet_surface")) >= 4.5);
        assertTrue("comments sheet muted text reads on its row",
                contrast(colors.get("nexa_short_video_sheet_muted"),
                        colors.get("nexa_short_video_sheet_row")) >= 4.5);

        Document card = parse("drawable/bg_short_video_card.xml");
        assertEquals("@color/nexa_short_video_scrim_mid", firstSolid(card));
        assertEquals("@dimen/corner_xl", corners(parse("drawable/bg_short_video_stage.xml"))
                .getAttributeNS(ANDROID, "radius"));
    }

    @Test
    public void sheetsInputsAndActionTilesShareTheRadiusAndHairlineScale() throws Exception {
        Document sheet = parse("drawable/bg_sheet_surface.xml");
        assertEquals("?attr/colorSurfaceContainerLowest", firstSolid(sheet));
        assertEquals("@dimen/corner_2xl", corners(sheet).getAttributeNS(ANDROID, "topLeftRadius"));
        assertEquals("@dimen/corner_2xl", corners(sheet).getAttributeNS(ANDROID, "topRightRadius"));

        Document styles = parse("values/styles_nexachat.xml");
        Element input = style(styles, "Widget.NexaChat.TextInputLayout");
        for (String corner : new String[]{"TopStart", "TopEnd", "BottomStart", "BottomEnd"}) {
            assertEquals("@dimen/corner_lg", item(input, "boxCornerRadius" + corner));
        }

        Element authTrack = corners(parse("drawable/bg_auth_mode_switch.xml"));
        assertEquals("@dimen/corner_lg", authTrack.getAttributeNS(ANDROID, "radius"));
        assertEquals("?attr/colorOutlineVariant",
                stroke(parse("drawable/bg_auth_mode_switch.xml")).getAttributeNS(ANDROID, "color"));

        for (String name : new String[]{
                "bg_summary_card", "bg_ask_helper_pill", "bg_quick_action_icon_accent"}) {
            Document d = parse("drawable/" + name + ".xml");
            assertEquals(name + " hairline width", "@dimen/control_stroke_width",
                    stroke(d).getAttributeNS(ANDROID, "width"));
            assertEquals(name + " hairline color", "?attr/colorOutlineVariant",
                    stroke(d).getAttributeNS(ANDROID, "color"));
        }
        assertEquals("?attr/colorSurfaceContainerHigh",
                firstSolid(parse("drawable/bg_quick_action_icon_accent.xml")));
        Element askRow = (Element) parse("drawable/bg_ask_row.xml").getElementsByTagName("stroke").item(0);
        assertNotNull("ask rows carry a hairline", askRow);
        assertEquals("?attr/colorOutlineVariant", askRow.getAttributeNS(ANDROID, "color"));
        assertNotNull("ask icon buttons carry a hairline outline",
                parse("drawable/bg_ask_icon_button.xml").getElementsByTagName("stroke").item(0));

        Element joinCard = parse("layout/item_invite_join_request.xml").getDocumentElement();
        assertEquals("@dimen/control_stroke_width", joinCard.getAttributeNS(APP, "strokeWidth"));
        assertEquals("?attr/colorOutlineVariant", joinCard.getAttributeNS(APP, "strokeColor"));
        Element summary = byId(parse("layout/bottom_sheet_summary.xml"), "summarySheetRoot");
        assertEquals("@drawable/bg_sheet_surface", summary.getAttributeNS(ANDROID, "background"));
    }

    @Test
    public void callControlsAreNeutralGraphiteWhileSelectedStateStaysPastelPlum() throws Exception {
        for (String dir : new String[]{"values", "values-night"}) {
            Map<String, String> colors = loadColors(dir + "/colors_call.xml");
            assertNeutral(dir + " call_control_background", colors.get("call_control_background"), 18);
        }
        Map<String, String> day = loadColors("values/colors_call.xml");
        assertNeutral("call_control_disabled_background", day.get("call_control_disabled_background"), 18);
        assertTrue("call control icon on neutral control",
                contrast(day.get("call_icon_on_control"), day.get("call_control_background")) >= 4.5);
        assertTrue("disabled call control icon",
                contrast(day.get("call_control_disabled_icon"),
                        day.get("call_control_disabled_background")) >= 4.5);
        assertTrue("selected call control icon",
                contrast(day.get("call_control_selected_icon"),
                        day.get("call_control_selected_background")) >= 4.5);
        Map<String, String> night = loadColors("values-night/colors_call.xml");
        assertEquals("call scene palette must not vary by app theme",
                day.get("call_control_background"), night.get("call_control_background"));

        // The Call E2EE badge/lock stays intact on every call layout.
        assertTrue(new File(resDir, "drawable/ic_call_e2ee_lock.xml").isFile());
        assertNotNull(byId(parse("layout/activity_call.xml"), "call_e2ee_badge_center"));
        assertNotNull(byId(parse("layout/view_call_video_header.xml"), "call_e2ee_badge_header"));
    }

    @Test
    public void emptyStateUsesQuietTypeAndNeutralIconBadge() throws Exception {
        Element title = byId(parse("layout/view_empty_state.xml"), "emptyTitle");
        assertEquals("?attr/textAppearanceTitleMedium", title.getAttributeNS(ANDROID, "textAppearance"));
        assertEquals("?attr/colorOnSurface", title.getAttributeNS(ANDROID, "textColor"));
        Document badge = parse("drawable/bg_state_icon_empty.xml");
        assertEquals("?attr/colorSurfaceContainerHigh", firstSolid(badge));
        assertEquals("?attr/colorOutlineVariant", stroke(badge).getAttributeNS(ANDROID, "color"));
    }

    // ---- helpers -------------------------------------------------------------------------

    private static void assertNeutral(String label, String argbHex, int maxSpread) {
        assertNotNull(label + " was not defined", argbHex);
        int argb = argb(argbHex);
        int red = (argb >> 16) & 0xFF;
        int green = (argb >> 8) & 0xFF;
        int blue = argb & 0xFF;
        int spread = Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue));
        assertTrue(label + " must be neutral graphite, spread=" + spread + " (" + argbHex + ")",
                spread <= maxSpread);
    }

    private static int argb(String hex) {
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        return (int) Long.parseLong(clean, 16);
    }

    private static double contrast(String fg, String bg) {
        double a = lum(fg);
        double b = lum(bg);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double lum(String hex) {
        int argb = argb(hex);
        double[] c = {
                ((argb >> 16) & 0xFF) / 255.0,
                ((argb >> 8) & 0xFF) / 255.0,
                (argb & 0xFF) / 255.0
        };
        for (int i = 0; i < 3; i++) {
            c[i] = c[i] <= 0.03928 ? c[i] / 12.92 : Math.pow((c[i] + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    private Map<String, String> themeColors(boolean night) throws Exception {
        Map<String, String> raw = new HashMap<>();
        loadColors("values", raw);
        if (night) {
            loadColors("values-night", raw);
        }
        Map<String, String> resolved = new HashMap<>();
        for (String key : raw.keySet()) {
            resolved.put(key, resolveColor(key, raw));
        }
        return resolved;
    }

    private Map<String, String> loadColors(String relative) throws Exception {
        Document doc = parse(relative);
        Map<String, String> result = new HashMap<>();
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

    private String resolveColor(String name, Map<String, String> raw) {
        String value = raw.get(name);
        assertNotNull("unknown color " + name, value);
        int guard = 0;
        while (value.startsWith("@color/") && guard++ < 20) {
            String next = raw.get(value.substring("@color/".length()));
            assertNotNull("unknown color alias " + value, next);
            value = next;
        }
        return value;
    }

    private static Element stroke(Document doc) {
        Element stroke = (Element) doc.getElementsByTagName("stroke").item(0);
        assertNotNull("missing stroke in " + doc.getDocumentElement().getTagName(), stroke);
        return stroke;
    }

    private static Element corners(Document doc) {
        Element corners = (Element) doc.getElementsByTagName("corners").item(0);
        assertNotNull("missing corners", corners);
        return corners;
    }

    private static String firstSolid(Document doc) {
        Element solid = (Element) doc.getElementsByTagName("solid").item(0);
        assertNotNull("missing solid", solid);
        return solid.getAttributeNS(ANDROID, "color");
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

    private static Element firstWithAttr(Document doc, String ns, String local, String value) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (value.equals(node.getAttributeNS(ns, local))) {
                return node;
            }
        }
        throw new AssertionError("No element with " + local + "=" + value);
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

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }
}
