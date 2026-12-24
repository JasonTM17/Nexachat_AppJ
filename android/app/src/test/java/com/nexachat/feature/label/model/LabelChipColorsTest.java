package com.nexachat.feature.label.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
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
/** WCAG contrast checks for tonal inline label chips and filter chip accent dots. */
public final class LabelChipColorsTest {

    @Test
    public void everyLabelColorHasReadableTonalChipInLightAndNight() {
        for (boolean night : new boolean[] {false, true}) {
            Map<String, String> colors = loadColors(night);
            int idleSurface = colorValue(resolve("colorSurfaceContainer", colors));
            int checkedSurface = colorValue(resolve("colorPrimaryContainer", colors));
            for (LabelColor label : LabelColor.values()) {
                int raw = label.getBackgroundColor();
                int bg = LabelChipColors.backgroundArgb(raw, night);
                int fg = LabelChipColors.textArgb(raw, night);
                assertEquals(0xFF, (bg >>> 24) & 0xFF);
                assertNotEquals("chip background must be softened, not the raw saturated fill",
                        raw, bg);
                assertTrue("label text contrast for " + label + " night=" + night,
                        LabelChipColors.contrastRatio(fg, bg) >= 4.8d);

                int dot = LabelChipColors.accentDotArgb(raw, night);
                assertTrue("dot vs idle filter pill for " + label + " night=" + night,
                        LabelChipColors.contrastRatio(dot, idleSurface) >= 3.0d);
                assertTrue("dot vs checked filter pill for " + label + " night=" + night,
                        LabelChipColors.contrastRatio(dot, checkedSurface) >= 3.0d);
            }
        }
    }

    @Test
    public void inboxLabelChipsAndFiltersUseSharedTonalRulesWithoutAutoScrollOnSync() throws Exception {
        String adapter = readSource("java/com/nexachat/feature/inbox/adapter/ConversationListAdapter.java");
        int lStart = adapter.indexOf("labelChips.removeAllViews()");
        int lEnd = adapter.indexOf("labelChips.setVisibility(", lStart);
        assertTrue(lStart > 0 && lEnd > lStart);
        String labelBlock = adapter.substring(lStart, lEnd);
        assertTrue(labelBlock.contains("LabelChipColors.backgroundArgb(labelArgb, night)"));
        assertTrue(labelBlock.contains("LabelChipColors.textArgb(labelArgb, night)"));
        assertTrue(labelBlock.contains("chip.setChipStrokeWidth(0f)"));

        String fragment = readSource("java/com/nexachat/feature/inbox/ui/InboxFragment.java");
        int start = fragment.indexOf("private void renderLabelFilters");
        int end = fragment.indexOf("private void showInboxMenu");
        assertTrue(start > 0 && end > start);
        String slice = fragment.substring(start, end);
        assertTrue(slice.contains("InboxFilterChipColourRules.apply(chip"));
        assertTrue(slice.contains("chip.setChipIcon(dot)"));
        assertTrue(slice.contains("chip.setCheckedIconVisible(false)"));
        assertTrue(slice.contains("syncingLabelFilters = true;"));
        assertFalse(slice.contains("brand_on_fill"));
        assertFalse(slice.contains("chip.setTextColor(onFillColor)"));
    }

    private static Map<String, String> loadColors(boolean night) {
        Map<String, String> out = new HashMap<>();
        out.putAll(readColors(new File(locateRes(), "values/colors_nexachat.xml")));
        out.putAll(readColors(new File(locateRes(),
                night ? "values-night/colors_nexachat.xml" : "values/colors_nexachat.xml")));
        return out;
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
