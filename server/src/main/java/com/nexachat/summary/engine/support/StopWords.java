package com.nexachat.summary.engine.support;

import java.util.Locale;
import java.util.Set;
import com.nexachat.summary.engine.model.SummaryLanguage;
public final class StopWords {
    private static final Set<String> VIETNAMESE = Set.of(
            "va", "la", "cua", "cho", "voi", "trong", "nhom", "minh", "cac", "nhung",
            "duoc", "da", "se", "nay", "do", "nhe", "de", "co", "khong", "dang", "tai",
            "ve", "mot", "ban", "phan", "hom", "roi", "rat", "theo", "neu", "thi",
            "khi", "den", "tu", "tren", "duoi", "giua", "cung", "nhu", "hon", "hay", "em",
            "anh", "chi", "toi", "ta", "no", "vay", "a", "uh", "ok"
    );

    /**
     * Explicit lowercase NFC stopwords checked before diacritic folding so content
     * words like số, ăn, tổ, mẹ, bàn, tư, đá, tài are preserved intact in Vietnamese.
     */
    private static final Set<String> VIETNAMESE_SURFACE = Set.of(
            "và", "là", "của", "cho", "với", "trong", "nhóm", "mình", "các", "những",
            "được", "đã", "sẽ", "này", "đó", "nhé", "để", "có", "không", "đang", "tại",
            "về", "một", "bạn", "phần", "hôm", "rồi", "rất", "theo", "nếu", "thì",
            "khi", "đến", "từ", "trên", "dưới", "giữa", "cùng", "cũng", "như", "hơn", "hay", "em",
            "anh", "chị", "tôi", "ta", "nó", "vậy", "à", "ừ", "ở"
    );

    private static final Set<String> ENGLISH = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "been", "but", "by", "can", "could",
            "did", "do", "does", "for", "from", "had", "has", "have", "he", "her", "here",
            "him", "his", "i", "if", "in", "into", "is", "it", "its", "me", "my", "of", "ok", "on",
            "or", "our", "she", "so", "that", "the", "their", "them", "there", "they", "this",
            "to", "us", "was", "we", "were", "what", "when", "where", "which", "who", "will",
            "with", "would", "you", "your"
    );

    private StopWords() {
    }

    public static boolean contains(String foldedToken, SummaryLanguage language) {
        if (foldedToken == null) {
            return false;
        }
        return switch (language == null ? SummaryLanguage.AUTO : language) {
            case VI -> VIETNAMESE.contains(foldedToken);
            case EN -> ENGLISH.contains(foldedToken);
            case AUTO -> VIETNAMESE.contains(foldedToken) || ENGLISH.contains(foldedToken);
        };
    }

    /**
     * Checks stopword membership before folding away Vietnamese tone marks whenever the
     * surface token carries diacritics, preventing collisions like số->so or ăn->an.
     */
    public static boolean contains(String surfaceToken, String foldedToken, SummaryLanguage language) {
        if (foldedToken == null) {
            return false;
        }
        String surfaceLower = surfaceToken == null ? foldedToken
                : Tokenizer.nfc(surfaceToken).toLowerCase(Locale.ROOT);
        boolean hasDiacritics = !surfaceLower.equals(foldedToken);
        if (hasDiacritics) {
            return VIETNAMESE_SURFACE.contains(surfaceLower);
        }
        return contains(foldedToken, language);
    }

    public static Set<String> vietnamese() {
        return VIETNAMESE;
    }

    public static Set<String> english() {
        return ENGLISH;
    }
}
