package com.nexachat.feature.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.R;
import com.nexachat.core.ui.theme.AppPalette;
import com.nexachat.data.model.ChatColor;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * App-color swatch grid: swatches preview the live accent palette (deep day
 * colors in light, pastel night colors in dark) and the selected check mark
 * uses the paired on-primary ink so contrast holds in both schemes.
 */
public final class AppPaletteSwatchTest {
    private static final String[] ACCENTS = {
            "PLUM", "INDIGO", "BLUE", "TEAL", "GREEN", "AMBER", "ROSE", "SLATE"};

    @Test
    public void swatchResourcesMatchTheDayAndNightAccentPalette() throws Exception {
        Map<String, String> day = new HashMap<>();
        day.putAll(colors("values/colors_app_accent.xml"));
        day.putAll(colors("values/colors_nexachat.xml"));
        Map<String, String> night = new HashMap<>();
        night.putAll(colors("values-night/colors_app_accent.xml"));
        night.putAll(colors("values-night/colors_nexachat.xml"));

        for (ChatColor color : ChatColor.values()) {
            int resId = AppPalette.swatchColorRes(color);
            String name = colorResourceName(resId);
            // Day swatch == the deep accent that ChatColor already encodes.
            assertEquals(color + " day swatch must match the day accent palette",
                    color.getDayArgb(), parseArgb(day.get(name)));
            // Night swatch differs from the day swatch (pastel palette, not the day color).
            int nightArgb = parseArgb(night.get(name));
            assertTrue(color + " must define a distinct night swatch", nightArgb != color.getDayArgb());
            assertTrue(color + " night swatch must be a light pastel",
                    luminance(nightArgb) > 0.40);
            assertTrue(color + " day swatch must stay deep enough for white ink",
                    luminance(color.getDayArgb()) < 0.24);
        }
    }

    @Test
    public void checkMarkInkKeepsContrastInLightAndDarkSchemes() throws Exception {
        int onRes = AppPalette.swatchOnColorRes();
        assertEquals("check ink is the accent on-primary role", R.color.accent_on_primary, onRes);
        String onName = colorResourceName(onRes);
        int dayInk = parseArgb(colors("values/colors_app_accent.xml").get(onName));
        int nightInk = parseArgb(colors("values-night/colors_app_accent.xml").get(onName));
        assertTrue("day check ink stays light on deep accents", luminance(dayInk) > 0.8);
        assertTrue("night check ink must be dark on pastel accents", luminance(nightInk) < 0.05);

        Map<String, String> dayColors = new HashMap<>();
        dayColors.putAll(colors("values/colors_app_accent.xml"));
        dayColors.putAll(colors("values/colors_nexachat.xml"));
        Map<String, String> nightColors = new HashMap<>();
        nightColors.putAll(colors("values-night/colors_app_accent.xml"));
        nightColors.putAll(colors("values-night/colors_nexachat.xml"));
        for (ChatColor color : ChatColor.values()) {
            String name = colorResourceName(AppPalette.swatchColorRes(color));
            assertTrue(color + " day check contrast",
                    contrast(parseArgb(dayColors.get(name)), dayInk) >= 4.5);
            assertTrue(color + " night check contrast",
                    contrast(parseArgb(nightColors.get(name)), nightInk) >= 4.5);
        }
    }

    @Test
    public void chatColorSwatchesUseNightTintedPaletteAndKeepContrastOnEveryCard() throws Exception {
        Map<String, String> light = resolvedTheme(false);
        Map<String, String> dark = resolvedTheme(true);
        String inkName = colorResourceName(AppPalette.swatchOnColorRes());
        int dayInk = parseArgb(light.get(inkName));
        int nightInk = parseArgb(dark.get(inkName));
        int graphiteCard = parseArgb(dark.get("surface_container_light"));
        int amoledCard = parseArgb(dark.get("amoled_black"));
        int porcelainCard = parseArgb(light.get("surface_light"));
        String[] lightCards = {
                light.get("colorSurfaceContainerLowest"), light.get("accent_background"), light.get("surface_light")};
        String[] darkCards = {
                dark.get("colorSurfaceContainerLowest"), dark.get("amoled_black"), dark.get("accent_background")};

        for (ChatColor color : ChatColor.values()) {
            int resId = AppPalette.swatchColorRes(color);
            String name = colorResourceName(resId);
            int daySwatch = parseArgb(light.get(name));
            int nightSwatch = parseArgb(dark.get(name));
            // Light swatch equals the true day bubble fill; night swatch is the pastel night variant.
            assertEquals(color + " day swatch must equal the day bubble fill",
                    color.getDayArgb(), daySwatch);
            assertEquals("chat bubbles keep the true ChatColor fill at night",
                    color.getNightArgb(), com.nexachat.feature.chat.model.ChatBubbleColors.bubbleArgb(color, true));
            assertTrue(color + " night swatch must not be the raw night bubble fill",
                    nightSwatch != color.getNightArgb());
            assertTrue(color + " night swatch must be a light pastel (lum=" + luminance(nightSwatch) + ")",
                    luminance(nightSwatch) > 0.40);
            // Regression proof: raw night bubble fills failed 3:1 against the graphite card.
            assertTrue(color + " raw night fill would fail non-text contrast",
                    contrast(color.getNightArgb(), graphiteCard) < 3.0);

            for (String card : lightCards) {
                assertTrue(color + " light swatch vs card " + Integer.toHexString(parseArgb(card))
                                + " contrast=" + contrast(daySwatch, parseArgb(card)),
                        contrast(daySwatch, parseArgb(card)) >= 3.0);
            }
            for (String card : darkCards) {
                assertTrue(color + " night swatch vs card " + Integer.toHexString(parseArgb(card))
                                + " contrast=" + contrast(nightSwatch, parseArgb(card)),
                        contrast(nightSwatch, parseArgb(card)) >= 3.0);
            }
            assertTrue(color + " night swatch vs graphite #181A20",
                    contrast(nightSwatch, 0xFF181A20) >= 3.0);
            assertTrue(color + " night swatch vs AMOLED " + Integer.toHexString(amoledCard),
                    contrast(nightSwatch, amoledCard) >= 3.0);
            assertTrue(color + " light swatch vs porcelain " + Integer.toHexString(porcelainCard),
                    contrast(daySwatch, porcelainCard) >= 3.0);
            assertTrue(color + " day check mark contrast " + contrast(daySwatch, dayInk),
                    contrast(daySwatch, dayInk) >= 4.5);
            assertTrue(color + " night check mark contrast " + contrast(nightSwatch, nightInk),
                    contrast(nightSwatch, nightInk) >= 4.5);
        }
    }

    @Test
    public void profileChatColorBindUsesPaletteResourcesNotRawNightBubbleArgb() throws Exception {
        String source = Files.readString(
                locateSource("feature/profile/ui/ProfileFragment.java"), StandardCharsets.UTF_8);
        int start = source.indexOf("private void bindChatColorSwatches(");
        int end = source.indexOf("private void renderChatColorSelection(", start);
        assertTrue("bindChatColorSwatches missing", start >= 0 && end > start);
        String method = source.substring(start, end);
        assertTrue(method.contains("AppPalette.swatchColorRes(color)"));
        assertTrue(method.contains("AppPalette.swatchOnColorRes()"));
        assertTrue(method.contains("setBackgroundTintList("));
        assertTrue(method.contains("setImageTintList("));
        assertFalse("chat-color swatches must not tint with the raw bubble fill",
                method.contains("bubbleArgb("));
        assertFalse("chat-color swatches must not branch on night mode for the fill",
                method.contains("UI_MODE_NIGHT"));
    }

    @Test
    public void nightAccentFileDefinesSecondaryTextAndOutlineRolesExplicitly() throws Exception {
        Map<String, String> day = colors("values/colors_app_accent.xml");
        Map<String, String> night = colors("values-night/colors_app_accent.xml");
        for (String role : new String[]{
                "accent_on_surface_variant", "accent_outline", "accent_outline_variant"}) {
            assertTrue(role + " must define an explicit night value", night.containsKey(role));
            assertFalse(role + " night value must differ from the day fallback",
                    night.get(role).equalsIgnoreCase(day.get(role)));
        }
        int nightSecondary = parseArgb(night.get("accent_on_surface_variant"));
        int nightDivider = parseArgb(night.get("accent_outline_variant"));
        assertTrue("night secondary text must be light on dark accent surfaces",
                luminance(nightSecondary) > 0.50);
        assertTrue("night outline variant must stay dark instead of flipping bright",
                luminance(nightDivider) < 0.15);
        for (String surface : new String[]{"accent_background", "accent_low", "accent_container",
                "accent_high", "accent_highest"}) {
            assertTrue("night secondary text on " + surface,
                    contrast(nightSecondary, parseArgb(night.get(surface))) >= 4.5);
        }
    }

    @Test
    public void profileBindUsesPaletteResourcesNotHardcodedDayArgb() throws Exception {
        String source = Files.readString(
                locateSource("feature/profile/ui/ProfileFragment.java"), StandardCharsets.UTF_8);
        int start = source.indexOf("private void bindAppColorSwatches(");
        int end = source.indexOf("private void renderAppColorSelection(", start);
        assertTrue("bindAppColorSwatches missing", start >= 0 && end > start);
        String method = source.substring(start, end);
        assertTrue(method.contains("AppPalette.swatchColorRes(color)"));
        assertTrue(method.contains("AppPalette.swatchOnColorRes()"));
        assertTrue(method.contains("setImageTintList("));
        assertFalse("app-color swatches must not pin the day ARGB in dark mode",
                method.contains("getDayArgb()"));
    }

    private static String colorResourceName(int resId) throws Exception {
        for (java.lang.reflect.Field field : R.color.class.getFields()) {
            if (field.getInt(null) == resId) {
                return field.getName();
            }
        }
        throw new AssertionError("Unknown color resource id " + resId);
    }

    /** Merges base + night color files and resolves {@code @color/} aliases. */
    private static Map<String, String> resolvedTheme(boolean night) throws Exception {
        Map<String, String> raw = new HashMap<>();
        raw.putAll(colors("values/colors_nexachat.xml"));
        raw.putAll(colors("values/colors_app_accent.xml"));
        raw.putAll(colors("values/colors_amoled.xml"));
        if (night) {
            raw.putAll(colors("values-night/colors_nexachat.xml"));
            raw.putAll(colors("values-night/colors_app_accent.xml"));
        }
        Map<String, String> resolved = new HashMap<>();
        for (String key : raw.keySet()) {
            String value = raw.get(key);
            int guard = 0;
            while (value != null && value.startsWith("@color/") && guard++ < 20) {
                value = raw.get(value.substring("@color/".length()));
            }
            resolved.put(key, value);
        }
        return resolved;
    }

    private static Map<String, String> colors(String relative) throws Exception {
        File file = null;
        for (String base : new String[]{"src/main/res/", "app/src/main/res/", "android/app/src/main/res/"}) {
            File candidate = new File(base + relative);
            if (candidate.isFile()) {
                file = candidate;
                break;
            }
        }
        if (file == null) throw new AssertionError("Missing res/" + relative);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        Document doc = factory.newDocumentBuilder().parse(file);
        Map<String, String> result = new HashMap<>();
        NodeList nodes = doc.getElementsByTagName("color");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            result.put(node.getAttribute("name"), node.getTextContent().trim());
        }
        return result;
    }

    private static Path locateSource(String relativeUnderJava) {
        for (String base : new String[]{
                "src/main/java/com/nexachat/", "app/src/main/java/com/nexachat/",
                "android/app/src/main/java/com/nexachat/"}) {
            Path candidate = Path.of(base + relativeUnderJava);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        throw new AssertionError("Missing source " + relativeUnderJava);
    }

    private static int parseArgb(String hex) {
        if (hex == null) throw new AssertionError("Missing color value");
        String raw = hex.startsWith("#") ? hex.substring(1) : hex;
        if (raw.length() == 6) raw = "FF" + raw;
        return (int) Long.parseLong(raw, 16);
    }

    private static double luminance(int argb) {
        double r = linear(((argb >> 16) & 0xFF) / 255.0);
        double g = linear(((argb >> 8) & 0xFF) / 255.0);
        double b = linear((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linear(double channel) {
        return channel <= 0.03928 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }

    private static double contrast(int first, int second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }
}
