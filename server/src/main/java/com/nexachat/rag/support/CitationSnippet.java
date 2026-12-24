package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** Formats citation windows without splitting Unicode code points or losing raw offsets. */
public final class CitationSnippet {
    private CitationSnippet() {}

    /** Query-centered snippet; when a span offset is known, center around that exact evidence. */
    public static String forQuestion(String content, String question, int max) {
        return around(content, pivotFor(content, question), max);
    }

    public static String around(String content, int pivot, int max) {
        FoldedContent folded = foldContent(content);
        String text = folded.text();
        int length = text.codePointCount(0, text.length());
        if (length <= max) {
            return text;
        }
        int pivotIndex = folded.indexForRawOffset(pivot);
        int pivotCodePoint = text.codePointCount(0, pivotIndex);
        int startCodePoint = Math.max(0, pivotCodePoint - max / 3);
        startCodePoint = Math.min(startCodePoint, Math.max(0, length - max));
        int endCodePoint = Math.min(length, startCodePoint + max);
        int start = text.offsetByCodePoints(0, startCodePoint);
        int end = text.offsetByCodePoints(0, endCodePoint);
        String snippet = text.substring(start, end);
        if (start > 0) {
            snippet = "…" + snippet;
        }
        if (end < text.length()) {
            snippet = snippet + "…";
        }
        return snippet;
    }

    /**
     * Fold whitespace exactly like the rendered snippet while preserving a raw-to-folded
     * offset map. Extraction and query pivots are raw-content offsets, so the window must
     * account for whitespace removed before the pivot instead of reusing the raw index.
     */
    private static FoldedContent foldContent(String content) {
        String raw = content == null ? "" : content;
        int[] rawToFolded = new int[raw.length() + 1];
        StringBuilder folded = new StringBuilder(raw.length());
        int index = 0;
        while (index < raw.length()) {
            if (isSnippetWhitespace(raw.charAt(index))) {
                rawToFolded[index] = folded.length();
                while (index < raw.length() && isSnippetWhitespace(raw.charAt(index))) {
                    index++;
                    rawToFolded[index] = folded.length() + 1;
                }
                folded.append(' ');
            } else {
                rawToFolded[index] = folded.length();
                folded.append(raw.charAt(index));
                index++;
                rawToFolded[index] = folded.length();
            }
        }
        rawToFolded[raw.length()] = folded.length();

        int leadingTrim = 0;
        while (leadingTrim < folded.length() && folded.charAt(leadingTrim) <= ' ') {
            leadingTrim++;
        }
        int end = folded.length();
        while (end > leadingTrim && folded.charAt(end - 1) <= ' ') {
            end--;
        }
        return new FoldedContent(folded.substring(leadingTrim, end), rawToFolded, leadingTrim);
    }

    /** The whitespace characters matched by the regex {@code \s} in Java. */
    private static boolean isSnippetWhitespace(char current) {
        return current == ' ' || current == '\t' || current == '\n'
                || current == '\u000b' || current == '\f' || current == '\r';
    }

    private static int pivotFor(String content, String question) {
        if (content == null || question == null) {
            return 0;
        }
        int best = -1;
        for (String term : RagQuestionTerms.extract(question, SummaryLanguage.AUTO, 8)) {
            int position = indexOfIgnoreCase(content, term);
            if (position >= 0 && (best < 0 || position < best)) {
                best = position;
            }
        }
        return Math.max(0, best);
    }

    /** Case-insensitive search whose result remains a raw-content UTF-16 offset. */
    private static int indexOfIgnoreCase(String content, String term) {
        if (term == null || term.isEmpty()) {
            return -1;
        }
        Matcher matcher = Pattern.compile(Pattern.quote(term),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(content);
        return matcher.find() ? matcher.start() : -1;
    }

    private record FoldedContent(String text, int[] rawToFolded, int leadingTrim) {

        public int indexForRawOffset(int rawOffset) {
            int clamped = Math.max(0, Math.min(rawOffset, rawToFolded.length - 1));
            int mapped = rawToFolded[clamped] - leadingTrim;
            return Math.max(0, Math.min(mapped, text.length()));
        }
    }
}
