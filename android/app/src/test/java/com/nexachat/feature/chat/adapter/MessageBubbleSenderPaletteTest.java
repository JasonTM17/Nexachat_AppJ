package com.nexachat.feature.chat.adapter;

import com.nexachat.R;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
public final class MessageBubbleSenderPaletteTest {
    /** Sender-name slots follow the eight-hue avatar family (indigo..purple). */
    private static final String[] ROLE_NAMES = {
            "sender_indigo",
            "sender_blue",
            "sender_cyan",
            "sender_teal",
            "sender_emerald",
            "sender_amber",
            "sender_rose",
            "sender_purple"
    };

    private static final String[] AVATAR_HUES = {
            "indigo", "blue", "cyan", "teal", "emerald", "amber", "rose", "purple"
    };

    private static final int[] EXPECTED_COLOR_RESOURCES = {
            R.color.sender_indigo,
            R.color.sender_blue,
            R.color.sender_cyan,
            R.color.sender_teal,
            R.color.sender_emerald,
            R.color.sender_amber,
            R.color.sender_rose,
            R.color.sender_purple
    };

    @Test
    public void senderPaletteUsesExistingNonErrorRoles() {
        for (int i = 0; i < EXPECTED_COLOR_RESOURCES.length; i++) {
            assertEquals("palette slot " + i,
                    EXPECTED_COLOR_RESOURCES[i], MessageBubbleBinder.senderNameColorResourceAt(i));
        }
    }

    @Test
    public void everySenderRoleMeetsTextContrastOnIncomingBubbleInBothThemes() throws Exception {
        for (String theme : new String[]{"values", "values-night"}) {
            Map<String, String> colors = themeColors(theme);
            int incomingBubble = parseColor(resolveColor("bubble_other", colors));
            for (String role : ROLE_NAMES) {
                int foreground = parseColor(resolveColor(role, colors));
                double ratio = MessageBubbleBinder.contrastRatio(foreground, incomingBubble);
                assertTrue(theme + " " + role + " contrast=" + ratio, ratio >= 4.5d);
            }
        }
    }

    @Test
    public void senderHuesMirrorTheAvatarPaletteWithDeepDayAndLightNightInk() throws Exception {
        Map<String, String> day = themeColors("values");
        Map<String, String> night = themeColors("values-night");
        for (int i = 0; i < AVATAR_HUES.length; i++) {
            String hue = AVATAR_HUES[i];
            String sender = ROLE_NAMES[i];
            String avatarDay = resolveColor("avatar_" + hue + "_on", day);
            String avatarNight = resolveColor("avatar_" + hue + "_on_dark", night);
            assertEquals("day " + sender + " must reuse the avatar ink",
                    avatarDay.toUpperCase(), resolveColor(sender, day).toUpperCase());
            assertEquals("night " + sender + " must reuse the light avatar ink",
                    avatarNight.toUpperCase(), resolveColor(sender, night).toUpperCase());
            int dayArgb = parseColor(avatarDay);
            int nightArgb = parseColor(avatarNight);
            assertTrue("day " + hue + " ink must stay deep on porcelain bubbles",
                    luminance(dayArgb) < 0.15d);
            assertTrue("night " + hue + " ink must be lighter than the day ink",
                    luminance(nightArgb) > luminance(dayArgb) + 0.40d);
        }
    }

    @Test
    public void legacyMuddySenderHuesAreRetired() throws Exception {
        String day = readText(new File("src/main/res/values/colors_sender.xml"));
        String night = readText(new File("src/main/res/values-night/colors_sender.xml"));
        for (String retired : new String[]{"sender_olive", "sender_bronze", "sender_violet", "sender_green"}) {
            assertFalse("day palette still defines " + retired, day.contains(retired));
            assertFalse("night palette still defines " + retired, night.contains(retired));
        }
        assertEquals("day sender palette defines eight hues",
                8, countColors(day));
        assertEquals("night sender palette defines eight hues",
                8, countColors(night));
    }

    @Test
    public void contrastRatioUsesSrgbRelativeLuminance() {
        assertEquals(21d, MessageBubbleBinder.contrastRatio(0xFFFFFFFF, 0xFF000000), 0.01d);
        assertEquals(1d, MessageBubbleBinder.contrastRatio(0xFF4A2943, 0xFF4A2943), 0.01d);
    }

    private static Map<String, String> themeColors(String theme) throws Exception {
        Map<String, String> colors = readColors(
                new File("src/main/res/" + theme + "/colors_nexachat.xml"));
        colors.putAll(readColors(new File("src/main/res/" + theme + "/colors_sender.xml")));
        colors.putAll(readColors(new File("src/main/res/values/colors_avatar.xml")));
        return colors;
    }

    private static Map<String, String> readColors(File file) throws Exception {
        Map<String, String> colors = new HashMap<>();
        NodeList nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(file).getElementsByTagName("color");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element color = (Element) nodes.item(i);
            colors.put(color.getAttribute("name"), color.getTextContent().trim());
        }
        return colors;
    }

    private static String readText(File file) throws Exception {
        return new String(java.nio.file.Files.readAllBytes(file.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private static int countColors(String xml) {
        int count = 0;
        int index = 0;
        while ((index = xml.indexOf("<color ", index)) >= 0) {
            count++;
            index += 7;
        }
        return count;
    }

    private static String resolveColor(String name, Map<String, String> colors) {
        String value = colors.get(name);
        if (value == null) throw new AssertionError("Missing color " + name);
        if (value.startsWith("@color/")) return resolveColor(value.substring("@color/".length()), colors);
        return value;
    }

    private static int parseColor(String value) {
        String digits = value.substring(1);
        long parsed = Long.parseLong(digits, 16);
        return digits.length() == 6 ? (int) (0xFF000000L | parsed) : (int) parsed;
    }

    private static double luminance(int argb) {
        double red = linear((argb >> 16) & 0xFF);
        double green = linear((argb >> 8) & 0xFF);
        double blue = linear(argb & 0xFF);
        return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
    }

    private static double linear(int channel) {
        double srgb = channel / 255.0d;
        return srgb <= 0.04045d ? srgb / 12.92d : Math.pow((srgb + 0.055d) / 1.055d, 2.4d);
    }
}
