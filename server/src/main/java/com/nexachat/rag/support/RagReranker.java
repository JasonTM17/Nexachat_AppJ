package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.Tokenizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.ScoredMessage;
/**
 * Deterministic cross-signal reranker applied to RRF candidates before
 * answerability gating and MMR selection. Rewards exact contiguous phrase
 * bigrams, query-term coverage, recency within the candidate pool, and
 * explicit update/correction cues when key question terms match.
 */
public final class RagReranker {

    private static final double BASE_WEIGHT = 0.74;
    private static final double MAX_PHRASE_BOOST = 0.08;
    private static final double MAX_COVERAGE_BOOST = 0.06;
    private static final double UPDATE_CUE_BASE = 0.10;
    private static final double UPDATE_CUE_RECENCY = 0.02;
    private static final double GATE_MIN_COVERAGE = 0.45;

    private static final Pattern UPDATE_CUE_PATTERN = Pattern.compile(
            "(?:^| )(?:"
                    + "cap nhat(?: moi)?|doi sang|chuyen sang|chot lai|thuc ra|sua lai|thay doi"
                    + "|update(?:d)?|correction|correct(?:ed)?|changed to|moved to|rescheduled|actually"
                    + ")(?: |$)");

    private RagReranker() {
    }

    public static List<ScoredMessage> rerank(
            List<ScoredMessage> fused, String question, SummaryLanguage language) {
        if (fused == null || fused.size() <= 1 || question == null || question.isBlank()) {
            return fused == null ? List.of() : fused;
        }
        List<String> queryTerms = distinctQueryTerms(question, language);
        if (queryTerms.isEmpty()) {
            return fused;
        }
        List<String> bigrams = buildBigrams(queryTerms);

        long minSeq = Long.MAX_VALUE;
        long maxSeq = Long.MIN_VALUE;
        for (ScoredMessage scored : fused) {
            if (scored.message() == null) {
                continue;
            }
            long seq = scored.message().seq();
            minSeq = Math.min(minSeq, seq);
            maxSeq = Math.max(maxSeq, seq);
        }
        long seqSpan = minSeq <= maxSeq ? (maxSeq - minSeq) : 0L;

        List<ScoredMessage> reranked = new ArrayList<>(fused.size());
        for (ScoredMessage scored : fused) {
            RagMessage message = scored.message();
            if (message == null) {
                continue;
            }
            List<String> msgTokens = Tokenizer.tokenData(message.content()).stream()
                    .map(Tokenizer.Token::folded)
                    .toList();
            Set<String> msgTokenSet = new HashSet<>(msgTokens);
            int hits = 0;
            for (String term : queryTerms) {
                if (msgTokenSet.contains(term)) {
                    hits++;
                }
            }
            double coverage = (double) hits / queryTerms.size();

            String paddedNormalized = msgTokens.isEmpty() ? "" : (" " + String.join(" ", msgTokens) + " ");
            double phraseRatio = 0.0;
            if (!bigrams.isEmpty() && !paddedNormalized.isEmpty()) {
                int bigramHits = 0;
                for (String bigram : bigrams) {
                    if (paddedNormalized.contains(" " + bigram + " ")) {
                        bigramHits++;
                    }
                }
                phraseRatio = (double) bigramHits / bigrams.size();
            }

            double recency = seqSpan > 0 ? (double) (message.seq() - minSeq) / seqSpan : 0.0;
            boolean hasUpdateCue = coverage >= GATE_MIN_COVERAGE
                    && seqSpan > 0
                    && message.seq() > minSeq
                    && !paddedNormalized.isEmpty()
                    && UPDATE_CUE_PATTERN.matcher(paddedNormalized).find();

            double boost = MAX_PHRASE_BOOST * phraseRatio
                    + MAX_COVERAGE_BOOST * coverage
                    + (hasUpdateCue ? (UPDATE_CUE_BASE + UPDATE_CUE_RECENCY * recency) : 0.0);
            double newScore = Math.min(1.0, Math.max(0.0, scored.score() * BASE_WEIGHT + boost));
            reranked.add(new ScoredMessage(message, newScore));
        }

        reranked.sort(Comparator.comparingDouble(ScoredMessage::score).reversed()
                .thenComparingLong(s -> s.message().seq()));
        return List.copyOf(reranked);
    }

    private static List<String> distinctQueryTerms(String question, SummaryLanguage language) {
        List<String> primary = RagQuestionTerms.answerTerms(question, language, Integer.MAX_VALUE, false);
        if (primary.isEmpty()) {
            primary = RagQuestionTerms.contentTerms(question, language);
        }
        return List.copyOf(new LinkedHashSet<>(primary));
    }

    private static List<String> buildBigrams(List<String> terms) {
        if (terms.size() < 2) {
            return List.of();
        }
        List<String> bigrams = new ArrayList<>(terms.size() - 1);
        for (int i = 0; i < terms.size() - 1; i++) {
            bigrams.add(terms.get(i) + " " + terms.get(i + 1));
        }
        return List.copyOf(bigrams);
    }
}
