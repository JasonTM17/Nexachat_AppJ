package com.nexachat.call.ui;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
/** Contrast against the actual fixed dark call surface in both app themes. */
public final class CallContrastContractTest {
    @Test public void materialCallControlStatesUseExplicitContrastingTints() throws Exception {
        var builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        for (String dir : new String[]{"layout", "layout-land"}) {
            Path layout = Path.of("src/main/res", dir, "activity_call.xml");
            NodeList includes = builder.parse(layout.toFile()).getElementsByTagName("include");
            int controls = 0;
            for (int i = 0; i < includes.getLength(); i++) {
                if (((Element) includes.item(i)).getAttribute("layout").equals("@layout/view_call_controls")) {
                    controls++;
                }
            }
            assertEquals(dir + " must include the call controls once", 1, controls);
        }

        Path controlsLayout = Path.of("src/main/res/layout/view_call_controls.xml");
        NodeList buttons = builder.parse(controlsLayout.toFile())
                .getElementsByTagName("com.google.android.material.button.MaterialButton");
        Set<String> expected = Set.of("@+id/call_mute", "@+id/call_speaker", "@+id/call_camera",
                "@+id/call_camera_switch");
        Set<String> checked = new HashSet<>();
        for (int i = 0; i < buttons.getLength(); i++) {
            Element button = (Element) buttons.item(i);
            String id = button.getAttribute("android:id");
            if (!expected.contains(id)) continue;
            assertTrue("duplicate control " + id, checked.add(id));
            assertEquals("@style/Widget.NexaChat.CallControl", button.getAttribute("style"));
            assertTrue(id + " uses the tested style tint", button.getAttribute("app:backgroundTint").isEmpty());
            assertTrue(id + " uses the tested style icon tint", button.getAttribute("app:iconTint").isEmpty());
        }
        assertEquals(expected, checked);

        Path stylesPath = Path.of("src/main/res/values/styles_call.xml");
        NodeList styles = builder.parse(stylesPath.toFile()).getElementsByTagName("style");
        Map<String, String> callStyle = new HashMap<>();
        for (int i = 0; i < styles.getLength(); i++) {
            Element style = (Element) styles.item(i);
            if (!style.getAttribute("name").equals("Widget.NexaChat.CallControl")) continue;
            NodeList items = style.getElementsByTagName("item");
            for (int j = 0; j < items.getLength(); j++) {
                Element item = (Element) items.item(j);
                callStyle.put(item.getAttribute("name"), item.getTextContent().trim());
            }
        }
        assertEquals("@color/call_control_button_icon_tint", callStyle.get("iconTint"));
        assertEquals("@color/call_control_button_fill_tint", callStyle.get("backgroundTint"));
        assertControlTint("call_control_button_icon_tint", "call_control_disabled_icon",
                "call_control_selected_icon", "call_icon_on_control");
        assertControlTint("call_control_button_fill_tint", "call_control_disabled_background",
                "call_control_selected_background", "call_control_background");
        for (boolean night : new boolean[]{false, true}) {
            Map<String, String> colors = new HashMap<>();
            load(colors, "values");
            if (night) load(colors, "values-night");
            check(colors, "call_icon_on_control", "call_control_background", 4.5);
            check(colors, "call_control_selected_icon", "call_control_selected_background", 4.5);
            check(colors, "call_control_disabled_icon", "call_control_disabled_background", 4.5);
        }
    }

    private static void assertControlTint(String selector, String disabled, String selected,
                                          String normal) throws Exception {
        Path path = Path.of("src/main/res/color", selector + ".xml");
        NodeList states = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(path.toFile()).getElementsByTagName("item");
        assertEquals(3, states.getLength());
        assertEquals("false", ((Element) states.item(0)).getAttribute("android:state_enabled"));
        assertEquals("true", ((Element) states.item(1)).getAttribute("android:state_selected"));
        for (int index = 0; index < states.getLength(); index++) {
            String expected = "@color/" + List.of(disabled, selected, normal).get(index);
            assertEquals(expected, ((Element) states.item(index)).getAttribute("android:color"));
        }
    }

    @Test public void callLabelsRemainLegibleAcrossTheEntireGradient() throws Exception {
        Element gradient = (Element) DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(Path.of("src/main/res/drawable/bg_call_gradient.xml").toFile())
                .getElementsByTagName("gradient").item(0);
        for (boolean night : new boolean[]{false, true}) {
            Map<String, String> colors = new HashMap<>();
            load(colors, "values");
            if (night) load(colors, "values-night");
            for (String endpoint : new String[]{"startColor", "endColor"}) {
                colors.put("gradient", gradient.getAttribute("android:" + endpoint));
                for (String foreground : new String[]{"call_text_primary", "call_text_secondary",
                        "call_text_muted", "call_action_accept_text", "call_action_decline_text"}) {
                    check(colors, foreground, "gradient", 4.5);
                }
            }
        }
    }

    @Test public void avatarInitialsAndControlsRemainLegible() throws Exception {
        for (boolean night : new boolean[]{false, true}) {
            Map<String, String> colors = new HashMap<>();
            load(colors, "values");
            if (night) load(colors, "values-night");
            for (int i = 0; i < 8; i++) {
                check(colors, "call_avatar_fg_" + i, "call_avatar_bg_" + i, 4.5);
            }
            check(colors, "call_icon_on_control", "call_accept_background", 4.5);
            check(colors, "call_icon_on_control", "call_decline_background", 4.5);
            check(colors, "call_icon_on_control", "call_end_background", 4.5);
        }
    }

    /**
     * Night mode selects the whole values-night Theme.NexaChat.Call definition,
     * so its primary/error roles must stay legible on the fixed dark call scene.
     */
    @Test public void callThemeRoleContrastHoldsInDayAndNightConfigurations() throws Exception {
        for (boolean night : new boolean[]{false, true}) {
            Path stylesPath = Path.of("src/main/res",
                    night ? "values-night/styles_call.xml" : "values/styles_call.xml");
            NodeList styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(stylesPath.toFile()).getElementsByTagName("style");
            Map<String, String> theme = new HashMap<>();
            boolean found = false;
            for (int i = 0; i < styles.getLength(); i++) {
                Element style = (Element) styles.item(i);
                if (!style.getAttribute("name").equals("Theme.NexaChat.Call")) continue;
                found = true;
                NodeList items = style.getElementsByTagName("item");
                for (int j = 0; j < items.getLength(); j++) {
                    Element item = (Element) items.item(j);
                    theme.put(item.getAttribute("name"), item.getTextContent().trim());
                }
            }
            assertTrue(stylesPath + " must define Theme.NexaChat.Call", found);
            Map<String, String> colors = new HashMap<>();
            load(colors, "values");
            if (night) load(colors, "values-night");
            for (String[] pair : new String[][]{
                    {"colorPrimary", "colorOnPrimary"},
                    {"colorError", "colorOnError"}}) {
                assertTrue(stylesPath + " " + pair[0] + " must be a color resource",
                        theme.get(pair[0]) != null && theme.get(pair[0]).startsWith("@color/"));
                assertTrue(stylesPath + " " + pair[1] + " must be a color resource",
                        theme.get(pair[1]) != null && theme.get(pair[1]).startsWith("@color/"));
                assertRoleContrast(colors, stylesPath.toString(), pair[0],
                        theme.get(pair[0]).substring("@color/".length()),
                        pair[1], theme.get(pair[1]).substring("@color/".length()));
            }
            for (String surface : new String[]{"nexa_call_surface", "nexa_call_surface_end"}) {
                assertRoleContrast(colors, stylesPath.toString(), "colorPrimary",
                        theme.get("colorPrimary").substring("@color/".length()),
                        surface, surface);
                assertRoleContrast(colors, stylesPath.toString(), "colorError",
                        theme.get("colorError").substring("@color/".length()),
                        surface, surface);
            }
        }
    }

    private static void assertRoleContrast(Map<String, String> colors, String source,
            String foregroundRole, String foregroundToken, String backgroundRole, String backgroundToken) {
        double a = luminance(resolve(colors, foregroundToken));
        double b = luminance(resolve(colors, backgroundToken));
        double ratio = (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
        assertTrue(source + " " + foregroundRole + " (" + foregroundToken + ") on "
                + backgroundRole + " (" + backgroundToken + ") contrast=" + ratio, ratio >= 4.5);
    }

    @Test public void callButtonsDeclareTintInTheAppNamespace() throws Exception {
        for (String layout : new String[]{"layout/activity_call.xml",
                "layout-land/activity_call.xml", "layout/activity_incoming_call.xml",
                "layout/view_call_controls.xml"}) {
            Path path = Path.of("src/main/res", layout);
            if (!Files.exists(path)) continue;
            NodeList buttons = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(path.toFile()).getElementsByTagName(
                            "com.google.android.material.button.MaterialButton");
            for (int i = 0; i < buttons.getLength(); i++) {
                Element button = (Element) buttons.item(i);
                assertTrue(layout + " " + button.getAttribute("android:id")
                                + " must tint via app:backgroundTint",
                        button.getAttribute("android:backgroundTint").isEmpty());
            }
        }
    }

    @Test public void pulseRingColorsComeFromCallTokens() throws Exception {
        String body = new String(Files.readAllBytes(
                Path.of("src/main/res/drawable/bg_call_pulse_ring.xml")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("pulse ring must not hard-code hex colors", !body.contains("#"));
        for (boolean night : new boolean[]{false, true}) {
            Map<String, String> colors = new HashMap<>();
            load(colors, "values");
            if (night) load(colors, "values-night");
            resolve(colors, "call_pulse_ring_stroke");
            resolve(colors, "call_pulse_ring_fill");
        }
    }

    private static void load(Map<String, String> colors, String dir) throws Exception {
        try (var files = Files.list(Path.of("src/main/res", dir))) {
            for (Path path : files.filter(p -> p.toString().endsWith(".xml")).toList()) {
                NodeList entries = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        .parse(path.toFile()).getElementsByTagName("color");
                for (int i = 0; i < entries.getLength(); i++) {
                    Element e = (Element) entries.item(i);
                    colors.put(e.getAttribute("name"), e.getTextContent().trim());
                }
            }
        }
    }

    private static void check(Map<String, String> colors, String fg, String bg, double minimum) {
        double a = luminance(resolve(colors, fg)), b = luminance(resolve(colors, bg));
        double ratio = (Math.max(a,b) + .05) / (Math.min(a,b) + .05);
        assertTrue(fg + " on " + bg + " contrast=" + ratio, ratio >= minimum);
    }
    private static long resolve(Map<String, String> colors, String name) {
        String value = colors.get(name);
        if (value.startsWith("@color/")) return resolve(colors, value.substring(7));
        return Long.parseLong(value.substring(1), 16);
    }
    private static double luminance(long color) {
        double[] rgb = {(color >> 16) & 255, (color >> 8) & 255, color & 255};
        for (int i=0; i<3; i++) {
            double c = rgb[i] / 255;
            rgb[i] = c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
        }
        return .2126 * rgb[0] + .7152 * rgb[1] + .0722 * rgb[2];
    }
}
