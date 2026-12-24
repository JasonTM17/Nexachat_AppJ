package com.nexachat.rag.model;

import com.nexachat.summary.model.SummaryLanguage;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.nexachat.rag.support.RagQuestionTerms;
/** Per-question lexical matching shared by single statements and two-message windows. */
public record RagTermCoverage(SummaryLanguage language, List<String> questionTerms,
                       boolean openingLocation, boolean seatingCapacity, boolean shortFuzzy) {
    public RagTermCoverage {
        questionTerms = List.copyOf(questionTerms);
    }

    public boolean graded(String text, UUID messageA, UUID messageB, double threshold,
                   Map<UUID, Set<String>> messageTermMap) {
        Set<String> messageTerms = new HashSet<>(RagQuestionTerms.contentTerms(text, language));
        int matched = 0;
        int unmatchedElsewhere = 0;
        int unmatchedAbsent = 0;
        for (String term : questionTerms) {
            if (matches(messageTerms, term)) {
                matched++;
            } else {
                boolean presentInOtherMessage = false;
                for (Map.Entry<UUID, Set<String>> entry : messageTermMap.entrySet()) {
                    UUID otherId = entry.getKey();
                    if (otherId.equals(messageA) || otherId.equals(messageB)) {
                        continue;
                    }
                    if (containsMatchingTerm(entry.getValue(), term, shortFuzzy)) {
                        presentInOtherMessage = true;
                        break;
                    }
                }
                if (presentInOtherMessage) {
                    unmatchedElsewhere++;
                } else {
                    unmatchedAbsent++;
                }
            }
        }
        return matched >= Math.min(2, questionTerms.size())
                && (double) matched / questionTerms.size() + 1.0e-7 >= threshold
                && unmatchedElsewhere == 0
                && unmatchedAbsent <= 1;
    }

    public boolean covers(String text, double requiredCoverage) {
        Set<String> messageTerms = new HashSet<>(RagQuestionTerms.contentTerms(text, language));
        int matched = 0;
        for (String term : questionTerms) {
            if (matches(messageTerms, term)) {
                matched++;
            }
        }
        return (double) matched / questionTerms.size() + 0.0000001 >= requiredCoverage;
    }

    private boolean matches(Set<String> messageTerms, String term) {
        return containsMatchingTerm(messageTerms, term, shortFuzzy)
                || openingLocation && term.equals("open") && messageTerms.contains("opens")
                || seatingCapacity && term.equals("seat") && messageTerms.contains("seats");
    }

    public static boolean containsMatchingTerm(
            Set<String> messageTerms, String questionTerm, boolean shortFuzzy) {
        if (messageTerms.contains(questionTerm)) {
            return true;
        }
        if (questionTerm.length() < 5) {
            if (!shortFuzzy || questionTerm.length() < 3) {
                return false;
            }
            for (String messageTerm : messageTerms) {
                if (messageTerm.length() >= 3 && messageTerm.length() <= 5
                        && (isAdjacentTransposition(questionTerm, messageTerm)
                            || isCollapsedRepeatedChar(questionTerm, messageTerm))) {
                    return true;
                }
            }
            return false;
        }
        for (String messageTerm : messageTerms) {
            if (messageTerm.length() < 5) {
                continue;
            }
            if (Math.abs(messageTerm.length() - questionTerm.length()) <= 3
                    && (messageTerm.startsWith(questionTerm) || questionTerm.startsWith(messageTerm))) {
                return true;
            }
            int maximumDistance = questionTerm.length() >= 8 ? 2 : 1;
            if (Math.abs(messageTerm.length() - questionTerm.length()) <= maximumDistance
                    && editDistanceAtMost(questionTerm, messageTerm, maximumDistance)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAdjacentTransposition(String first, String second) {
        if (first.length() != second.length() || first.length() < 3) {
            return false;
        }
        int diffs = 0;
        int firstDiff = -1;
        int secondDiff = -1;
        for (int i = 0; i < first.length(); i++) {
            if (first.charAt(i) != second.charAt(i)) {
                diffs++;
                if (diffs == 1) {
                    firstDiff = i;
                } else if (diffs == 2) {
                    secondDiff = i;
                } else {
                    return false;
                }
            }
        }
        return diffs == 2
                && secondDiff == firstDiff + 1
                && first.charAt(firstDiff) == second.charAt(secondDiff)
                && first.charAt(secondDiff) == second.charAt(firstDiff);
    }

    private static boolean isCollapsedRepeatedChar(String first, String second) {
        String longer = first.length() >= second.length() ? first : second;
        String shorter = first.length() >= second.length() ? second : first;
        if (longer.length() - shorter.length() != 1 || shorter.length() < 3) {
            return false;
        }
        int i = 0;
        int j = 0;
        boolean skippedDuplicate = false;
        while (i < longer.length() && j < shorter.length()) {
            if (longer.charAt(i) == shorter.charAt(j)) {
                i++;
                j++;
            } else if (!skippedDuplicate && i > 0 && longer.charAt(i) == longer.charAt(i - 1)) {
                skippedDuplicate = true;
                i++;
            } else {
                return false;
            }
        }
        return j == shorter.length()
                && (i == longer.length()
                    || (!skippedDuplicate && i == longer.length() - 1 && longer.charAt(i) == longer.charAt(i - 1)));
    }

    private static boolean editDistanceAtMost(String first, String second, int maximumDistance) {
        int[] previous = new int[second.length() + 1];
        int[] current = new int[second.length() + 1];
        for (int column = 0; column <= second.length(); column++) {
            previous[column] = column;
        }
        for (int row = 1; row <= first.length(); row++) {
            current[0] = row;
            int rowMinimum = current[0];
            for (int column = 1; column <= second.length(); column++) {
                int substitution = previous[column - 1]
                        + (first.charAt(row - 1) == second.charAt(column - 1) ? 0 : 1);
                current[column] = Math.min(substitution,
                        Math.min(previous[column] + 1, current[column - 1] + 1));
                rowMinimum = Math.min(rowMinimum, current[column]);
            }
            if (rowMinimum > maximumDistance) {
                return false;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[second.length()] <= maximumDistance;
    }
}
