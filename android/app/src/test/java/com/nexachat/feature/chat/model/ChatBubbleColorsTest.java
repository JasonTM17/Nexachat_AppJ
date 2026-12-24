package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.data.model.ChatColor;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Rules-level coverage for the chat-color application: the binder routes only
 * the MINE role through the selected palette (PEER and ERROR keep their fixed
 * resources), and the reply-quote tones derived inside an outgoing bubble keep
 * text-level contrast against their own container in both schemes.
 */
public final class ChatBubbleColorsTest {

    @Test
    public void bubbleFillIsTheSelectedVariantForEachScheme() {
        for (ChatColor color : ChatColor.values()) {
            assertEquals(color.name() + " day", color.getDayArgb(),
                    ChatBubbleColors.bubbleArgb(color, false));
            assertEquals(color.name() + " night", color.getNightArgb(),
                    ChatBubbleColors.bubbleArgb(color, true));
        }
    }

    @Test
    public void onlyTheMineRoleReadsTheSelectedColor() throws Exception {
        String source = new String(Files.readAllBytes(locate(
                "src/main/java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java",
                "android/app/src/main/java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java",
                "app/src/main/java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java")));
        int mineBranch = source.indexOf("case MINE:");
        int peerBranch = source.indexOf("case PEER:");
        int errorBranch = source.indexOf("case ERROR:");
        assertTrue("binder must route MINE through ChatBubbleColors", mineBranch > 0);
        assertTrue("PEER branch must exist after MINE", peerBranch > mineBranch);
        assertTrue("ERROR branch must exist", errorBranch > 0);
        String mineBody = source.substring(mineBranch, peerBranch);
        assertTrue("MINE must resolve the selected color",
                mineBody.contains("ChatBubbleColors.bubbleArgb"));
        assertTrue("PEER must keep the fixed incoming resource",
                source.substring(peerBranch).contains("R.color.bubble_other"));
        String errorBody = source.substring(
                errorBranch, Math.min(errorBranch + 300, source.length()));
        assertTrue("ERROR must keep the error container resource",
                errorBody.contains("R.color.colorErrorContainer"));
    }

    @Test
    public void quoteTextKeepsTextContrastOnItsContainerInBothSchemes() {
        for (ChatColor color : ChatColor.values()) {
            for (boolean night : new boolean[] {false, true}) {
                int bubble = ChatBubbleColors.bubbleArgb(color, night);
                int container = ChatBubbleColors.quoteContainerArgb(bubble, night);
                int content = ChatBubbleColors.quoteContentArgb(bubble, night);
                double ratio = contrastRatio(content, container);
                assertTrue(String.format(
                                "%s %s quote text/container: expected >= 4.5:1, was %.2f:1",
                                color.name(), night ? "night" : "day", ratio),
                        ratio >= 4.5);
            }
        }
    }

    @Test
    public void quoteAccentReadsAgainstItsContainerInBothSchemes() {
        for (ChatColor color : ChatColor.values()) {
            for (boolean night : new boolean[] {false, true}) {
                int bubble = ChatBubbleColors.bubbleArgb(color, night);
                int container = ChatBubbleColors.quoteContainerArgb(bubble, night);
                int accent = ChatBubbleColors.quoteAccentArgb(bubble, night);
                double ratio = contrastRatio(accent, container);
                assertTrue(String.format(
                                "%s %s quote accent/container: expected >= 3.0:1, was %.2f:1",
                                color.name(), night ? "night" : "day", ratio),
                        ratio >= 3.0);
            }
        }
    }

    @Test
    public void gradientStartsLighterAndEndsDeeperWhileStayingInTheColorFamily() {
        for (ChatColor color : ChatColor.values()) {
            for (boolean night : new boolean[] {false, true}) {
                int base = ChatBubbleColors.bubbleArgb(color, night);
                int[] stops = ChatBubbleColors.bubbleGradientArgb(color, night);
                assertEquals(2, stops.length);
                assertEquals(ChatBubbleColors.bubbleGradientStartArgb(color, night), stops[0]);
                assertEquals(ChatBubbleColors.bubbleGradientEndArgb(color, night), stops[1]);
                assertEquals("start stop must stay opaque", 0xFF, (stops[0] >>> 24) & 0xFF);
                assertEquals("end stop must stay opaque", 0xFF, (stops[1] >>> 24) & 0xFF);
                String tag = color.name() + (night ? " night" : " day");
                assertTrue(tag + " start must be lighter than the base fill",
                        luminance(stops[0]) > luminance(base));
                assertTrue(tag + " end must be deeper than the base fill",
                        luminance(stops[1]) < luminance(base));
                assertTrue(tag + " start must be visibly lighter than the end",
                        luminance(stops[0]) - luminance(stops[1]) >= 0.01d);
                for (int stop : stops) {
                    assertTrue(tag + " stop must stay in the selected hue family",
                            channelDistance(stop, base) <= 130);
                }
            }
        }
    }

    @Test
    public void everyGradientStopKeepsOutgoingTextAboveAaContrast() throws Exception {
        for (String theme : new String[] {"values", "values-night"}) {
            boolean night = theme.endsWith("-night");
            int outgoingText = parseColor(resolveColor(
                    "chat_bubble_outgoing_text", themeColors(theme)));
            for (ChatColor color : ChatColor.values()) {
                int[] stops = ChatBubbleColors.bubbleGradientArgb(color, night);
                for (int index = 0; index < stops.length; index++) {
                    double ratio = contrastRatio(outgoingText, stops[index]);
                    assertTrue(String.format(
                                    "%s %s stop %d: expected >= 4.5:1, was %.2f:1",
                                    color.name(), theme, index, ratio),
                            ratio >= 4.5d);
                }
                // bubbleArgb stays the back-compat solid base between the two stops.
                double baseRatio = contrastRatio(outgoingText, ChatBubbleColors.bubbleArgb(color, night));
                assertTrue(color.name() + " base contrast", baseRatio >= 4.5d);
            }
        }
    }

    @Test
    public void translucentOutgoingMetaTintStaysLegibleAtTheGradientEnd() throws Exception {
        float metaAlpha = ChatBubbleRules.outgoingMetaAlpha();
        assertTrue("outgoing meta alpha must stay in the subtle 78-85% band",
                metaAlpha >= 0.78f && metaAlpha <= 0.85f);
        for (String theme : new String[] {"values", "values-night"}) {
            boolean night = theme.endsWith("-night");
            int outgoingText = parseColor(resolveColor(
                    "chat_bubble_outgoing_text", themeColors(theme)));
            for (ChatColor color : ChatColor.values()) {
                int end = ChatBubbleColors.bubbleGradientEndArgb(color, night);
                int composite = blendArgb(end, outgoingText, metaAlpha);
                double ratio = contrastRatio(composite, end);
                assertTrue(String.format(
                                "%s %s meta tint at gradient end: expected >= 4.5:1, was %.2f:1",
                                color.name(), theme, ratio),
                        ratio >= 4.5d);
                assertTrue("meta tint must stay translucent, not opaque",
                        composite != outgoingText);
            }
        }
    }

    private static java.util.Map<String, String> themeColors(String theme) throws Exception {
        for (String prefix : new String[] {"src/main/res/", "app/src/main/res/",
                "android/app/src/main/res/", "../app/src/main/res/"}) {
            Path res = Path.of(prefix, theme);
            Path colors = res.resolve("colors_nexachat.xml");
            if (!Files.isRegularFile(colors)) {
                continue;
            }
            java.util.Map<String, String> map = new java.util.HashMap<>();
            readColorFile(colors, map);
            readColorFile(res.resolve("chat_bubble_colors.xml"), map);
            return map;
        }
        throw new IllegalStateException("Could not locate res/" + theme);
    }

    private static void readColorFile(Path file, java.util.Map<String, String> into) throws Exception {
        var nodes = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(file.toFile()).getElementsByTagName("color");
        for (int i = 0; i < nodes.getLength(); i++) {
            var node = (org.w3c.dom.Element) nodes.item(i);
            into.put(node.getAttribute("name"), node.getTextContent().trim());
        }
    }

    private static String resolveColor(String name, java.util.Map<String, String> colors) {
        String value = colors.get(name);
        if (value == null) {
            throw new AssertionError("Missing color " + name);
        }
        return value.startsWith("@color/")
                ? resolveColor(value.substring("@color/".length()), colors) : value;
    }

    private static int parseColor(String value) {
        String digits = value.substring(1);
        long parsed = Long.parseLong(digits, 16);
        return digits.length() == 6 ? (int) (0xFF000000L | parsed) : (int) parsed;
    }

    private static int blendArgb(int under, int over, float overAlpha) {
        float inverse = 1f - overAlpha;
        int red = Math.round(((under >> 16) & 0xFF) * inverse + ((over >> 16) & 0xFF) * overAlpha);
        int green = Math.round(((under >> 8) & 0xFF) * inverse + ((over >> 8) & 0xFF) * overAlpha);
        int blue = Math.round((under & 0xFF) * inverse + (over & 0xFF) * overAlpha);
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    private static int channelDistance(int first, int second) {
        return Math.abs(((first >> 16) & 0xFF) - ((second >> 16) & 0xFF))
                + Math.abs(((first >> 8) & 0xFF) - ((second >> 8) & 0xFF))
                + Math.abs((first & 0xFF) - (second & 0xFF));
    }

    @Test
    public void quoteTonesStayOpaque() {
        for (ChatColor color : ChatColor.values()) {
            for (boolean night : new boolean[] {false, true}) {
                int bubble = ChatBubbleColors.bubbleArgb(color, night);
                assertEquals(0xFF, (ChatBubbleColors.quoteContainerArgb(bubble, night) >>> 24) & 0xFF);
                assertEquals(0xFF, (ChatBubbleColors.quoteAccentArgb(bubble, night) >>> 24) & 0xFF);
                assertEquals(0xFF, (ChatBubbleColors.quoteContentArgb(bubble, night) >>> 24) & 0xFF);
            }
        }
    }

    private static double contrastRatio(int firstArgb, int secondArgb) {
        double bright = Math.max(luminance(firstArgb), luminance(secondArgb));
        double dark = Math.min(luminance(firstArgb), luminance(secondArgb));
        return (bright + 0.05) / (dark + 0.05);
    }

    private static double luminance(int argb) {
        return 0.2126d * channel((argb >> 16) & 0xFF)
                + 0.7152d * channel((argb >> 8) & 0xFF)
                + 0.0722d * channel(argb & 0xFF);
    }

    private static double channel(int value) {
        double srgb = value / 255.0d;
        return srgb <= 0.04045d
                ? srgb / 12.92d
                : Math.pow((srgb + 0.055d) / 1.055d, 2.4d);
    }

    private static Path locate(String... candidates) {
        for (String relative : candidates) {
            Path path = Path.of(relative);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        throw new IllegalStateException("Could not locate MessageBubbleBinder source");
    }
}
