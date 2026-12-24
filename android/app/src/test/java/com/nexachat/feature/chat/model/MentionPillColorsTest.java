package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import com.nexachat.data.model.ChatColor;
/** Contrast and source contracts for mention pills inside chat bubbles. */
public final class MentionPillColorsTest {

    @Test
    public void outgoingPillKeepsContrastAndSeparationForEveryChatColorAndScheme() {
        for (boolean night : new boolean[] {false, true}) {
            Map<String, String> colors = loadSchemeColors(night);
            int outgoingText = colorValue(resolve("chat_bubble_outgoing_text", colors));
            for (ChatColor color : ChatColor.values()) {
                int lighterStop = ChatBubbleColors.bubbleGradientStartArgb(color, night);
                int pill = MentionPillColors.outgoingPillBackground(lighterStop, outgoingText);
                assertEquals("pill must be opaque", 0xFF, (pill >>> 24) & 0xFF);
                assertTrue("outgoing text contrast for " + color + " night=" + night + " = "
                                + MentionPillColors.contrastRatio(pill, outgoingText),
                        MentionPillColors.contrastRatio(pill, outgoingText) >= 4.8d);
                assertTrue("pill separates from lighter bubble stop for " + color + " night=" + night,
                        MentionPillColors.contrastRatio(lighterStop, pill) >= 1.18d);
            }
        }
    }

    @Test
    public void selfMentionPillSeparatesFromIncomingBubbleAndMeetsWcagAa() {
        for (boolean night : new boolean[] {false, true}) {
            Map<String, String> colors = loadSchemeColors(night);
            int primary = colorValue(resolve("colorPrimary", colors));
            int onPrimary = colorValue(resolve("colorOnPrimary", colors));
            int bubbleOther = colorValue(resolve("bubble_other", colors));
            int secondaryContainer = colorValue(resolve("colorSecondaryContainer", colors));

            int pillBg = MentionPillColors.selfPillBackground(primary);
            int pillFg = MentionPillColors.selfPillForeground(onPrimary);
            assertTrue(MentionPillColors.contrastRatio(pillBg, pillFg) >= 4.5d);
            assertTrue("self mention pill must stand out from base bubble fill (night=" + night + ")",
                    MentionPillColors.contrastRatio(pillBg, bubbleOther) >= 3.0d);
            assertTrue("self mention pill must stand out from mentioned bubble tint (night=" + night + ")",
                    MentionPillColors.contrastRatio(pillBg, secondaryContainer) >= 3.0d);
        }
    }

    @Test
    public void otherMentionTextMeetsAaAndFallsBackForLowContrastAccent() {
        for (boolean night : new boolean[] {false, true}) {
            Map<String, String> colors = loadSchemeColors(night);
            int primary = colorValue(resolve("colorPrimary", colors));
            int onSurface = colorValue(resolve("colorOnSurface", colors));
            int bubbleOther = colorValue(resolve("bubble_other", colors));
            int secondaryContainer = colorValue(resolve("colorSecondaryContainer", colors));
            int fg = MentionPillColors.otherMentionText(primary, onSurface, bubbleOther);
            assertTrue(MentionPillColors.contrastRatio(fg, bubbleOther) >= 4.5d);
            assertTrue(MentionPillColors.contrastRatio(fg, secondaryContainer) >= 4.5d);
        }
        assertEquals(0xFF29232B,
                MentionPillColors.otherMentionText(0xFFEDE3EA, 0xFF29232B, 0xFFF5DCEC));
    }

    @Test
    public void binderUsesRoundedPillsWithoutBlockSpansOrWholeBubbleTextRecolor() throws Exception {
        String source = readSource("java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java");
        int start = source.indexOf("private void applyMentionHighlights");
        int end = source.indexOf("static boolean shouldHighlightMentionBubble");
        assertTrue(start > 0 && end > start);
        String slice = source.substring(start, end);

        assertTrue(slice.contains("addBubblePill("));
        assertTrue(slice.contains("new RoundedMentionSpan("));
        assertTrue(slice.contains("MentionPillColors."));
        assertTrue(slice.contains("new SpannableString(content)"));
        assertFalse(slice.contains("BackgroundColorSpan"));
        assertFalse(slice.contains("colorTertiaryContainer"));
        assertFalse(slice.contains("body.setTextColor("));
        assertFalse(slice.contains("new SpannableString(body.getText())"));
    }

    private static Map<String, String> loadSchemeColors(boolean night) {
        File valuesDir = new File(locateRes(), night ? "values-night" : "values");
        Map<String, String> colors = new HashMap<>();
        colors.putAll(readColors(new File(locateRes(), "values/colors_nexachat.xml")));
        colors.putAll(readColors(new File(locateRes(), "values/chat_bubble_colors.xml")));
        colors.putAll(readColors(new File(valuesDir, "colors_nexachat.xml")));
        colors.putAll(readColors(new File(valuesDir, "chat_bubble_colors.xml")));
        return colors;
    }

    private static Map<String, String> readColors(File file) {
        Map<String, String> out = new HashMap<>();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            Document doc = factory.newDocumentBuilder().parse(file);
            NodeList nodes = doc.getElementsByTagName("color");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element el = (Element) nodes.item(i);
                out.put(el.getAttribute("name"), el.getTextContent().trim());
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading " + file, e);
        }
    }

    private static String resolve(String name, Map<String, String> colors) {
        String value = colors.get(name);
        for (int depth = 0; depth < 8 && value != null && value.startsWith("@color/"); depth++) {
            value = colors.get(value.substring("@color/".length()));
        }
        if (value == null) throw new AssertionError("Missing color " + name);
        return value;
    }

    private static int colorValue(String hex) {
        return (int) Long.parseLong(hex.substring(1), 16);
    }

    private static File locateRes() {
        for (String path : List.of("src/main/res", "app/src/main/res", "android/app/src/main/res")) {
            File dir = new File(path);
            if (dir.isDirectory()) return dir;
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    private static String readSource(String relative) throws Exception {
        for (String base : List.of("src/main/", "app/src/main/", "android/app/src/main/")) {
            File f = new File(base + relative);
            if (f.isFile()) {
                return Files.readString(f.toPath(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            }
        }
        throw new AssertionError("Missing source " + relative);
    }
}
