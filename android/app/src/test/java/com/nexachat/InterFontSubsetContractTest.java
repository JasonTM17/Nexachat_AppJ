package com.nexachat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.Test;

/**
 * Guards the packaged Inter variable font against re-bloating.
 *
 * <p>{@code res/font/inter_variable.ttf} is a subset of upstream Inter (SIL OFL 1.1) that keeps
 * Latin + Vietnamese + UI punctuation/symbols, pins {@code opsz=14} and clamps the variable
 * {@code wght} axis to 400..700 (see {@code res/font/inter.xml}). Regenerate it with:
 *
 * <pre>
 * python -m fontTools.subset inter_variable.ttf \
 *   --unicodes="U+0020-007E,U+00A0-024F,U+1E00-1EFF,U+0300-036F,U+2000-206F,U+20A0-20CF,U+2100-214F,U+2190-21FF,U+2200-22FF,U+25A0-25FF,U+2600-26FF,U+2700-27BF" \
 *   --layout-features='*' --name-IDs='*' --name-languages='*' --notdef-outline \
 *   --drop-tables+=DSIG --output-file=inter_subset.ttf
 * python -m fontTools.varLib.instancer inter_subset.ttf opsz=14 wght=400:700 \
 *   -o inter_variable.ttf
 * </pre>
 */
public final class InterFontSubsetContractTest {

    /** Subset font is ~297 KB raw (876 KB upstream). Fail if it creeps past this budget. */
    private static final int MAX_FONT_BYTES = 320_000;
    private static final int MIN_FONT_BYTES = 150_000;

    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern ATTR_VALUE = Pattern.compile("=\"([^\"]*)\"");
    private static final Pattern TEXT_NODE = Pattern.compile(">([^<]*)<");
    private static final Pattern LAYOUT_TEXT_ATTR = Pattern.compile(
            "android:(?:text|hint|contentDescription|tooltipText|title)\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern FONT_WEIGHT = Pattern.compile("android:fontWeight=\"(\\d+)\"");
    private static final Pattern VARIATION_WEIGHT = Pattern.compile("'wght'\\s+(\\d+)");

    /**
     * Non-ASCII symbols rendered by Inter outside string resources: bullet/edited markers and
     * reaction/status glyphs used from Java string literals.
     */
    private static final int[] CODE_LITERAL_SYMBOLS = {
            0x2022, // • bullet
            0x25CF, // ● marker
            0x2600, // ☀
            0x2713, // ✓
            0x2764, // ❤
    };

    @Test
    public void fontStaysWithinSubsetSizeBudget() throws Exception {
        byte[] font = fontBytes();
        assertTrue(
                "inter_variable.ttf is " + font.length + " B; expected <= " + MAX_FONT_BYTES
                        + " B subset (regenerate with the command in the class Javadoc)",
                font.length <= MAX_FONT_BYTES);
        assertTrue(
                "inter_variable.ttf is unexpectedly small (" + font.length + " B)",
                font.length >= MIN_FONT_BYTES);
    }

    @Test
    public void fontShipsOnlyClampedWeightAxis() throws Exception {
        List<Axis> axes = fvarAxes(fontBytes());
        assertEquals("Inter subset must ship exactly one variable axis (opsz pinned): " + axes,
                1, axes.size());
        Axis wght = axes.get(0);
        assertEquals("wght", wght.tag);
        assertEquals("wght min", 400f, wght.min, 0.01f);
        assertEquals("wght default", 400f, wght.defaultValue, 0.01f);
        assertEquals("wght max", 700f, wght.max, 0.01f);
    }

    @Test
    public void fontFamilyConfigStaysInsideWeightRange() throws Exception {
        Path family = mainDir().resolve("res/font/inter.xml");
        assertTrue("missing " + family, Files.isRegularFile(family));
        String xml = new String(Files.readAllBytes(family), StandardCharsets.UTF_8);
        assertTrue("inter.xml must reference @font/inter_variable", xml.contains("@font/inter_variable"));

        Set<Integer> declared = new TreeSet<>(intMatches(FONT_WEIGHT, xml));
        Set<Integer> variation = new TreeSet<>(intMatches(VARIATION_WEIGHT, xml));
        Set<Integer> expected = new TreeSet<>(List.of(400, 500, 600, 700));
        assertEquals("inter.xml fontWeight entries", expected, declared);
        assertEquals("inter.xml fontVariationSettings weights", expected, variation);

        Axis wght = fvarAxes(fontBytes()).get(0);
        for (int weight : declared) {
            assertTrue("inter.xml weight " + weight + " outside font wght axis "
                            + wght.min + ".." + wght.max,
                    weight >= wght.min && weight <= wght.max);
        }
    }

    @Test
    public void fontCoversAllResourceStringCodepoints() throws Exception {
        Set<Integer> covered = cmapCodepoints(fontBytes());

        TreeSet<Integer> missingAscii = new TreeSet<>();
        for (int cp = 0x20; cp <= 0x7E; cp++) {
            if (!covered.contains(cp)) {
                missingAscii.add(cp);
            }
        }
        assertTrue("Inter subset is missing printable ASCII: " + formatCodepoints(missingAscii),
                missingAscii.isEmpty());

        TreeSet<Integer> requiredNonAscii = new TreeSet<>();
        Path res = mainDir().resolve("res");
        try (Stream<Path> paths = Files.walk(res)) {
            paths.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".xml"))
                    .filter(p -> {
                        String rel = res.relativize(p).toString().replace('\\', '/');
                        if (rel.startsWith("values-ja/")
                                || rel.startsWith("values-ko/")
                                || rel.startsWith("values-zh-rCN/")) {
                            return false;
                        }
                        return rel.startsWith("values") || rel.startsWith("layout")
                                || rel.startsWith("drawable") || rel.startsWith("menu")
                                || rel.startsWith("xml/") || rel.startsWith("navigation")
                                || rel.startsWith("anim");
                    })
                    .forEach(p -> {
                        try {
                            collectNonAscii(resourceChars(p), requiredNonAscii);
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    });
        }
        assertTrue("expected to find non-ASCII app string codepoints, found "
                        + requiredNonAscii.size(),
                requiredNonAscii.size() >= 70);

        TreeSet<Integer> missing = new TreeSet<>(requiredNonAscii);
        missing.removeAll(covered);
        // Inter has no CJK glyphs; Android renders ja/ko/zh-rCN text and native language endonyms
        // through the platform CJK fallback font. Every Latin, Vietnamese, Spanish, and UI symbol
        // codepoint across all locale directories remains strictly enforced.
        missing.removeIf(InterFontSubsetContractTest::isCjkSystemFallback);
        assertTrue(
                "Inter subset is missing codepoints used by app resources: "
                        + formatCodepoints(missing),
                missing.isEmpty());
    }

    private static boolean isCjkSystemFallback(int cp) {
        return (cp >= 0x3000 && cp <= 0x30FF) // CJK punctuation, Hiragana, Katakana
                || (cp >= 0x3130 && cp <= 0x318F) // Hangul Compatibility Jamo
                || (cp >= 0x3400 && cp <= 0x4DBF) // CJK Unified Ideographs Extension A
                || (cp >= 0x4E00 && cp <= 0x9FFF) // CJK Unified Ideographs
                || (cp >= 0xAC00 && cp <= 0xD7AF) // Hangul Syllables
                || (cp >= 0xFF00 && cp <= 0xFFEF); // Halfwidth and Fullwidth Forms
    }

    @Test
    public void fontCoversCodeLiteralSymbols() throws Exception {
        Set<Integer> covered = cmapCodepoints(fontBytes());
        TreeSet<Integer> missing = new TreeSet<>();
        for (int cp : CODE_LITERAL_SYMBOLS) {
            if (!covered.contains(cp)) {
                missing.add(cp);
            }
        }
        assertTrue("Inter subset is missing code-literal symbols: " + formatCodepoints(missing),
                missing.isEmpty());
    }

    // ---------------------------------------------------------------------------------------------
    // Resource scanning
    // ---------------------------------------------------------------------------------------------

    private static Set<Character> resourceChars(Path xmlFile) throws IOException {
        String raw = new String(Files.readAllBytes(xmlFile), StandardCharsets.UTF_8);
        String text = COMMENT.matcher(raw).replaceAll("");
        Set<Character> chars = new LinkedHashSet<>();
        String rel = mainDir().resolve("res").relativize(xmlFile).toString().replace('\\', '/');
        if (rel.startsWith("values")) {
            Matcher attrs = ATTR_VALUE.matcher(text);
            while (attrs.find()) {
                addAll(chars, attrs.group(1));
            }
            Matcher nodes = TEXT_NODE.matcher(text);
            while (nodes.find()) {
                addAll(chars, nodes.group(1));
            }
        } else {
            Matcher attrs = LAYOUT_TEXT_ATTR.matcher(text);
            while (attrs.find()) {
                addAll(chars, attrs.group(1));
            }
        }
        return chars;
    }

    private static void addAll(Set<Character> target, String value) {
        for (int i = 0; i < value.length(); i++) {
            target.add(value.charAt(i));
        }
    }

    private static void collectNonAscii(Set<Character> source, Set<Integer> target) {
        for (char c : source) {
            if (c > 0x7E && !isCjkFallbackScript(c)) {
                target.add((int) c);
            }
        }
    }

    /**
     * CJK scripts (used for native language endonyms such as 日本語, 한국어, 简体中文 and CJK
     * locale bundles) are rendered by Android's system fallback font rather than the Inter subset.
     */
    private static boolean isCjkFallbackScript(int cp) {
        return (cp >= 0x3000 && cp <= 0x30FF)
                || (cp >= 0x3400 && cp <= 0x9FFF)
                || (cp >= 0xAC00 && cp <= 0xD7AF)
                || (cp >= 0xFF00 && cp <= 0xFFEF);
    }

    // ---------------------------------------------------------------------------------------------
    // Minimal TrueType parsing (cmap + fvar) so the contract test needs no extra dependency.
    // ---------------------------------------------------------------------------------------------

    private static final class Axis {
        final String tag;
        final float min;
        final float defaultValue;
        final float max;

        Axis(String tag, float min, float defaultValue, float max) {
            this.tag = tag;
            this.min = min;
            this.defaultValue = defaultValue;
            this.max = max;
        }

        @Override
        public String toString() {
            return tag + " " + min + ".." + max + " (default " + defaultValue + ")";
        }
    }

    private static byte[] fontBytes() throws Exception {
        Path font = mainDir().resolve("res/font/inter_variable.ttf");
        assertTrue("missing " + font, Files.isRegularFile(font));
        return Files.readAllBytes(font);
    }

    private static Path mainDir() {
        Path direct = Path.of("src/main");
        if (Files.isDirectory(direct)) {
            return direct;
        }
        Path module = Path.of("android/app/src/main");
        if (Files.isDirectory(module)) {
            return module;
        }
        Path app = Path.of("app/src/main");
        if (Files.isDirectory(app)) {
            return app;
        }
        throw new AssertionError("cannot locate src/main from " + Path.of("").toAbsolutePath());
    }

    private static Map<String, int[]> tableDirectory(byte[] font) {
        int numTables = u16(font, 4);
        Map<String, int[]> tables = new LinkedHashMap<>();
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            String tag = new String(font, record, 4, StandardCharsets.US_ASCII);
            tables.put(tag, new int[] {u32(font, record + 8), u32(font, record + 12)});
        }
        return tables;
    }

    private static List<Axis> fvarAxes(byte[] font) {
        int[] fvar = tableDirectory(font).get("fvar");
        assertNotNull("font has no fvar table (is it still a variable font?)", fvar);
        int base = fvar[0];
        int axesArrayOffset = u16(font, base + 4);
        int axisCount = u16(font, base + 8);
        int axisSize = u16(font, base + 10);
        List<Axis> axes = new ArrayList<>();
        for (int i = 0; i < axisCount; i++) {
            int offset = base + axesArrayOffset + i * axisSize;
            String tag = new String(font, offset, 4, StandardCharsets.US_ASCII);
            axes.add(new Axis(tag, fixed(font, offset + 4), fixed(font, offset + 8),
                    fixed(font, offset + 12)));
        }
        return axes;
    }

    private static Set<Integer> cmapCodepoints(byte[] font) {
        int[] cmap = tableDirectory(font).get("cmap");
        assertNotNull("font has no cmap table", cmap);
        int base = cmap[0];
        int numTables = u16(font, base + 2);
        int format4 = -1;
        int format12 = -1;
        for (int i = 0; i < numTables; i++) {
            int record = base + 4 + i * 8;
            int platform = u16(font, record);
            int encoding = u16(font, record + 2);
            int offset = base + u32(font, record + 4);
            int format = u16(font, offset);
            if (format == 12 && (platform == 3 && encoding == 10 || platform == 0)) {
                format12 = offset;
            } else if (format == 4 && (platform == 3 && encoding == 1 || platform == 0)) {
                if (format4 == -1 || platform == 3) {
                    format4 = offset;
                }
            }
        }
        assertTrue("font has no Unicode cmap subtable", format4 != -1 || format12 != -1);
        Set<Integer> covered = new TreeSet<>();
        if (format4 != -1) {
            parseCmapFormat4(font, format4, covered);
        }
        if (format12 != -1) {
            parseCmapFormat12(font, format12, covered);
        }
        return covered;
    }

    private static void parseCmapFormat4(byte[] font, int base, Set<Integer> covered) {
        int segCount = u16(font, base + 6) / 2;
        int endCodes = base + 14;
        int startCodes = endCodes + segCount * 2 + 2;
        int idDeltas = startCodes + segCount * 2;
        int idRangeOffsets = idDeltas + segCount * 2;
        for (int i = 0; i < segCount; i++) {
            int start = u16(font, startCodes + i * 2);
            int end = u16(font, endCodes + i * 2);
            int delta = (short) u16(font, idDeltas + i * 2);
            int rangeOffsetPos = idRangeOffsets + i * 2;
            int rangeOffset = u16(font, rangeOffsetPos);
            for (int cp = start; cp <= end && cp != 0xFFFF; cp++) {
                int glyph;
                if (rangeOffset == 0) {
                    glyph = (cp + delta) & 0xFFFF;
                } else {
                    int glyphPos = rangeOffsetPos + rangeOffset + (cp - start) * 2;
                    if (glyphPos + 2 > font.length) {
                        continue;
                    }
                    int raw = u16(font, glyphPos);
                    glyph = raw == 0 ? 0 : (raw + delta) & 0xFFFF;
                }
                if (glyph != 0) {
                    covered.add(cp);
                }
            }
        }
    }

    private static void parseCmapFormat12(byte[] font, int base, Set<Integer> covered) {
        long groups = u32(font, base + 12) & 0xFFFFFFFFL;
        for (long g = 0; g < groups; g++) {
            int record = base + 16 + (int) g * 12;
            long start = u32(font, record) & 0xFFFFFFFFL;
            long end = u32(font, record + 4) & 0xFFFFFFFFL;
            for (long cp = start; cp <= end; cp++) {
                covered.add((int) cp);
            }
        }
    }

    private static List<Integer> intMatches(Pattern pattern, String text) {
        List<Integer> values = new ArrayList<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            values.add(Integer.parseInt(matcher.group(1)));
        }
        return values;
    }

    private static String formatCodepoints(Set<Integer> codepoints) {
        StringBuilder out = new StringBuilder();
        for (int cp : codepoints) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(String.format("U+%04X", cp));
        }
        return out.toString();
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static int u32(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24)
                | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }

    private static float fixed(byte[] data, int offset) {
        return u32(data, offset) / 65536f;
    }
}
