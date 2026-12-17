package com.nexachat.rag;

import com.nexachat.summary.SummaryLanguage;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Optional retrieval-side query expansion. A model translates/paraphrases the question and
 * proposes likely in-conversation keywords; the result is used only to broaden lexical
 * retrieval. The original question is always appended so the expansion can only add
 * recall and never removes the terms the caller already searched with.
 */
@FunctionalInterface
interface RagQueryExpansion {

    Optional<Expansion> expand(UUID userId, String question, SummaryLanguage questionLanguage,
                               SummaryLanguage targetLanguage, AskDeadline deadline);

    record Expansion(String translation, List<String> keywords) {
        public Expansion {
            keywords = keywords == null ? List.of() : List.copyOf(keywords);
        }

        String retrievalText(String originalQuestion) {
            StringBuilder text = new StringBuilder();
            append(text, translation);
            for (String keyword : keywords) {
                append(text, keyword);
            }
            append(text, originalQuestion);
            if (text.length() > 800) {
                return text.substring(0, 800);
            }
            return text.toString().strip();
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
