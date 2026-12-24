package com.nexachat.summary.llm.support;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryMessage;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
public final class LanguageCheck {

    private static final Pattern REDACTED_PLACEHOLDER = Pattern.compile("\\[REDACTED_[A-Z_]+]");
    private static final Set<String> VIETNAMESE_HINTS = Set.of(
            "va", "la", "cua", "trong", "da", "se", "khong", "cho", "voi", "cac", "nhung", "mot",
            "ban", "toi", "nhom", "thi", "de", "can", "lam", "co", "ngay", "mai", "viec", "chua",
            "theo", "ve", "duoc", "phai", "nha", "minh", "anh", "chi", "em", "hom", "nay", "bao",
            // Common unaccented Vietnamese words so short diacritic-free answers
            // ("Hoi truong A.", "Phong 402") still read as Vietnamese, not foreign.
            "hoi", "truong", "tai", "dien", "buoi", "trinh", "gio", "luc", "dau", "phong", "hop",
            "moi", "cuoc");
    private static final Set<String> ENGLISH_HINTS = Set.of(
            "the", "a", "an", "and", "or", "of", "to", "in", "is", "are", "was", "were", "with",
            "for", "on", "by", "we", "you", "they", "will", "can", "should", "need", "our", "that",
            "this", "it", "from", "about", "has", "have", "not", "as", "at", "be", "their",
            "check", "now", "please", "today", "tomorrow", "yesterday", "when", "where", "what",
            "why", "how", "which", "who", "while", "until", "during", "before", "after", "between",
            "without", "because", "still", "already", "also", "only", "here", "there", "both",
            "each", "more", "most", "some", "would", "could", "might", "must", "been", "being",
            "using", "updated", "scheduled", "confirmed", "approved", "deadline", "meeting", "budget",
            "safe", "answer", "answered", "summary", "overview", "fallback", "local", "tier",
            "primary", "secondary", "cloud", "late", "unused");

    private LanguageCheck() {
    }

    public static SummaryLanguage detect(List<SummaryMessage> messages) {
        Signals signals = new Signals();
        if (messages != null) {
            messages.stream().filter(message -> message != null).map(SummaryMessage::text)
                    .filter(text -> text != null).forEach(signals::add);
        }
        return signals.detected();
    }

    public static boolean matches(String text, SummaryLanguage language) {
        if (text == null || text.isBlank()) {
            return false;
        }
        Signals signals = new Signals();
        signals.add(text);
        if (signals.letters == 0) {
            return signals.digits > 0;
        }
        // Only genuinely language-neutral short tokens (containing digits/codes like "Room A302",
        // "14:30 UTC", "v2.4.1", or proper names/acronyms like "Alice", "Nguyen Van A") bypass strict
        // function-word checks; multi-word foreign lowercase prose ("Tomorrow morning", "Phong hop moi") must not.
        // Proper names keep their native spelling in any language ("Homestay Đồi Thông" is a correct
        // English answer too), so diacritic marks on capitalized short tokens are orthography, not
        // language evidence; only function-word hints decide here.
        boolean shortNeutral = signals.wordCount > 0 && signals.wordCount < 4
                && (signals.digits > 0 || signals.allTokensCapitalizedOrAcronym);
        if (shortNeutral) {
            if (language == SummaryLanguage.VI) {
                return signals.englishScore == 0 || signals.vietnameseHintScore >= signals.englishScore;
            }
            if (language == SummaryLanguage.EN) {
                return signals.vietnameseHintScore == 0 || signals.englishScore >= signals.vietnameseHintScore;
            }
        }
        // Function words decide. For Vietnamese, diacritics are decisive evidence even
        // when a short venue answer contains an English-looking single-letter label
        // ("Hội trường A.", "Tại hội trường A."), while pure English prose still scores
        // more English function words than Vietnamese marks. For English answers,
        // diacritic marks only break ties between hint-free texts: grounded answers
        // quote proper nouns verbatim from the source messages ("We are staying at the
        // homestay Đồi Thông."), so their marks are orthography of quoted names.
        boolean hintless = signals.vietnameseHintScore == 0 && signals.englishScore == 0;
        int vietnameseEvidence = language == SummaryLanguage.VI
                ? signals.vietnameseHintScore + signals.vietnameseMarks * 2
                : signals.vietnameseHintScore + (hintless ? signals.vietnameseMarks * 2 : 0);
        if (language == SummaryLanguage.VI) {
            return vietnameseEvidence > 0 && vietnameseEvidence >= signals.englishScore;
        }
        return language == SummaryLanguage.EN
                && signals.englishScore > 0
                && signals.englishScore > vietnameseEvidence;
    }

    private static final class Signals {
        private int vietnameseScore;
        private int vietnameseHintScore;
        private int englishScore;
        private int vietnameseMarks;
        private int letters;
        private int digits;
        private int wordCount;
        private boolean allTokensCapitalizedOrAcronym = true;

        private void add(String rawText) {
            String text = REDACTED_PLACEHOLDER.matcher(rawText).replaceAll(" ");
            String normalized = Normalizer.normalize(text, Normalizer.Form.NFD);
            int addedMarks = (int) normalized.codePoints()
                    .filter(codePoint -> Character.getType(codePoint) == Character.NON_SPACING_MARK)
                    .count();
            addedMarks += (int) text.codePoints().filter(codePoint -> codePoint == 'đ' || codePoint == 'Đ').count();
            vietnameseMarks += addedMarks;
            letters += (int) text.codePoints().filter(Character::isLetter).count();
            digits += (int) text.codePoints().filter(Character::isDigit).count();
            for (String rawToken : text.split("[^\\p{L}\\p{N}]+")) {
                if (!rawToken.isBlank()) {
                    wordCount++;
                    int firstCp = rawToken.codePointAt(0);
                    if (Character.isLetter(firstCp) && !Character.isUpperCase(firstCp)) {
                        allTokensCapitalizedOrAcronym = false;
                    }
                }
            }
            for (String token : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
                if (token.isBlank()) {
                    continue;
                }
                String folded = Normalizer.normalize(token, Normalizer.Form.NFD)
                        .replaceAll("\\p{M}+", "").replace('đ', 'd');
                if (VIETNAMESE_HINTS.contains(folded)) {
                    vietnameseScore += 2;
                    vietnameseHintScore += 2;
                }
                if (ENGLISH_HINTS.contains(token)) {
                    englishScore += 2;
                }
            }
            vietnameseScore += addedMarks * 2;
        }

        private SummaryLanguage detected() {
            if (vietnameseScore == englishScore) {
                return vietnameseMarks > 0 ? SummaryLanguage.VI : SummaryLanguage.EN;
            }
            return vietnameseScore > englishScore ? SummaryLanguage.VI : SummaryLanguage.EN;
        }
    }
}
