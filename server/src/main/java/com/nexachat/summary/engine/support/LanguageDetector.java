package com.nexachat.summary.engine.support;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.nexachat.summary.engine.model.SummaryLanguage;
import com.nexachat.summary.engine.model.SummaryMessage;
import com.nexachat.summary.engine.model.SummaryWindow;
public final class LanguageDetector {

    private static final Set<String> UNACCENTED_VI_HINTS = Set.of(
            "khong", "cua", "la", "duoc", "nhung", "may", "gio", "ngay", "tuan", "o",
            "dau", "voi", "gi", "nhom", "minh", "nhe", "chua", "nao", "sao", "roi",
            "viec", "nay", "cho", "trong", "va", "co", "den", "tu", "ve", "ai", "hop",
            "phong", "biet", "bao", "luc", "chung", "buoc", "tiep", "quyet", "dinh",
            "tham", "gia", "dien", "ra", "chao", "hoi", "giup", "tim");

    private LanguageDetector() {
    }

    public static SummaryLanguage detect(SummaryWindow window) {
        return detect(window, null);
    }

    public static SummaryLanguage detect(SummaryWindow window, Locale localeHint) {
        int vietnameseScore = 0;
        int englishScore = 0;
        int vietnameseMarks = 0;

        for (SummaryMessage message : window.messages()) {
            if (message == null || message.text() == null) {
                continue;
            }
            String text = Tokenizer.nfc(message.text());
            String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
            vietnameseMarks += (int) decomposed.codePoints()
                    .filter(codePoint -> Character.getType(codePoint) == Character.NON_SPACING_MARK)
                    .count();
            vietnameseMarks += (int) text.codePoints()
                    .filter(codePoint -> codePoint == 'đ' || codePoint == 'Đ')
                    .count();

            List<String> tokens = Tokenizer.tokens(text);
            for (String token : tokens) {
                if (StopWords.vietnamese().contains(token)) {
                    vietnameseScore += 2;
                } else if (UNACCENTED_VI_HINTS.contains(token)) {
                    vietnameseScore += "o".equals(token) ? 1 : 3;
                }
                if (StopWords.english().contains(token)) {
                    englishScore += 2;
                }
            }
        }

        vietnameseScore += vietnameseMarks * 2;
        if (vietnameseScore == 0 && englishScore == 0) {
            if (vietnameseMarks > 0) {
                return SummaryLanguage.VI;
            }
            return isVietnameseLocale(localeHint) ? SummaryLanguage.VI : SummaryLanguage.EN;
        }
        if (vietnameseScore == englishScore) {
            if (vietnameseMarks > 0) {
                return SummaryLanguage.VI;
            }
            return isVietnameseLocale(localeHint) ? SummaryLanguage.VI : SummaryLanguage.EN;
        }
        return vietnameseScore > englishScore ? SummaryLanguage.VI : SummaryLanguage.EN;
    }

    private static boolean isVietnameseLocale(Locale localeHint) {
        return localeHint != null && "vi".equalsIgnoreCase(localeHint.getLanguage());
    }
}
