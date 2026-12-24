package com.nexachat.rag.model;

import com.nexachat.summary.model.SummaryLanguage;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.support.RagQuestionNormalizer;
/** Explicit people capacity for a named venue, with the same binding in retrieval and extraction. */
public record RagCapacityLookup(String subject, Pattern statement, String unit) {
    private static final String EN_COUNT = "how many people ";
    private static final String EN_RELATION = "(?:seat|hold|accommodate)";
    private static final String SUBJECT = "(?<subject>[^,;?.!]+?)";
    private static final String END = "[!?]*\\z";
    private static final Pattern EN_MODAL = Pattern.compile(
            "\\A" + EN_COUNT + "can (?:the )?" + SUBJECT + " " + EN_RELATION + "(?: now)?" + END);
    private static final Pattern EN_INDIRECT_MODAL = Pattern.compile(
            "\\b" + EN_COUNT + "(?:the )?" + SUBJECT + " can " + EN_RELATION + "(?: now)?" + END);
    private static final Pattern EN_CURRENT_QUESTION = Pattern.compile(" now" + END);
    private static final Pattern EN_CAPACITY = Pattern.compile(
            "\\Awhat is the (?:maximum )?capacity in people of (?:the )?" + SUBJECT + END);

    private static final String VI_PEOPLE = "(?:người|nguoi)";
    private static final String VI_CONTAIN = "(?:chứa|chua)(?: (?:được|duoc))?";
    private static final String VI_CAPACITY = "(?:sức chứa|suc chua)(?: (?:tối đa|toi da))?";
    private static final String VI_CURRENT = "(?:(?:hiện|hien)(?: nay)? )?";
    private static final Pattern VI_MODAL = Pattern.compile(
            "\\A" + VI_CURRENT + SUBJECT + " " + VI_CONTAIN + " bao nhiêu " + VI_PEOPLE + END);
    private static final Pattern VI_CAPACITY_QUESTION = Pattern.compile(
            "\\A" + VI_CAPACITY + " (?:của|cua) " + SUBJECT + " (?:là|la) bao nhiêu " + VI_PEOPLE + END);
    private static final List<String> EN_SMALL_NUMBERS = List.of("zero", "one", "two", "three", "four", "five",
            "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
            "sixteen", "seventeen", "eighteen", "nineteen");
    private static final List<String> EN_TENS = List.of("twenty", "thirty", "forty", "fifty", "sixty",
            "seventy", "eighty", "ninety");
    private static final String EN_ONES = "(?:" + String.join("|", EN_SMALL_NUMBERS.subList(1, 10)) + ")";
    private static final String EN_BELOW_HUNDRED = "(?:" + String.join("|", EN_SMALL_NUMBERS.subList(1, 20))
            + "|(?:" + String.join("|", EN_TENS) + ")(?:[ -]" + EN_ONES + ")?)";
    private static final String EN_BELOW_THOUSAND = "(?:" + EN_ONES + " hundred(?: (?:and )?"
            + EN_BELOW_HUNDRED + ")?|" + EN_BELOW_HUNDRED + ")";
    private static final String EN_COUNT_VALUE = "(?<count>[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+|zero|"
            + EN_BELOW_THOUSAND + "(?: thousand(?: (?:and )?" + EN_BELOW_THOUSAND + ")?)?)";
    private static final String VI_COUNT_VALUE = "(?<count>[0-9]+|[0-9]{1,3}(?:\\.[0-9]{3})+|"
            + "[\\p{L}\\p{M}]+(?: [\\p{L}\\p{M}]+){0,7})";
    private static final String VI_AT_MOST = "(?:(?:tối đa|toi da) )?";
    private static final String STATEMENT_END = "[.!]?\\z";

    public static RagCapacityLookup parse(String question, SummaryLanguage language) {
        String normalized = RagQuestionNormalizer.normalizeForCache(question);
        if (language == SummaryLanguage.EN) {
            String subject = subject(normalized, EN_MODAL, EN_INDIRECT_MODAL, EN_CAPACITY);
            if (subject == null) {
                return null;
            }
            String timeQualifier = EN_CURRENT_QUESTION.matcher(normalized).find()
                    ? "(?: now)?" : "(?: now| in [12][0-9]{3})?";
            String evidence = "\\A(?:the )?" + Pattern.quote(subject)
                    + " (?:can (?:now )?" + EN_RELATION
                    + "|seats|holds|accommodates|has (?:a )?(?:maximum )?capacity (?:of|for)|(?:seating )?capacity is)"
                    + " (?:(?:up to|at most) )?" + EN_COUNT_VALUE + " people" + timeQualifier + STATEMENT_END;
            return new RagCapacityLookup(subject, Pattern.compile(evidence), "people");
        }
        if (language == SummaryLanguage.VI) {
            String subject = subject(normalized, VI_MODAL, VI_CAPACITY_QUESTION);
            if (subject == null) {
                return null;
            }
            String exact = Pattern.quote(subject);
            String evidence = "\\A(?:" + VI_CURRENT + exact + " (?:" + VI_CONTAIN + "|(?:có|co) " + VI_CAPACITY + ")"
                    + "|" + VI_CAPACITY + " (?:của|cua) " + exact + " (?:là|la)) "
                    + VI_AT_MOST + VI_COUNT_VALUE + " " + VI_PEOPLE + STATEMENT_END;
            return new RagCapacityLookup(subject, Pattern.compile(evidence), "người");
        }
        return null;
    }

    public Set<String> values(String text) {
        Matcher match = statement.matcher(RagQuestionNormalizer.normalizeForCache(text));
        if (!match.matches()) {
            return Set.of();
        }
        String count = match.group("count");
        if (Character.isDigit(count.charAt(0))) {
            return Set.of(count.replace(",", "").replace(".", "").replaceFirst("^0+(?!$)", ""));
        }
        String value = unit.equals("people") ? englishCount(count) : RagVietnameseMeasureLookup.spokenCount(count);
        return value == null ? Set.of() : Set.of(value);
    }

    private static String englishCount(String words) {
        int thousands = 0;
        int group = 0;
        for (String word : words.replace('-', ' ').split(" ")) {
            switch (word) {
                case "and" -> { }
                case "hundred" -> group *= 100;
                case "thousand" -> {
                    thousands = group * 1_000;
                    group = 0;
                }
                default -> {
                    int small = EN_SMALL_NUMBERS.indexOf(word);
                    group += small >= 0 ? small : 10 * (EN_TENS.indexOf(word) + 2);
                }
            }
        }
        return Integer.toString(thousands + group);
    }

    private static String subject(String question, Pattern... forms) {
        for (Pattern form : forms) {
            Matcher match = form.matcher(question);
            if (match.find()) {
                return match.group("subject");
            }
        }
        return null;
    }
}
