package com.nexachat.rag.support;

import com.nexachat.summary.engine.support.Tokenizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** Question normalization for lexical matching and exact cache keys. */
public final class RagQuestionNormalizer {

    private static final Pattern CONVERSATIONAL_LEAD_IN = Pattern.compile(
            "(?iuU)\\A(?:quick\\s+check|mình\\s+kiểm\\s+tra\\s+lại|kiểm\\s+tra\\s+nhanh)"
                    + "\\s*:\\s*(?=\\p{L})");
    private static final Pattern SHORTHAND_TOKEN = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(j|dc|đc|ko|k|hok|hong|hem|kh|vs|mn|cx|bn|ntn|h)(?![\\p{L}\\p{N}])");
    private static final Map<String, String> SHORTHAND = Map.ofEntries(
            Map.entry("j", "gi"),
            Map.entry("dc", "duoc"),
            Map.entry("đc", "duoc"),
            Map.entry("ko", "khong"),
            Map.entry("k", "khong"),
            Map.entry("hok", "khong"),
            Map.entry("hong", "khong"),
            Map.entry("hem", "khong"),
            Map.entry("kh", "khong"),
            Map.entry("vs", "voi"),
            Map.entry("mn", "moi nguoi"),
            Map.entry("cx", "cung"),
            Map.entry("bn", "bao nhieu"),
            Map.entry("ntn", "nhu the nao"),
            Map.entry("h", "gio"));

    /**
     * Conservative question-scaffolding phrases removed before the semantic cache
     * token skeleton is computed. Content words, entities, numbers, times and
     * negation markers are deliberately never removed.
     */
    private static final Pattern SEMANTIC_POLITE_PHRASE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:vui long|cho toi|cho minh|giup toi|giup minh|"
                    + "please|can you|could you|would you|will you|help me)(?![\\p{L}\\p{N}])");
    private static final Pattern SEMANTIC_SUMMARY_INTENT = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:catch me up|tom tat|tong hop|tong quan|"
                    + "summarize|summary|recap)(?![\\p{L}\\p{N}])");
    private static final Set<String> SEMANTIC_FILLER_TOKENS = Set.of(
            // English articles, polite particles, corpus anchors and generic summary nouns.
            "the", "a", "an", "of", "to", "for", "on", "in", "about", "this", "that",
            "these", "those", "our", "my", "me", "us", "we", "i", "you", "just", "kindly",
            "again", "chat", "conversation", "thread", "group", "main", "key", "content",
            "contents", "points",
            // Vietnamese function words, plural markers and generic conversation/summary nouns.
            "cua", "cuoc", "tro", "chuyen", "noi", "dung", "chinh", "cac", "la", "gi", "ve",
            "trong", "chung", "ta", "nhom", "lai", "nhe", "nay");

    private RagQuestionNormalizer() {
    }

    public static String normalize(String question) {
        String folded = Tokenizer.foldForMatching(question == null ? "" : question);
        return folded.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    public static String withoutConversationalLeadIn(String question) {
        return CONVERSATIONAL_LEAD_IN.matcher(question).replaceFirst("");
    }

    public static String normalizeForCache(String text) {
        // Accents and punctuation can change a request's intent even when its search tokens match.
        return Tokenizer.nfc(text).toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ").strip();
    }

    /**
     * Normalized token skeleton for the semantic answer cache under local lexical
     * embeddings. Accent-folded, case-folded, word-order-insensitive and stripped
     * only of curated question scaffolding/filler tokens. Summary-family verbs are
     * canonicalized to {@code summarize}. Content terms, entities, numbers, time
     * words and negation markers remain distinct so different or contradictory
     * questions never share a skeleton. Returns {@code null} when nothing but
     * filler remains.
     */
    public static String semanticSkeleton(String question) {
        if (question == null || question.isBlank()) {
            return null;
        }
        String folded = normalize(prepareQuestion(question, true));
        folded = SEMANTIC_POLITE_PHRASE.matcher(folded).replaceAll(" ");
        folded = SEMANTIC_SUMMARY_INTENT.matcher(folded).replaceAll(" summarize ");
        TreeSet<String> tokens = new TreeSet<>();
        for (String token : Arrays.asList(folded.split("\\s+"))) {
            if (token.isEmpty() || SEMANTIC_FILLER_TOKENS.contains(token)) {
                continue;
            }
            tokens.add(token);
        }
        return tokens.isEmpty() ? null : String.join(" ", tokens);
    }

    /**
     * Prepares question text for cue/frame extraction: separates lower-to-upper glue
     * ("nàyBuoi" becomes "này Buoi") and then expands conservative chat shorthand.
     */
    public static String prepareQuestion(String question, boolean expandVietnameseShorthand) {
        if (question == null || question.isEmpty()) {
            return "";
        }
        String normalized = Tokenizer.nfc(question);
        int[] codePoints = normalized.codePoints().toArray();
        StringBuilder separated = new StringBuilder(normalized.length() + 8);
        int segmentStart = 0;
        for (int position = 0; position < codePoints.length; position++) {
            int codePoint = codePoints[position];
            if (position > 0 && isGlueBoundary(codePoints, position, segmentStart)) {
                separated.append(' ');
                segmentStart = position;
            }
            separated.appendCodePoint(codePoint);
        }
        String glued = separated.toString();
        return expandVietnameseShorthand ? expandShorthand(glued) : glued;
    }

    private static boolean isGlueBoundary(int[] codePoints, int position, int segmentStart) {
        return Character.isLowerCase(codePoints[position - 1])
                && Character.isUpperCase(codePoints[position])
                && position + 1 < codePoints.length
                && Character.isLowerCase(codePoints[position + 1])
                && position - segmentStart >= 2;
    }

    /**
     * Conservative Vietnamese chat shorthand expansion applied to questions only.
     * Whole tokens are rewritten so ordinary words that merely contain a short
     * abbreviation are never touched.
     */
    public static String expandShorthand(String question) {
        if (question == null || question.isEmpty()) {
            return "";
        }
        Matcher matcher = SHORTHAND_TOKEN.matcher(Tokenizer.nfc(question));
        StringBuilder expanded = new StringBuilder(question.length() + 16);
        while (matcher.find()) {
            String key = Tokenizer.nfc(matcher.group(1)).toLowerCase(Locale.ROOT);
            String replacement = SHORTHAND.get(key);
            matcher.appendReplacement(expanded,
                    Matcher.quoteReplacement(replacement == null ? matcher.group(1) : replacement));
        }
        matcher.appendTail(expanded);
        return expanded.toString();
    }

    /**
     * Tokenizes question/message text, splitting lower-case to upper-case glue
     * ("nàyBuoi" becomes "này", "Buoi") so pasted chip remnants and camel-case
     * identifiers do not hide content terms.
     */
    public static List<Tokenizer.Token> segmentedTokens(String text) {
        List<Tokenizer.Token> result = new ArrayList<>();
        for (Tokenizer.Token token : Tokenizer.tokenData(text)) {
            String original = token.original();
            int[] codePoints = original.codePoints().toArray();
            StringBuilder segment = new StringBuilder();
            for (int position = 0; position < codePoints.length; position++) {
                int codePoint = codePoints[position];
                if (position > 0 && segment.codePointCount(0, segment.length()) >= 2
                        && Character.isLowerCase(codePoints[position - 1])
                        && Character.isUpperCase(codePoint)
                        && position + 1 < codePoints.length
                        && Character.isLowerCase(codePoints[position + 1])) {
                    result.add(new Tokenizer.Token(segment.toString(),
                            Tokenizer.foldForMatching(segment.toString())));
                    segment.setLength(0);
                }
                segment.appendCodePoint(codePoint);
            }
            if (segment.length() > 0) {
                result.add(new Tokenizer.Token(segment.toString(),
                        Tokenizer.foldForMatching(segment.toString())));
            }
        }
        return List.copyOf(result);
    }
}
