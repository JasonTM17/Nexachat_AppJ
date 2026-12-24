package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
/**
 * Optional retrieval-side query expansion. A model translates/paraphrases the question and
 * proposes likely in-conversation keywords; the result is used only to broaden lexical
 * retrieval. The original question takes priority over generated terms within
 * the character budget.
 */
@FunctionalInterface
public interface RagQueryExpansion {

    Optional<Expansion> expand(UUID userId, String question, SummaryLanguage questionLanguage,
                               SummaryLanguage targetLanguage, AskDeadline deadline);

    record Expansion(String translation, List<String> keywords) {
        public Expansion {
            keywords = keywords == null ? List.of() : List.copyOf(keywords);
        }

        public String retrievalText(String originalQuestion) {
            StringBuilder text = new StringBuilder();
            append(text, translation);
            for (String keyword : keywords) {
                append(text, keyword);
            }
            String original = originalQuestion == null ? "" : originalQuestion.strip();
            int room = Math.max(0, 800 - original.length() - 1);
            truncate(text, room);
            append(text, original);
            // A rewritten question can include long history terms after the user's input.
            truncate(text, 800);
            return text.toString().strip();
        }

        private static void truncate(StringBuilder text, int limit) {
            if (text.length() > limit) {
                if (limit > 0 && Character.isHighSurrogate(text.charAt(limit - 1))) {
                    limit--;
                }
                text.setLength(limit);
            }
        }

        private static void append(StringBuilder target, String value) {
            if (value == null || value.isBlank()) {
                return;
            }
            if (target.length() > 0) {
                target.append(' ');
            }
            target.append(value.replaceAll("\\s+", " ").strip());
        }
    }
}
