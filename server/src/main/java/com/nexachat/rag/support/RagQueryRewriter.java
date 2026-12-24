package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.Tokenizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import com.nexachat.rag.model.AskPriorTurn;
/**
 * Deterministic query rewriter that resolves anaphoric or ellipses follow-ups
 * against verified prior conversation turns without inventing facts or altering
 * stored receipt strings.
 */
public final class RagQueryRewriter {

    private static final Pattern EN_REFERENTIAL = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:it|that|this|they|them|he|she|his|her|there|same|above|one|ones|what\\s+about|how\\s+about|who\\s+else|and\\s+what|and\\s+where|and\\s+when)(?![\\p{L}\\p{N}])");
    private static final Pattern VI_REFERENTIAL = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:còn|thế|vậy|như\\s+thế|no|nó|do|đó|ay|ấy|nay|này|ho|họ|anh ay|anh ấy|chi ay|chị ấy|cai do|cái đó|viec nay|việc này|viec do|việc đó|nhu vay|như vậy|cho do|chỗ đó)(?![\\p{L}\\p{N}])");

    private RagQueryRewriter() {
    }

    public static String rewrite(String question, List<AskPriorTurn> priorTurns, SummaryLanguage language) {
        if (question == null || question.isBlank() || priorTurns == null || priorTurns.isEmpty()) {
            return question;
        }
        SummaryLanguage effectiveLanguage = language == null ? SummaryLanguage.AUTO : language;
        List<String> currentTerms = RagQuestionTerms.answerTerms(question, effectiveLanguage, 16, false);
        boolean referential = hasReferentialCue(question, effectiveLanguage) || currentTerms.size() <= 2;
        if (!referential) {
            return question;
        }
        Set<String> existing = new LinkedHashSet<>(currentTerms);
        Set<String> additions = new LinkedHashSet<>();
        // Walk prior turns most-recent-first so pronoun resolution prefers the latest entity.
        for (int index = priorTurns.size() - 1; index >= 0 && additions.size() < 6; index--) {
            AskPriorTurn turn = priorTurns.get(index);
            if (turn == null) {
                continue;
            }
            collectSurfaceTerms(turn.question(), effectiveLanguage, existing, additions);
            if (additions.size() < 6) {
                collectSurfaceTerms(turn.answer(), effectiveLanguage, existing, additions);
            }
        }
        if (additions.isEmpty()) {
            return question;
        }
        return question.strip() + " " + String.join(" ", additions);
    }

    private static boolean hasReferentialCue(String question, SummaryLanguage language) {
        String nfc = Tokenizer.nfc(question);
        if (language == SummaryLanguage.VI) {
            return VI_REFERENTIAL.matcher(nfc).find() || EN_REFERENTIAL.matcher(nfc).find();
        }
        return EN_REFERENTIAL.matcher(nfc).find() || VI_REFERENTIAL.matcher(nfc).find();
    }

    private static void collectSurfaceTerms(
            String text,
            SummaryLanguage language,
            Set<String> existingFolded,
            Set<String> additions) {
        if (text == null || text.isBlank()) {
            return;
        }
        List<String> preferred = RagQuestionTerms.answerTerms(text, language, 8, false);
        Set<String> allowedFolded = new LinkedHashSet<>(preferred);
        for (Tokenizer.Token token : Tokenizer.tokenData(text)) {
            if (additions.size() >= 6) {
                break;
            }
            String folded = token.folded();
            if (allowedFolded.contains(folded) && existingFolded.add(folded)) {
                additions.add(token.original());
            }
        }
    }
}
