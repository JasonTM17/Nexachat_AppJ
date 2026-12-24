package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.Tokenizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.model.AskExtraction;
import com.nexachat.rag.model.RagCapacityLookup;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RagNumberedSubject;
import com.nexachat.rag.model.RagRelationLookup;
import com.nexachat.rag.model.RagVietnameseDateLookup;
import com.nexachat.rag.model.RagVietnameseMeasureLookup;
import com.nexachat.rag.model.RagVietnamesePlaceLookup;
/**
 * Local, deterministic extraction for high-confidence factoid answers. It never
 * sends text anywhere: exact values stay inside the server trust boundary and
 * only the minimal supporting sentence or value span becomes the answer.
 */
public final class RagExtractiveAnswerer {

    private static final Pattern EMAIL = Pattern.compile(
            "(?i)\\b[A-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Z0-9](?:[A-Z0-9-]{0,61}[A-Z0-9])?(?:\\.[A-Z0-9](?:[A-Z0-9-]{0,61}[A-Z0-9])?)+\\b");
    private static final Pattern URL = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}_])(?:(?:https?|ftp)://|www\\.)[^\\s<>\\\"']+"
                    + "|(?<![@\\p{L}\\p{N}_])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,}"
                    + "(?::\\d+)?(?:/[^\\s<>\\\"']*)?");
    private static final Pattern PHONE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])\\+?\\p{Nd}[\\p{Nd}(). -]{4,}\\p{Nd}(?![\\p{L}\\p{N}])");
    private static final String NUMBER_TOKEN = "[+−-]?\\p{Nd}+(?:[.,:/-]\\p{Nd}+)*";
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\p{L}\\p{N}])" + NUMBER_TOKEN + "(?![\\p{L}\\p{N}])");
    private static final String IDENTIFIER_LABEL = "(?:codes?|pin|mã|ma so|serial number|tracking number)";
    private static final Pattern IDENTIFIER_REQUEST = Pattern.compile("\\b" + IDENTIFIER_LABEL + "\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern IDENTIFIER_TOKEN = Pattern.compile("[\\p{L}\\p{M}\\p{Nd}_-]+");
    private static final Pattern LABELLED_IDENTIFIER = Pattern.compile("\\b" + IDENTIFIER_LABEL + "\\b"
            + "(?:\\s+(?:[\\p{L}\\p{M}]+\\s+){0,8}?(?:is|was|là|la)\\s+|\\s*[:=]\\s*|\\s+)"
            + "(" + NUMBER_TOKEN + "(?![\\p{L}\\p{M}\\p{Nd}_-])|[\\p{L}\\p{M}\\p{Nd}][\\p{L}\\p{M}\\p{Nd}_-]*)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final List<String> EN_INFLECTION_SUFFIXES = List.of("s", "es", "d", "ed", "ing");
    private static final Pattern TENTATIVE_EVIDENCE = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:maybe|perhaps|tentatively|might|could|let['’]s"
                    + "|có lẽ|hình như|chưa chắc|có thể|co le|hinh nhu|chua chac|co the)(?![\\p{L}\\p{N}])");
    private static final Pattern VALUE_NEGATION = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:not|isn['’]t|aren['’]t|wasn['’]t|no longer"
                    + "|không phải|không còn|khong phai|khong con)(?![\\p{L}\\p{N}])");
    private static final Pattern QUANTITY_QUESTION = Pattern.compile(
            "\\b(?:how many|bao nhieu)\\s+([\\p{L}]+)");
    private static final Pattern EN_CLOCK = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}\\p{Pd}:/+−])(?<hour>[0-9]{1,2})(?::(?<minutes>[0-5][0-9]))?"
                    + "(?:\\h*(?<period>[ap])\\.?m\\.?)?(?![\\p{L}\\p{N}\\p{Pd}:/+−])");
    private static final Pattern EN_CLOCK_BINDING = Pattern.compile(
            "(?iu)\\b(?:(?:start(?:s|ing)?|begin(?:s|ning)?|ends?|opens?|closes?|occurs?)\\h+at"
                    + "|(?:scheduled|set)\\h+(?:for|at)|(?:start|end|opening|closing|scheduled)\\h+time\\h+is"
                    + "|(?:deadline|cutoff)\\h+is)\\h+\\z");
    private static final Pattern EN_CLOCK_REFERENCE = Pattern.compile("(?iu)\\b(?:before|after|once)\\h+");
    private static final Pattern EN_EVENT_TIME_QUESTION = Pattern.compile(
            "(?iu)^\\s*when\\s+(?:does|did|will|is|are|was|were)\\s+[^?]*"
                    + "\\b(?:starts?|begins?|ends?|opens?|closes?|occurs?|scheduled|due|take place)\\s*[?!]*\\s*$");
    private static final Pattern EN_EVENT_TIME_UNSET = Pattern.compile(
            "(?iu)\\b(?:no\\h+(?:(?:start|end|scheduled|opening|closing)\\h+)?(?:time|date|schedule)\\h+yet"
                    + "|(?:not|hasn['’]t|haven['’]t)\\h+(?:yet\\h+)?been\\h+(?:set|confirmed|fixed|scheduled)"
                    + "|still\\h+unset|(?:date|time|schedule|cutoff|deadline)\\h+is\\h+unset)\\b");
    private static final Pattern EN_CLOCK_ALTERNATIVE = Pattern.compile(
            "(?iu)\\h*(?:or|and|to|until|through|[\\p{Pd}−])\\h*");
    private static final Pattern EN_CLOCK_ZONE = Pattern.compile(
            "(?iu)\\h*((?:UTC|GMT)(?:[+−-]\\d{1,2}(?::[0-5]\\d)?)?|[ECMP][SD]T)(?![\\p{L}\\p{N}])");
    private static final Pattern QUANTITY_WITH_UNIT = Pattern.compile(
            "(?<![\\p{L}\\p{N}.,:/+\\-])(\\p{Nd}+)\\s+([\\p{L}\\p{M}]+)");
    private static final Pattern NON_EXACT_QUANTITY = Pattern.compile(
            "\\b(?:at least|less than|fewer than|(?<!no )more than|or more|or fewer|roughly|approximately|around|about"
                    + "|it nhat|toi thieu|nhieu hon|it hon|khoang|tam|tro len|tro xuong)\\b");
    private static final Pattern MAXIMUM_QUANTITY = Pattern.compile(
            "\\b(?:maximum|max|up to|at most|no more than|toi da|khong qua)\\b");
    private static final Pattern CLAUSE_BOUNDARY = Pattern.compile(
            "(?iu)\\s*(?:;|,(?=\\s))\\s*|\\s+(?:while|whereas|but|còn|nhưng)\\s+");
    private static final Pattern CONDITIONAL_CUE = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:if|unless|pending|proposed|nếu|neu|dự kiến|du kien)"
                    + "(?![\\p{L}\\p{N}])");
    private static final Pattern HEADING_END = Pattern.compile(":\\h*[*_`]*$");
    private static final Pattern DRAFT_HEADING = Pattern.compile(
            "^(?:draft|tentative|proposal|du thao|de xuat|phuong an|cho (?:duyet|phe duyet|xac nhan))\\b");
    private static final Pattern EN_LOCATION_QUESTION = Pattern.compile("(?iu)^\\s*where\\b");
    private static final Pattern EN_CONDITIONAL_ASSERTION = Pattern.compile(
            "(?iu)\\b(?:if|unless|subject to|provided that)\\s+"
                    + "|\\bpending\\s+(?:approval|confirmation|sign-off|a decision)\\b");
    private static final String EN_SUBJECT_LOCATION = "(?:is|are) (?:located )?"
            + "(?:(?:near|beside|behind|opposite|next to|across from|between) .+"
            + "|(?:at|in) (?:the )?(?:[\\p{L}\\p{M}]+ ){0,4}"
            + "(?:room|studio|hall|building|office|lounge|entrance|lobby|desk|station|gate|floor"
            + "|workshop|bay|shelter|kiosk|annex)\\b.*"
            + "|on (?:the )?(?:[\\p{L}\\p{M}]+ ){0,2}(?:shelf|rack|floor)\\b.*"
            + "|(?:upstairs|downstairs)\\b.*)";
    private static final String VI_SUBJECT_LOCATION = "(?:(?:nằm |đặt |tọa lạc )?"
            + "(?:ở|tại|cạnh|gần|kế bên|bên cạnh|phía sau|đối diện|trong) .+"
            + "|(?:nằm|đặt) sau (?!khi ).+"
            + "|(?:là|chuyển sang) (?:phòng|cổng|quầy|kho|tầng|sảnh|khu|nhà|cửa|trạm|sân|bến|xưởng)\\b.*)";
    private static final String VI_EVENT_TIME = "(?:lúc (?:[01]?\\d|2[0-3])(?: giờ|h|:[0-5]\\d)"
            + "(?: (?:sáng|chiều|trưa|tối|đêm))?"
            + "(?: (?:thứ (?:hai|ba|tư|năm|sáu|bảy|[2-7])|chủ nhật))? )?";
    private static final String VI_EVENT_VENUE = "(?:phòng|sảnh|hội trường|quán|nhà hàng|khách sạn|trung tâm)"
            + " [\\p{L}\\p{N}’'\\p{Pd}]+(?: [\\p{L}\\p{N}’'\\p{Pd}]+){0,9}[.!]?";
    private static final Pattern VI_LOCATION_PREFIX = Pattern.compile("^(?:(?:nằm |đặt |tọa lạc )?(?:ở|tại)|là) ");
    private static final Pattern VI_UNCERTAIN_VENUE = Pattern.compile(
            "(?U)\\b(?:hoặc|hay|chưa|không|có thể|dự kiến|đề xuất|tạm|nếu|chờ|hủy)\\b");
    private static final Pattern LOCATION_ALTERNATIVE = Pattern.compile("(?iuU)\\b(?:or|hoặc)\\b");
    private static final Pattern LOCATION_TERMINATOR = Pattern.compile("[.!?…]+$");
    private static final Pattern UNSET_ATTRIBUTED_FACT = Pattern.compile(
            "(?iu)\\b(?:undecided|unknown|not (?:yet )?(?:set|fixed|decided|confirmed|assigned|chosen|scheduled)"
                    + "|(?:have|has)n['’]t (?:yet )?(?:set|fixed|decided|confirmed|assigned|chosen|scheduled)"
                    + "|chưa (?:chốt|ấn định|xác nhận|biết|chọn)|không rõ"
                    + "|chua (?:chot|an dinh|xac nhan|biet|chon)|khong ro)\\b");
    private static final Pattern VI_VALUE_NOT_SHARED = Pattern.compile(
            "\\b(?:chua (?:duoc )?(?:gui|chia se|cung cap|cong bo|cap)|se (?:gui|chia se|cung cap|cong bo|cap) (?:lai )?sau)\\b");
    private static final Pattern VI_VALUE_QUESTION = Pattern.compile(
            "(?iu)\\b(?:là|la)\\s+(?:gì|gi)" + RagVietnameseDateLookup.QUESTION_END);
    private static final int VI_GRAMMAR_FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS;
    private static final Pattern VI_DATE_PENDING_CONFIRMATION = Pattern.compile(
            "\\b(?:chờ|đợi|cho|doi)\\s+(?:thông báo|thong bao|xác nhận|xac nhan|phê duyệt|phe duyet)"
                    + "\\s+(?:chính thức|chinh thuc|cuối cùng|cuoi cung)\\b"
                    + "(?!\\s++(?:về|ve|cho|của|cua)\\s++(?!(?:ngày|ngay|lịch|lich|hạn|han"
                    + "|mốc|moc|thời\\s+điểm|thoi\\s+diem)\\b))",
            VI_GRAMMAR_FLAGS);
    private static final Pattern VI_RELATIVE_EVENT = Pattern.compile(
            "\\b(?:trước|truoc|sau)\\s+(?:buổi|buoi|khi|lúc|luc|ngày|ngay|hôm|hom)\\b",
            VI_GRAMMAR_FLAGS);
    private static final Pattern VI_DIRECT_DATE = Pattern.compile(
            "(?:\\b(?:là|la|vào|vao)\\s+|:\\s*)(?:(?:ngày|ngay)\\s+)?"
                    + "(?:\\p{Nd}{1,2}(?:[/.-]\\p{Nd}{1,2}|\\s+(?:tháng|thang)\\s+[\\p{L}\\p{Nd}]+)"
                    + "|(?:thứ|thu)\\s+(?:hai|ba|tư|tu|năm|nam|sáu|sau|bảy|bay)|chủ\\s+nhật|chu\\s+nhat)\\b",
            VI_GRAMMAR_FLAGS);

    private RagExtractiveAnswerer() {
    }

    public static boolean hasConflictingClaims(
            String question,
            SummaryLanguage language,
            List<RagMessage> candidates,
            AskDeadline deadline,
            boolean namedSpeaker) {
        RagRelationLookup relation = RagRelationLookup.parse(question, language);
        if (relation != null) {
            return hasConflictingRelationClaims(candidates, deadline, relation);
        }
        Set<RagNumberedSubject> subjects = RagNumberedSubject.in(question, language);
        RagCapacityLookup capacity = RagCapacityLookup.parse(question, language);
        if (capacity != null) {
            return hasConflictingGroundedValues(candidates, deadline, capacity::values);
        }
        String locationSubject = RagQuestionTerms.boundLocationSubject(question, language, namedSpeaker);
        if (locationSubject != null) {
            Function<String, Set<String>> locations = boundLocations(locationSubject, language);
            return hasConflictingGroundedValues(candidates, deadline, locations);
        }
        RagVietnameseDateLookup dateLookup = RagVietnameseDateLookup.parse(question, language);
        if (dateLookup != null) {
            return hasUnsettledOrConflictingDates(candidates, deadline, dateLookup);
        }
        RagVietnamesePlaceLookup placeLookup = RagVietnamesePlaceLookup.parse(question, language, namedSpeaker);
        if (placeLookup != null) {
            return hasConflictingGroundedValues(candidates, deadline, placeLookup::places);
        }
        if (RagQuestionTerms.hasEnglishClockCue(question, language)) {
            List<String> terms = RagQuestionTerms.answerTerms(question, language, Integer.MAX_VALUE);
            return !terms.isEmpty() && hasConflictingGroundedValues(candidates, deadline,
                    statement -> groundedEnglishClockValues(statement, terms, language, subjects));
        }
        String foldedQuestion = RagQuestionNormalizer.normalize(question);
        if (namedSpeaker && language == SummaryLanguage.VI && RagQuestionTerms.hasVietnamesePlaceCue(question)
                && !asksForUrl(foldedQuestion)) {
            List<String> terms = RagQuestionTerms.answerTerms(question, language, Integer.MAX_VALUE);
            return !terms.isEmpty() && hasConflictingGroundedValues(candidates, deadline,
                    statement -> groundedValues(statement, terms, language, clause ->
                            RagNumberedSubject.matches(clause, language, subjects)
                                    ? RagVietnamesePlaceLookup.locationsInStatement(clause) : Set.of()));
        }
        RagVietnameseMeasureLookup measure = RagVietnameseMeasureLookup.parse(question, language);
        if (measure != null) {
            List<String> terms = RagQuestionTerms.answerTerms(question, language, Integer.MAX_VALUE);
            return !terms.isEmpty() && hasConflictingGroundedValues(candidates, deadline,
                    statement -> groundedValues(statement, terms, language, clause ->
                            RagNumberedSubject.matches(clause, language, subjects) ? measure.values(clause) : Set.of()));
        }
        Matcher quantityQuestion = QUANTITY_QUESTION.matcher(foldedQuestion);
        String unit = quantityQuestion.find() ? quantityQuestion.group(1) : null;
        boolean asksForMaximum = MAXIMUM_QUANTITY.matcher(foldedQuestion).find();
        Set<ValueType> types = unit == null ? requestedValueTypes(question) : Set.of();
        boolean identifierLookup = isIdentifierLookup(question, types);
        if (unit == null && types.isEmpty()) {
            return false;
        }
        // Keep all distinguishing words, such as a requested edition or place, even if
        // retrieval had to limit its query terms. See each clause as its own assertion.
        List<String> terms = RagQuestionTerms.answerTerms(question, language, Integer.MAX_VALUE);
        if (terms.isEmpty()) {
            return false;
        }
        Map<ValueType, String> values = new EnumMap<>(ValueType.class);
        for (RagMessage candidate : candidates) {
            deadline.check();
            String content = candidate.content();
            for (Span sentence : sentences(content)) {
                String text = content.substring(sentence.start(), sentence.end());
                if (!isEvidenceSentence(text, true) || CONDITIONAL_CUE.matcher(text).find()) {
                    continue;
                }
                for (String clause : CLAUSE_BOUNDARY.split(text)) {
                    if (matchedTermCount(clause, terms, language) != terms.size()
                            || !RagNumberedSubject.matches(clause, language, subjects)
                            || VALUE_NEGATION.matcher(clause).find()) {
                        continue;
                    }
                    ClaimValue value = claimValue(clause, types, unit, asksForMaximum, language, identifierLookup);
                    if (value == null) {
                        continue;
                    }
                    String previous = values.putIfAbsent(value.type(), value.value());
                    if (previous != null && !previous.equals(value.value())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasUnsettledOrConflictingDates(
            List<RagMessage> candidates, AskDeadline deadline, RagVietnameseDateLookup lookup) {
        String confirmed = null;
        boolean unsettled = false;
        // Retrieval order reflects relevance. Date confirmations and withdrawals follow
        // the conversation sequence, and then the order of sentences within each message.
        for (RagMessage candidate : candidates.stream().sorted(Comparator.comparingLong(RagMessage::seq)).toList()) {
            deadline.check();
            String content = candidate.content();
            for (Span sentence : sentences(content)) {
                String statement = content.substring(sentence.start(), sentence.end());
                if (lookup.statesDateIsUnsettled(statement)) {
                    unsettled = true;
                    continue;
                }
                if (!isAttributedStatement(statement, true)) {
                    continue;
                }
                RagVietnameseDateLookup.DateEvidence evidence = lookup.inspect(statement);
                if (evidence.directlyBound()) {
                    unsettled = false;
                }
                for (String date : evidence.values()) {
                    if (confirmed != null && !confirmed.equals(date)) {
                        return true;
                    }
                    confirmed = date;
                }
            }
        }
        return unsettled;
    }

    private static boolean hasConflictingGroundedValues(
            List<RagMessage> candidates, AskDeadline deadline, Function<String, Set<String>> evidence) {
        Set<String> values = new LinkedHashSet<>();
        for (RagMessage candidate : candidates) {
            deadline.check();
            for (String statement : attributedStatements(candidate.content())) {
                values.addAll(evidence.apply(statement));
                if (values.size() > 1) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasConflictingRelationClaims(
            List<RagMessage> candidates, AskDeadline deadline, RagRelationLookup relation) {
        Set<String> affirmed = new LinkedHashSet<>();
        for (RagMessage candidate : candidates.stream().sorted(Comparator.comparingLong(RagMessage::seq)).toList()) {
            deadline.check();
            for (String statement : relationStatements(candidate.content())) {
                Set<String> claims = relation.claims(statement);
                if (claims.contains(RagRelationLookup.WITHDRAWN)) {
                    if (!affirmed.isEmpty()) {
                        return true;
                    }
                } else {
                    affirmed.addAll(claims);
                    if (affirmed.size() > 1) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static Set<String> groundedValues(String statement, List<String> terms, SummaryLanguage language,
                                               Function<String, Set<String>> evidence) {
        if (!isAttributedStatement(statement, false)) {
            return Set.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (String clause : CLAUSE_BOUNDARY.split(statement)) {
            if (!VALUE_NEGATION.matcher(clause).find()
                    && matchedTermCount(clause, terms, language) == terms.size()) {
                values.addAll(evidence.apply(clause));
            }
        }
        return values;
    }

    private static Set<String> englishClockValues(String clause) {
        Set<String> values = new LinkedHashSet<>();
        Matcher clock = EN_CLOCK.matcher(clause);
        int previousEnd = -1;
        while (clock.find()) {
            String minutes = clock.group("minutes");
            String period = clock.group("period");
            if (minutes == null && period == null) {
                continue;
            }
            boolean bound = EN_CLOCK_BINDING.matcher(clause).region(0, clock.start()).find();
            boolean alternative = previousEnd >= 0 && EN_CLOCK_ALTERNATIVE.matcher(clause)
                    .region(previousEnd, clock.start()).matches();
            if (!bound && !alternative) {
                continue;
            }
            int hour = Integer.parseInt(clock.group("hour"));
            if (hour > 23 || period != null && (hour == 0 || hour > 12)) {
                continue;
            }
            if (period != null) {
                hour = hour % 12 + (period.equalsIgnoreCase("p") ? 12 : 0);
            }
            Matcher zone = EN_CLOCK_ZONE.matcher(clause).region(clock.end(), clause.length());
            boolean zoned = zone.lookingAt();
            String zoneSuffix = zoned ? zone.group(1).toUpperCase(Locale.ROOT) : "";
            previousEnd = zoned ? zone.end() : clock.end();
            values.add((hour * 60 + (minutes == null ? 0 : Integer.parseInt(minutes))) + ":" + zoneSuffix);
        }
        return values;
    }

    private static Set<String> groundedEnglishClockValues(
            String statement, List<String> terms, SummaryLanguage language, Set<RagNumberedSubject> subjects) {
        if (EN_CONDITIONAL_ASSERTION.matcher(statement).find() || EN_EVENT_TIME_UNSET.matcher(statement).find()) {
            return Set.of();
        }
        return groundedValues(statement, terms, language, clause -> {
            if (!RagNumberedSubject.matches(clause, language, subjects)) {
                return Set.of();
            }
            Matcher reference = EN_CLOCK_REFERENCE.matcher(clause);
            if (!reference.find()) {
                return englishClockValues(clause);
            }
            String assertion = clause.substring(0, reference.start());
            return matchedTermCount(assertion, terms, language) == terms.size()
                    ? englishClockValues(assertion) : Set.of();
        });
    }

    private static ClaimValue claimValue(
            String clause, Set<ValueType> types, String unit, boolean asksForMaximum, SummaryLanguage language,
            boolean identifierLookup) {
        if (unit == null) {
            ExactMatch exact = findClaimValue(clause, types, new Span(0, clause.length()), identifierLookup);
            return exact == null ? null : new ClaimValue(exact.type(), exact.value());
        }
        String folded = RagQuestionNormalizer.normalize(clause);
        if (NON_EXACT_QUANTITY.matcher(folded).find()
                || (!asksForMaximum && MAXIMUM_QUANTITY.matcher(folded).find())) {
            return null;
        }
        Matcher matcher = QUANTITY_WITH_UNIT.matcher(clause);
        String count = null;
        while (matcher.find()) {
            String noun = Tokenizer.foldForMatching(matcher.group(2));
            if (!noun.equals(unit) && !(language != SummaryLanguage.VI && matchesInflection(Set.of(noun), unit))) {
                continue;
            }
            String digits = matcher.group(1).codePoints()
                    .collect(StringBuilder::new, (builder, digit) -> builder.append(Character.digit(digit, 10)),
                            StringBuilder::append).toString().replaceFirst("^0+(?!$)", "");
            if (count != null && !count.equals(digits)) {
                // A range or a clause with several quantities does not assert one value.
                return null;
            }
            count = digits;
        }
        return count == null ? null : new ClaimValue(ValueType.NUMBER, count);
    }

    private record ClaimValue(ValueType type, String value) {
    }

    public static Result extract(
            String question,
            SummaryLanguage language,
            List<String> terms,
            RagMessage message,
            int maxAnswerCodePoints) {
        return extract(question, language, terms, message, maxAnswerCodePoints, false);
    }

    public static Result extract(String question, SummaryLanguage language, List<String> terms, RagMessage message,
                          int maxAnswerCodePoints, boolean namedSpeaker) {
        if (message == null || message.content().isBlank() || terms.isEmpty()) {
            return null;
        }
        String content = message.content();
        RagRelationLookup relation = RagRelationLookup.parse(question, language);
        Set<RagNumberedSubject> subjects = RagNumberedSubject.in(question, language);
        boolean needsSettledEvidence = relation != null || needsSettledEvidence(question, language);
        RagVietnameseDateLookup dateLookup = RagVietnameseDateLookup.parse(question, language);
        RagVietnamesePlaceLookup placeLookup = RagVietnamesePlaceLookup.parse(question, language, namedSpeaker);
        RagCapacityLookup capacity = RagCapacityLookup.parse(question, language);
        boolean dated = dateLookup != null || namedSpeaker && asksForVietnameseDate(question, language);
        Predicate<String> valueEvidence = relation == null
                ? valueEvidence(question, language, namedSpeaker, terms) : relation::affirms;
        Set<ValueType> requestedTypes = relation == null && dateLookup == null && placeLookup == null && capacity == null
                ? requestedValueTypes(question) : Set.of();
        boolean identifierLookup = isIdentifierLookup(question, requestedTypes);
        Span best = null;
        ExactMatch exact = null;
        int bestMatches = 0;
        boolean conflictingValues = false;
        List<Span> spans = relation != null ? relationAssertionSpans(content)
                : subjects.isEmpty() ? sentences(content) : numberedAssertionSpans(content);
        for (Span sentence : spans) {
            String text = content.substring(sentence.start(), sentence.end());
            if (namedSpeaker || dated ? !isAttributedStatement(text, dated)
                    : !isEvidenceSentence(text, needsSettledEvidence)) {
                continue;
            }
            if (!valueEvidence.test(text)) {
                continue;
            }
            RagVietnameseDateLookup.DateEvidence date = dateLookup == null ? null : dateLookup.inspect(text);
            if (date != null && !date.usable()) {
                continue;
            }
            if (placeLookup != null && placeLookup.places(text).size() != 1) {
                continue;
            }
            boolean directlyBound = relation != null || capacity != null || placeLookup != null
                    || date != null && date.directlyBound();
            int matches = directlyBound ? terms.size() : matchedTermCount(text, terms, language);
            if (matches == 0 || matches < bestMatches) {
                continue;
            }
            // Mixed identifiers stay in the sentence. A digit suffix or a nearby duration
            // can otherwise masquerade as the requested whole code.
            ExactMatch value = findClaimValue(content, requestedTypes, sentence, identifierLookup);
            if (value != null && identifierLookup && value.value().codePoints().anyMatch(Character::isLetter)) {
                value = null;
            }
            if (matches > bestMatches) {
                best = sentence;
                bestMatches = matches;
                exact = value;
                conflictingValues = false;
            } else if (value != null) {
                if (exact == null) {
                    best = sentence;
                    exact = value;
                } else if (exact.type() != value.type() || !exact.value().equals(value.value())) {
                    conflictingValues = true;
                }
            }
        }
        if (best == null) {
            return null;
        }

        double coverage = (double) bestMatches / terms.size();
        if (conflictingValues) {
            return new Result(null, null, false, coverage, true);
        }
        if (exact != null) {
            String value = exact.value();
            return new Result(
                    truncateTail(value, maxAnswerCodePoints),
                    new AskExtraction("EXACT_VALUE", message.id(), exact.start(), exact.end(),
                            codePoints(value) > maxAnswerCodePoints, exact.type().name()),
                    true,
                    coverage,
                    false);
        }

        String sentence = content.substring(best.start(), best.end());
        boolean truncated = codePoints(sentence) > maxAnswerCodePoints;
        if ((namedSpeaker || relation != null) && truncated) {
            return null;
        }
        int answerStart = best.start();
        int answerEnd = best.end();
        String answer = sentence;
        if (truncated) {
            Window window = centeredWindow(sentence, terms, maxAnswerCodePoints);
            answer = sentence.substring(window.start(), window.end()).trim();
            answerStart = best.start() + window.start() + leadingWhitespace(answer, sentence.substring(window.start(), window.end()));
            answerEnd = answerStart + answer.length();
        }
        if (answer.isBlank()) {
            return null;
        }
        return new Result(
                answer,
                new AskExtraction("EVIDENCE_SPAN", message.id(), answerStart, answerEnd, truncated, null),
                false,
                coverage,
                false);
    }

    public static boolean needsSettledEvidence(String question, SummaryLanguage language) {
        return RagCapacityLookup.parse(question, language) != null
                || !RagNumberedSubject.in(question, language).isEmpty()
                || RagQuestionTerms.hasVietnamesePlaceOrTimeCue(question)
                || RagQuestionTerms.hasEnglishClockCue(question, language)
                || language != SummaryLanguage.VI
                && containsAnyWord(Tokenizer.foldForMatching(question), "should", "where", "when");
    }

    public static Predicate<String> valueEvidence(
            String question, SummaryLanguage language, boolean namedSpeaker, List<String> terms) {
        Set<RagNumberedSubject> subjects = RagNumberedSubject.in(question, language);
        Predicate<String> evidence = requestedValueEvidence(question, language, namedSpeaker, terms, subjects);
        if (subjects.isEmpty()) {
            return evidence;
        }
        return text -> numberedAssertionSpans(text).stream().anyMatch(span -> {
            String clause = text.substring(span.start(), span.end());
            return RagNumberedSubject.matches(clause, language, subjects)
                    && matchedTermCount(clause, terms, language) == terms.size() && evidence.test(clause);
        });
    }

    private static Predicate<String> requestedValueEvidence(String question, SummaryLanguage language, boolean namedSpeaker,
                                                             List<String> terms, Set<RagNumberedSubject> subjects) {
        RagCapacityLookup capacity = RagCapacityLookup.parse(question, language);
        if (capacity != null) {
            return text -> !capacity.values(text).isEmpty();
        }
        if (RagQuestionTerms.hasEnglishClockCue(question, language)) {
            return text -> groundedEnglishClockValues(text, terms, language, subjects).size() == 1;
        }
        String locationSubject = RagQuestionTerms.boundLocationSubject(question, language, namedSpeaker);
        if (locationSubject != null) {
            Function<String, Set<String>> locations = boundLocations(locationSubject, language);
            return text -> !locations.apply(text).isEmpty();
        }
        if (language == SummaryLanguage.EN && EN_LOCATION_QUESTION.matcher(question).find()
                && !CONDITIONAL_CUE.matcher(question).find()) {
            return text -> !EN_CONDITIONAL_ASSERTION.matcher(text).find();
        }
        if (language == SummaryLanguage.EN && EN_EVENT_TIME_QUESTION.matcher(question).matches()
                && !CONDITIONAL_CUE.matcher(question).find()) {
            return text -> isAttributedStatement(text, false) && !EN_EVENT_TIME_UNSET.matcher(text).find()
                    && !EN_CONDITIONAL_ASSERTION.matcher(text).find();
        }
        if (language != SummaryLanguage.VI || RagVietnameseDateLookup.isDateQuestion(question)) {
            return text -> true;
        }
        String folded = RagQuestionNormalizer.normalize(question);
        if (namedSpeaker && RagQuestionTerms.hasVietnamesePlaceCue(question)) {
            if (RagVietnamesePlaceLookup.parse(question, language, true) != null) {
                return text -> true;
            }
            return asksForUrl(folded) ? text -> URL.matcher(text).find()
                    : text -> groundedValues(text, terms, language, RagVietnamesePlaceLookup::locationsInStatement).size() == 1;
        }
        if (VI_VALUE_QUESTION.matcher(Tokenizer.nfc(question)).find()) {
            if (asksForUrl(folded)) {
                return text -> URL.matcher(text).find();
            }
            if (isIdentifierLookup(question, requestedValueTypes(question))) {
                return text -> !VI_VALUE_NOT_SHARED.matcher(RagQuestionNormalizer.normalize(text)).find();
            }
        }
        RagVietnameseMeasureLookup measure = RagVietnameseMeasureLookup.parse(question, language);
        return measure == null ? text -> true : text -> groundedValues(text, terms, language, measure::values).size() == 1;
    }

    public static List<String> answerStatements(String content, boolean needsSettledEvidence) {
        return sentences(content).stream()
                .map(span -> content.substring(span.start(), span.end()))
                .filter(text -> isEvidenceSentence(text, needsSettledEvidence))
                .toList();
    }

    public static List<String> relationStatements(String content) {
        return relationAssertionSpans(content).stream()
                .map(span -> content.substring(span.start(), span.end()))
                .toList();
    }

    private static List<Span> relationAssertionSpans(String content) {
        List<Span> statements = new ArrayList<>();
        for (Span span : sentences(content)) {
            String text = content.substring(span.start(), span.end());
            if (conditionalRelationHeading(text)) {
                // A lead-in applies to the remaining statements in this message.
                break;
            }
            if (isEvidenceSentence(text, false)) {
                statements.add(span);
            }
        }
        return statements;
    }

    private static boolean conditionalRelationHeading(String text) {
        if (!HEADING_END.matcher(text).find()) {
            return false;
        }
        String heading = Tokenizer.nfc(text);
        return CONDITIONAL_CUE.matcher(heading).find()
                || EN_CONDITIONAL_ASSERTION.matcher(heading).find()
                || TENTATIVE_EVIDENCE.matcher(heading).find()
                || DRAFT_HEADING.matcher(RagQuestionNormalizer.normalize(heading)).find();
    }

    private static List<Span> numberedAssertionSpans(String content) {
        List<Span> assertions = new ArrayList<>();
        for (Span sentence : sentences(content)) {
            String text = content.substring(sentence.start(), sentence.end());
            if (!isEvidenceSentence(text, true) || CONDITIONAL_CUE.matcher(text).find()
                    || EN_CONDITIONAL_ASSERTION.matcher(text).find()) {
                continue;
            }
            int start = sentence.start();
            Matcher boundary = CLAUSE_BOUNDARY.matcher(content).region(start, sentence.end());
            while (boundary.find()) {
                addTrimmed(assertions, content, start, boundary.start());
                start = boundary.end();
            }
            addTrimmed(assertions, content, start, sentence.end());
        }
        return assertions;
    }

    private static Function<String, Set<String>> boundLocations(String subject, SummaryLanguage language) {
        boolean english = language == SummaryLanguage.EN;
        String determiner = english ? "(?:the |a |an )?" : "";
        String relation = english ? EN_SUBJECT_LOCATION : VI_SUBJECT_LOCATION;
        // Match the subject at the start of the assertion and preserve punctuation and accents.
        String topic = locationText(subject);
        if (!english && topic.startsWith("cuộc họp ")) {
            topic = topic.substring("cuộc ".length());
        }
        String event = (!english && topic.startsWith("họp ") ? "(?:cuộc )?" : determiner) + Pattern.quote(topic);
        String conversationalLeadIn = english ? "" : "(?:(?:có|vâng|ừ|ok|được|đồng ý|đúng)\\s*[,;]\\s*)?";
        String timeBeforeLocation = english ? "" : "(?:\\s+(?:lúc|luc|vào|vao)\\s+[^,;!?]+?(?:\\s*[,;]\\s*|\\s+))?";
        Pattern location = Pattern.compile(
                conversationalLeadIn + event + timeBeforeLocation + " (" + relation + ")",
                Pattern.UNICODE_CHARACTER_CLASS);
        Pattern conditional = english ? EN_CONDITIONAL_ASSERTION : CONDITIONAL_CUE;
        Pattern venue = english ? null : Pattern.compile(
                conversationalLeadIn + "(?:địa điểm (?:của )?" + event + " là |" + event
                        + " diễn ra " + VI_EVENT_TIME + "\\s*,?\\s*(?:tại|ở) )(" + VI_EVENT_VENUE + ")");
        return text -> {
            String statement = locationText(text);
            if (conditional.matcher(text).find()) {
                return Set.of();
            }
            Matcher match = location.matcher(statement);
            if (match.matches()) {
                if (LOCATION_ALTERNATIVE.matcher(match.group(1)).find()) {
                    return Set.of();
                }
            } else {
                if (venue == null) {
                    return Set.of();
                }
                match = venue.matcher(statement);
                if (!match.matches() || VI_UNCERTAIN_VENUE.matcher(match.group(1)).find()) {
                    return Set.of();
                }
            }
            // Keep the source intact. Compare only the location value for equivalent assertions.
            String value = LOCATION_TERMINATOR.matcher(match.group(1)).replaceFirst("");
            return Set.of(english ? value : VI_LOCATION_PREFIX.matcher(value).replaceFirst(""));
        };
    }

    private static String locationText(String text) {
        return Tokenizer.nfc(text).toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ").strip();
    }

    public static List<String> attributedStatements(String content) {
        return attributedStatements(content, false);
    }

    public static List<String> attributedStatements(String content, boolean attributedDate) {
        return attributedStatements(content, attributedDate, null);
    }

    public static List<String> attributedStatements(String content, boolean attributedDate, RagVietnameseDateLookup lookup) {
        return sentences(content).stream().map(span -> content.substring(span.start(), span.end()))
                .filter(text -> isAttributedStatement(text, attributedDate))
                .filter(text -> lookup == null || lookup.inspect(text).usable())
                .toList();
    }

    public static boolean asksForVietnameseDate(String question, SummaryLanguage language) {
        return language == SummaryLanguage.VI && RagVietnameseDateLookup.isDateQuestion(question);
    }

    private static boolean isAttributedStatement(String text, boolean attributedDate) {
        return isEvidenceSentence(text, true)
                && !CONDITIONAL_CUE.matcher(text).find()
                && !UNSET_ATTRIBUTED_FACT.matcher(text).find()
                && (!attributedDate || !VI_DATE_PENDING_CONFIRMATION.matcher(Tokenizer.nfc(text)).find()
                        && !onlyDatesARelativeEvent(text));
    }

    private static boolean onlyDatesARelativeEvent(String text) {
        Matcher relativeEvent = VI_RELATIVE_EVENT.matcher(text);
        // A date in the reference event cannot date the requested action. An explicit date
        // before the relative phrase remains usable, with the qualification in the quote.
        return relativeEvent.find() && !VI_DIRECT_DATE.matcher(text).region(0, relativeEvent.start()).find();
    }

    private static boolean isEvidenceSentence(String text, boolean needsSettledEvidence) {
        return !text.endsWith("?")
                && (!needsSettledEvidence || !TENTATIVE_EVIDENCE.matcher(Tokenizer.nfc(text)).find());
    }

    public static boolean isFactoidRequest(String question) {
        String folded = Tokenizer.foldForMatching(question);
        if (folded.isBlank()) {
            return false;
        }
        return CueLike.interrogative(folded)
                || RagVietnameseDateLookup.isDateQuestion(question)
                || RagQuestionTerms.hasVietnamesePlaceOrTimeCue(question)
                || startsWithAny(folded, "find ", "tell me ", "show me ", "tim ", "cho toi biet ")
                || !requestedValueTypes(question).isEmpty();
    }

    private static ExactMatch findExactValue(Set<ValueType> requested, String content, Span sentence) {
        if (requested.isEmpty() || VALUE_NEGATION.matcher(content).region(sentence.start(), sentence.end()).find()) {
            return null;
        }
        ExactMatch match = null;
        for (ValueType type : requested) {
            Pattern pattern = switch (type) {
                case EMAIL -> EMAIL;
                case PHONE -> PHONE;
                case URL -> URL;
                case NUMBER -> NUMBER;
            };
            Matcher matcher = pattern.matcher(content).region(sentence.start(), sentence.end());
            while (matcher.find()) {
                int end = exactValueEnd(content, matcher.start(), matcher.end(), type);
                if (end <= matcher.start()) {
                    continue;
                }
                String value = content.substring(matcher.start(), end).trim();
                if (type == ValueType.PHONE) {
                    long digits = value.codePoints().filter(Character::isDigit).count();
                    if (digits < 7 || digits > 15) {
                        continue;
                    }
                }
                if (match != null && !match.value().equals(value)) {
                    // A single scalar would discard the distinction between values in this sentence.
                    return null;
                }
                if (match == null) {
                    match = new ExactMatch(type, value, matcher.start(), end);
                }
            }
        }
        return match;
    }

    private static int exactValueEnd(String content, int start, int end, ValueType type) {
        int parenthesizedUrlEnd = type == ValueType.URL ? lastPairedParenthesisEnd(content, start, end) : start;
        while (end > parenthesizedUrlEnd && ".,;:!?)]} ".indexOf(content.charAt(end - 1)) >= 0) {
            end--;
        }
        return end;
    }

    private static int lastPairedParenthesisEnd(String content, int start, int end) {
        int depth = 0;
        int pairedEnd = start;
        for (int i = start; i < end; i++) {
            char character = content.charAt(i);
            if (character == '(') {
                depth++;
            } else if (character == ')' && depth > 0) {
                depth--;
                pairedEnd = i + 1;
            }
        }
        return pairedEnd;
    }

    private static boolean isIdentifierLookup(String question, Set<ValueType> types) {
        return types.contains(ValueType.NUMBER) && IDENTIFIER_REQUEST.matcher(Tokenizer.nfc(question)).find();
    }

    private static ExactMatch findClaimValue(String content, Set<ValueType> types, Span sentence, boolean identifierLookup) {
        if (!identifierLookup) {
            return findExactValue(types, content, sentence);
        }
        ExactMatch labelled = findLabelledIdentifier(content, sentence);
        if (labelled == null || IDENTIFIER_TOKEN.matcher(content).region(sentence.start(), sentence.end()).results()
                .map(match -> match.group()).anyMatch(value -> value.codePoints().anyMatch(Character::isLetter)
                        && value.codePoints().anyMatch(Character::isDigit))) {
            return labelled;
        }
        // Keep the full quote for competing numbers and require a label for the chosen scalar.
        ExactMatch number = findExactValue(types, content, sentence);
        return labelled.equals(number) ? number : null;
    }

    private static ExactMatch findLabelledIdentifier(String content, Span sentence) {
        if (VALUE_NEGATION.matcher(content).region(sentence.start(), sentence.end()).find()) {
            return null;
        }
        Matcher matcher = LABELLED_IDENTIFIER.matcher(content).region(sentence.start(), sentence.end());
        ExactMatch found = null;
        while (matcher.find()) {
            String value = matcher.group(1);
            if (!value.codePoints().anyMatch(Character::isDigit)) {
                continue;
            }
            if (found != null && !found.value().equals(value)) {
                return null;
            }
            found = new ExactMatch(ValueType.NUMBER, value, matcher.start(1), matcher.end(1));
        }
        return found;
    }

    public static Set<ValueType> requestedValueTypes(String question) {
        String folded = Tokenizer.foldForMatching(question);
        if (RagQuestionTerms.hasVietnamesePlaceOrTimeCue(question)
                || containsAnyWord(folded, "where", "when", "who", "why")) {
            return Set.of();
        }
        Set<ValueType> types = new LinkedHashSet<>();
        if (containsAnyWord(folded, "phone", "telephone", "mobile", "sdt")
                || folded.contains("dien thoai") || folded.contains("so dien thoai")) {
            types.add(ValueType.PHONE);
        }
        if (containsAnyWord(folded, "email", "e-mail", "mail")) {
            types.add(ValueType.EMAIL);
        }
        if (asksForUrl(folded)) {
            types.add(ValueType.URL);
        }
        if (types.isEmpty() && (folded.contains("lien he") || containsAnyWord(folded, "contact"))) {
            types.add(ValueType.PHONE);
            types.add(ValueType.EMAIL);
        }
        String original = Tokenizer.nfc(question).toLowerCase(Locale.ROOT);
        if (types.isEmpty() && (containsAnyWord(folded, "number", "code", "version", "amount", "budget", "price", "cost")
                || containsAnyWord(original, "số", "mã", "ma so", "so luong"))) {
            types.add(ValueType.NUMBER);
        }
        return types;
    }

    private static boolean asksForUrl(String folded) {
        return containsAnyWord(folded, "url", "link", "website", "domain")
                || folded.contains("web site") || folded.contains("duong dan");
    }

    private static boolean containsAnyWord(String text, String... words) {
        for (String word : words) {
            Pattern pattern = Pattern.compile(
                    "(?u)(?<![\\p{L}\\p{N}])" + Pattern.quote(word) + "(?![\\p{L}\\p{N}])");
            if (pattern.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithAny(String text, String... prefixes) {
        for (String prefix : prefixes) {
            if (text.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static int matchedTermCount(String text, List<String> terms, SummaryLanguage language) {
        Set<String> tokens = new LinkedHashSet<>(RagQuestionTerms.contentTerms(text, language));
        int matched = 0;
        for (String term : terms) {
            if (tokens.contains(term) || language != SummaryLanguage.VI && matchesInflection(tokens, term)) {
                matched++;
            }
        }
        return matched;
    }

    private static boolean matchesInflection(Set<String> tokens, String term) {
        if (term.length() < 4) {
            return false;
        }
        for (String suffix : EN_INFLECTION_SUFFIXES) {
            if (tokens.contains(term + suffix)
                    || term.length() >= 4 + suffix.length() && term.endsWith(suffix)
                    && tokens.contains(term.substring(0, term.length() - suffix.length()))) {
                return true;
            }
        }
        return false;
    }

    private static List<Span> sentences(String content) {
        List<Span> result = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < content.length(); index++) {
            char current = content.charAt(index);
            boolean punctuationEnd = ".!?".indexOf(current) >= 0
                    && (index + 1 == content.length() || Character.isWhitespace(content.charAt(index + 1)));
            boolean newlineEnd = current == '\n' || current == '\r';
            if (!punctuationEnd && !newlineEnd) {
                continue;
            }
            addTrimmed(result, content, start, index + 1);
            start = index + 1;
        }
        addTrimmed(result, content, start, content.length());
        return List.copyOf(result);
    }

    private static void addTrimmed(List<Span> output, String content, int start, int end) {
        while (start < end && Character.isWhitespace(content.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(content.charAt(end - 1))) {
            end--;
        }
        if (start < end) {
            output.add(new Span(start, end));
        }
    }

    private static Window centeredWindow(String sentence, List<String> terms, int maxCodePoints) {
        int length = codePoints(sentence);
        if (length <= maxCodePoints) {
            return new Window(0, sentence.length());
        }
        String lower = sentence.toLowerCase(Locale.ROOT);
        int pivot = -1;
        for (String term : terms) {
            int position = lower.indexOf(term.toLowerCase(Locale.ROOT));
            if (position >= 0 && (pivot < 0 || position < pivot)) {
                pivot = position;
            }
        }
        int pivotCodePoint = pivot < 0 ? 0 : sentence.codePointCount(0, pivot);
        int startCodePoint = Math.max(0, pivotCodePoint - maxCodePoints / 3);
        startCodePoint = Math.min(startCodePoint, Math.max(0, length - maxCodePoints));
        int endCodePoint = Math.min(length, startCodePoint + maxCodePoints);
        int start = sentence.offsetByCodePoints(0, startCodePoint);
        int end = sentence.offsetByCodePoints(0, endCodePoint);
        return new Window(start, end);
    }

    private static int leadingWhitespace(String trimmed, String original) {
        int leading = 0;
        while (leading < original.length()
                && leading < trimmed.length() + original.length()
                && Character.isWhitespace(original.charAt(leading))) {
            leading++;
        }
        return leading;
    }

    private static String truncateTail(String value, int maxCodePoints) {
        if (codePoints(value) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private static int codePoints(String text) {
        return text == null ? 0 : text.codePointCount(0, text.length());
    }

    private enum ValueType {
        PHONE,
        EMAIL,
        URL,
        NUMBER
    }

    private record ExactMatch(ValueType type, String value, int start, int end) {
    }

    private record Span(int start, int end) {
    }

    private record Window(int start, int end) {
    }

    /** Small local facade to keep interrogative detection independent of LLM extraction. */
    private static final class CueLike {
        private static boolean interrogative(String folded) {
            return folded.endsWith("?")
                    || startsWithAny(folded, "what ", "when ", "where ", "who ", "which ", "how ")
                    || startsWithAny(folded, "cai gi ", "khi nao ", "o dau ", "ai ", "nhu the nao ");
        }
    }

    public record Result(String answer, AskExtraction extraction, boolean exactValue, double coverage,
                  boolean conflictingValues) {
    }
}
