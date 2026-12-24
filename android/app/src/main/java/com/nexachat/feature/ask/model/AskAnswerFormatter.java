package com.nexachat.feature.ask.model;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.feature.ask.dto.AskProvenance;
import com.nexachat.feature.ask.dto.AskResponse;
/**
 * Pure text formatter for ask answers. Splits server answers into paragraphs and bullet rows
 * while keeping the original text for plain single-paragraph answers. Inline citation markers
 * such as {@code [1]} resolve to zero-based citation indexes only when a matching citation
 * exists; otherwise they stay plain text.
 */
public final class AskAnswerFormatter {
    public enum BlockKind { PARAGRAPH, BULLET }

    public enum ProvenanceKind { AI, EXTRACTIVE, CACHE_AI, CACHE_EXTRACTIVE, CACHE }

    /** One text run inside a block; {@code citationIndex} is -1 for plain text. */
    public record Segment(String text, int citationIndex) {
        public boolean isCitation() {
            return citationIndex >= 0;
        }
    }

    public record Block(BlockKind kind, String text, List<Segment> segments) {
        public Block {
            segments = segments == null ? List.of() : List.copyOf(segments);
        }

        public boolean hasCitations() {
            for (Segment segment : segments) {
                if (segment.isCitation()) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Pattern INLINE_MARKER = Pattern.compile("\\[(\\d{1,3})\\]");

    private AskAnswerFormatter() {
    }

    /**
     * True when the answer is one plain paragraph with no bullets and no resolvable inline
     * citation markers, so callers can keep rendering it in the original answer TextView.
     */
    public static boolean isPlainSingleParagraph(@Nullable String answer, int citationCount) {
        if (answer == null) {
            return true;
        }
        String normalized = normalizeNewlines(answer);
        String trimmed = normalized.trim();
        if (trimmed.isEmpty()) {
            return true;
        }
        if (trimmed.indexOf('\n') >= 0) {
            return false;
        }
        String line = normalizeLine(trimmed);
        if (line.isEmpty() || isBulletLine(line)) {
            return false;
        }
        return citationCount <= 0 || !hasValidMarker(line, citationCount);
    }

    /** Parses an answer into display blocks; blank lines and empty bullets are dropped. */
    public static List<Block> parse(@Nullable String answer, int citationCount) {
        if (answer == null) {
            return List.of();
        }
        String normalized = normalizeNewlines(answer);
        String[] lines = normalized.split("\n", -1);
        int safeCitations = Math.max(0, citationCount);
        List<Block> blocks = new ArrayList<>();
        for (String rawLine : lines) {
            String line = normalizeLine(rawLine);
            if (line.isEmpty()) {
                continue;
            }
            BlockKind kind = BlockKind.PARAGRAPH;
            String content = line;
            if (isBulletLine(line)) {
                kind = BlockKind.BULLET;
                content = stripBullet(line);
                if (content.isEmpty()) {
                    continue;
                }
            }
            blocks.add(new Block(kind, content, segments(content, safeCitations)));
        }
        return Collections.unmodifiableList(blocks);
    }

    /**
     * Resolves the always-visible provenance label for an answer. Cached answers report their
     * original mode when the server supplies {@code provenance.originMode} or a cache type.
     */
    public static ProvenanceKind provenanceKind(@Nullable AskResponse response) {
        if (response == null) {
            return ProvenanceKind.AI;
        }
        AskProvenance provenance = response.getProvenance();
        String mode = normalizedUpper(response.getMode());
        boolean cached = "CACHE".equals(mode)
                || (provenance != null && provenance.getCacheType() != null
                        && !provenance.getCacheType().isBlank());
        if (cached) {
            String origin = provenance == null ? null : normalizedUpper(provenance.getOriginMode());
            if ("LLM".equals(origin) || (origin == null && "LLM".equals(mode))) {
                return ProvenanceKind.CACHE_AI;
            }
            if ("EXTRACTIVE".equals(origin) || (origin == null && "EXTRACTIVE".equals(mode))) {
                return ProvenanceKind.CACHE_EXTRACTIVE;
            }
            return ProvenanceKind.CACHE;
        }
        if ("EXTRACTIVE".equals(mode)) {
            return ProvenanceKind.EXTRACTIVE;
        }
        return ProvenanceKind.AI;
    }

    private static String normalizedUpper(@Nullable String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeNewlines(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String normalizeLine(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        boolean pendingSpace = false;
        for (int index = 0; index < raw.length(); index++) {
            char value = raw.charAt(index);
            if (Character.isWhitespace(value) || Character.isSpaceChar(value)) {
                if (out.length() > 0) {
                    pendingSpace = true;
                }
            } else if (!Character.isISOControl(value)) {
                if (pendingSpace) {
                    out.append(' ');
                    pendingSpace = false;
                }
                out.append(value);
            }
        }
        return out.toString();
    }

    private static boolean isBulletLine(String line) {
        return line.startsWith("•") || line.startsWith("- ") || line.startsWith("* ");
    }

    private static String stripBullet(String line) {
        if (line.startsWith("•")) {
            return line.substring(1).trim();
        }
        return line.substring(2).trim();
    }

    private static boolean hasValidMarker(String text, int citationCount) {
        Matcher matcher = INLINE_MARKER.matcher(text);
        while (matcher.find()) {
            int number = parseMarker(matcher.group(1));
            if (number >= 1 && number <= citationCount) {
                return true;
            }
        }
        return false;
    }

    private static List<Segment> segments(String text, int citationCount) {
        if (citationCount <= 0) {
            return List.of(new Segment(text, -1));
        }
        Matcher matcher = INLINE_MARKER.matcher(text);
        List<Segment> result = new ArrayList<>();
        int plainStart = 0;
        while (matcher.find()) {
            int number = parseMarker(matcher.group(1));
            if (number < 1 || number > citationCount) {
                continue;
            }
            if (matcher.start() > plainStart) {
                result.add(new Segment(text.substring(plainStart, matcher.start()), -1));
            }
            result.add(new Segment(matcher.group(0), number - 1));
            plainStart = matcher.end();
        }
        if (plainStart < text.length()) {
            result.add(new Segment(text.substring(plainStart), -1));
        }
        if (result.isEmpty()) {
            result.add(new Segment(text, -1));
        }
        return Collections.unmodifiableList(result);
    }

    private static int parseMarker(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }
}
