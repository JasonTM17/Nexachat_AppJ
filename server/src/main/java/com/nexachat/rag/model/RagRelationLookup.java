package com.nexachat.rag.model;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.Tokenizer;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.support.RagQuestionNormalizer;
/** Evidence for explicit warranty-duration and task-assignee questions. */
public record RagRelationLookup(String searchText, List<Pattern> statements, List<Pattern> withdrawals,
                         boolean duration, Pattern nameExclusions) {
    private static final String SUBJECT = "(?<subject>[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} ’'&/\\p{Pd}]{0,159}?)";
    private static final String QUESTION_END = "[!?]*";
    private static final String STATEMENT_END = "[.!]?";
    private static final String EN_ARTICLE = "(?:the )?";
    private static final String EN_POSSESSIVE = "(?:['’]s)?";
    private static final String EN_DURATION_WORD = "(?:term|period|duration|length)";
    private static final Pattern[] EN_WARRANTY_QUESTIONS = {
            Pattern.compile("what is the warranty " + EN_DURATION_WORD + " (?:of|for|on) "
                    + EN_ARTICLE + SUBJECT + QUESTION_END),
            Pattern.compile("how long is the warranty (?:for|on) " + EN_ARTICLE + SUBJECT + QUESTION_END),
            Pattern.compile("how long is " + EN_ARTICLE + SUBJECT + "['’]s warranty" + QUESTION_END)
    };
    private static final Pattern[] VI_WARRANTY_QUESTIONS = {
            Pattern.compile("(?:thời hạn|thời gian) bảo hành (?:của )?" + SUBJECT + " (?:là )?bao lâu" + QUESTION_END),
            Pattern.compile(SUBJECT + " (?:được )?bảo hành (?:trong )?bao lâu" + QUESTION_END)
    };
    private static final Pattern[] EN_ASSIGNMENT_QUESTIONS = {
            Pattern.compile("who (?:is|was|has been) (?:responsible for|assigned to) " + SUBJECT + QUESTION_END)
    };
    private static final Pattern[] VI_ASSIGNMENT_QUESTIONS = {
            Pattern.compile("ai (?:đang )?(?:phụ trách|chịu trách nhiệm(?: về| cho)?|được giao(?: phụ trách)?) "
                    + SUBJECT + QUESTION_END)
    };
    private static final String EN_STATED_WARRANTY = "(?:warranty(?: " + EN_DURATION_WORD + ")? is"
            + "|(?:has|comes with) (?:a )?warranty of)";
    private static final String VI_WARRANTY = "(?:thời hạn|thời gian) bảo hành";
    private static final String EN_UNITS = "days?|weeks?|months?|years?";
    private static final String VI_UNITS = "ngày|tuần|tháng|năm";
    private static final String PERSON_WORD = "\\p{Lu}[\\p{L}\\p{M}]*+(?:[’'\\p{Pd}]\\p{L}[\\p{L}\\p{M}]*+){0,3}";
    private static final String PERSON = "(?<person>(?-i:" + PERSON_WORD + "(?: " + PERSON_WORD + "){0,4}))";
    private static final String NON_PERSON = "and|or|if|maybe|pending|unknown|unassigned|tbd|tbc|nobody|none"
            + "|someone|anyone|no one|the team|và|hoặc|nếu|chưa rõ|chưa biết";
    private static final Pattern EN_NAME_EXCLUSIONS = Pattern.compile("(?U)\\b(?:" + NON_PERSON + ")\\b");
    private static final Pattern VI_NAME_EXCLUSIONS = Pattern.compile("(?U)\\b(?:" + NON_PERSON + "|hay)\\b");
    public static final String WITHDRAWN = "<withdrawn>";

    public static RagRelationLookup parse(String question, SummaryLanguage language) {
        String normalized = RagQuestionNormalizer.normalizeForCache(question);
        if (language == SummaryLanguage.EN) {
            String subject = subject(normalized, EN_WARRANTY_QUESTIONS);
            if (subject != null) {
                return englishWarranty(subject);
            }
            subject = subject(normalized, EN_ASSIGNMENT_QUESTIONS);
            return subject == null ? null : englishAssignment(subject);
        }
        if (language == SummaryLanguage.VI) {
            String subject = subject(normalized, VI_WARRANTY_QUESTIONS);
            if (subject != null) {
                return vietnameseWarranty(subject);
            }
            subject = subject(normalized, VI_ASSIGNMENT_QUESTIONS);
            return subject == null ? null : vietnameseAssignment(subject);
        }
        return null;
    }

    public boolean affirms(String text) {
        return affirmedValue(statementText(text)) != null;
    }

    public Set<String> claims(String text) {
        String statement = statementText(text);
        String value = affirmedValue(statement);
        if (value != null) {
            return Set.of(value);
        }
        return withdrawals.stream().anyMatch(pattern -> pattern.matcher(statement).matches())
                ? Set.of(WITHDRAWN) : Set.of();
    }

    private String affirmedValue(String text) {
        for (Pattern evidence : statements) {
            Matcher match = evidence.matcher(text);
            if (!match.matches()) {
                continue;
            }
            if (duration) {
                return durationKey(Integer.parseInt(match.group("count")), match.group("unit"));
            }
            String person = RagQuestionNormalizer.normalizeForCache(match.group("person"));
            if (!nameExclusions.matcher(person).find()) {
                return person;
            }
        }
        return null;
    }

    private static RagRelationLookup englishWarranty(String subject) {
        String named = EN_ARTICLE + Pattern.quote(subject);
        String length = duration(EN_UNITS);
        String unsettled = "(?:unconfirmed|unknown|pending|withdrawn|cancelled|canceled|not (?:yet )?confirmed|no longer in effect)";
        return new RagRelationLookup(subject + " warranty",
                List.of(assertion(named + EN_POSSESSIVE + " " + EN_STATED_WARRANTY + " " + length),
                        assertion("the warranty " + EN_DURATION_WORD + " (?:of|for|on) " + named + " is " + length)),
                List.of(assertion(named + "(?: has no (?:confirmed )?warranty|" + EN_POSSESSIVE
                        + " warranty(?: " + EN_DURATION_WORD + ")? is " + unsettled + ")")),
                true, EN_NAME_EXCLUSIONS);
    }

    private static RagRelationLookup vietnameseWarranty(String subject) {
        String named = Pattern.quote(subject);
        String length = duration(VI_UNITS);
        return new RagRelationLookup(subject + " bảo hành",
                List.of(assertion(named + " (?:(?:được )?bảo hành(?: trong)?|có " + VI_WARRANTY + ") " + length),
                        assertion(VI_WARRANTY + " (?:của )?" + named + " là " + length)),
                List.of(assertion(named + " (?:không còn được bảo hành|chưa được xác nhận thời hạn bảo hành)"),
                        assertion(VI_WARRANTY + " (?:của )?" + named + " (?:chưa (?:chốt|xác nhận)|không rõ)")),
                true, VI_NAME_EXCLUSIONS);
    }

    private static RagRelationLookup englishAssignment(String subject) {
        String named = Pattern.quote(subject);
        return new RagRelationLookup(subject,
                List.of(assertion(named + " (?:is|was|has been) assigned to " + PERSON),
                        assertion(PERSON + " (?:is (?:currently )?responsible for|(?:is|was|has been) assigned to) " + named)),
                List.of(assertion(named + " (?:has no assignee|(?:is|was) (?:not (?:yet )?|no longer )assigned"
                                + "(?: to anyone| to " + PERSON + ")?)"),
                        assertion(PERSON + " (?:is no longer responsible for|is not responsible for|"
                                + "is no longer assigned to) " + named)),
                false, EN_NAME_EXCLUSIONS);
    }

    private static final String DESIGN_TYPE = "(?:giao diện|đồ họa|kỹ thuật|kiến trúc|nội thất)";
    private static final Pattern DESIGN_TASK = Pattern.compile(
            "((?:.+ )?bản thiết kế )(?!" + DESIGN_TYPE + "(?: |$))(.+)");

    private static RagRelationLookup vietnameseAssignment(String subject) {
        // Only an unspecified design type can be filled in. Keep the action and project
        // literal, and apply the same relation to conflicting and withdrawn assignments.
        Matcher design = DESIGN_TASK.matcher(subject);
        String named = design.matches()
                ? Pattern.quote(design.group(1)) + "(?:" + DESIGN_TYPE + " )?" + Pattern.quote(design.group(2))
                : Pattern.quote(subject);
        return new RagRelationLookup(subject,
                List.of(assertion(named + " (?:đã (?:được )?|được )giao cho " + PERSON),
                        assertion(PERSON + " (?:đang )?(?:phụ trách|chịu trách nhiệm(?: về| cho)?) " + named)),
                List.of(assertion(named + " (?:chưa phân công|chưa (?:được )?giao cho (?:ai|" + PERSON + "))"),
                        assertion(PERSON + " không còn (?:phụ trách|chịu trách nhiệm(?: về| cho)?) " + named)),
                false, VI_NAME_EXCLUSIONS);
    }

    private static String duration(String units) {
        return "(?<count>[1-9][0-9]{0,3}) (?<unit>" + units + ")";
    }

    private static String durationKey(int count, String unit) {
        return switch (RagQuestionNormalizer.normalizeForCache(unit)) {
            case "day", "days", "ngày" -> count + "d";
            case "week", "weeks", "tuần" -> count * 7 + "d";
            case "month", "months", "tháng" -> count + "m";
            case "year", "years", "năm" -> count * 12 + "m";
            default -> throw new IllegalStateException("Unrecognized warranty duration unit");
        };
    }

    private static Pattern assertion(String assertion) {
        return Pattern.compile("(?:" + assertion + ")" + STATEMENT_END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static String subject(String question, Pattern[] forms) {
        for (Pattern form : forms) {
            Matcher match = form.matcher(question);
            if (match.matches()) {
                return match.group("subject").strip();
            }
        }
        return null;
    }

    private static String statementText(String text) {
        return Tokenizer.nfc(text).replaceAll("\\h+", " ").strip();
    }
}
