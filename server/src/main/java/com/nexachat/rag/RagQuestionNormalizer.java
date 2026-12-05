package com.nexachat.rag;

import com.nexachat.summary.engine.Tokenizer;

import java.util.Locale;
import java.util.regex.Pattern;

/** Question normalization for lexical matching and exact cache keys. */
public final class RagQuestionNormalizer {

    private static final Pattern CONVERSATIONAL_LEAD_IN = Pattern.compile(
            "(?iuU)\\A(?:quick\\s+check|mình\\s+kiểm\\s+tra\\s+lại|kiểm\\s+tra\\s+nhanh)"
                    + "\\s*:\\s*(?=\\p{L})");

    private RagQuestionNormalizer() {
    }

    public static String normalize(String question) {
        String folded = Tokenizer.foldForMatching(question == null ? "" : question);
        return folded.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    static String withoutConversationalLeadIn(String question) {
        return CONVERSATIONAL_LEAD_IN.matcher(question).replaceFirst("");
    }

    static String normalizeForCache(String text) {
        // Accents and punctuation can change a request's intent even when its search tokens match.
        return Tokenizer.nfc(text).toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ").strip();
    }
}
