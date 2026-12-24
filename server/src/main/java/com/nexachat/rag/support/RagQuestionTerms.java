package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.StopWords;
import com.nexachat.summary.engine.support.Tokenizer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.model.RagCapacityLookup;
import com.nexachat.rag.model.RagRelationLookup;
import com.nexachat.rag.model.RagVietnamesePlaceLookup;
/** Folded content terms used for lexical retrieval and MMR similarity. */
public final class RagQuestionTerms {

    private static final Set<String> EN_QUERY_SCAFFOLD_TERMS = Set.of(
            "about", "tell", "find", "explain", "need", "detail", "details", "remind",
            "give", "show", "please", "exact", "exactly", "how", "much", "many",
            "decide", "decided", "describe", "want", "know", "should");
    private static final Pattern EN_CLOCK_CUE = Pattern.compile(
            "(?iu)^\\s*(?:what\\s+time\\b(?!\\s+(?:zone|frame)\\b)|when['’]s\\b)");
    private static final Pattern EN_OPENING_LOCATION = Pattern.compile(
            "(?iu)^\\s*where\\s+(?:should|does|will|can)\\b[^\\r\\n?]*\\bopen\\s*[?!]*\\s*$");
    private static final Pattern EN_SEATING_CAPACITY = Pattern.compile(
            "(?iu)\\bhow\\s+many\\s+people\\b[^\\r\\n?]*\\bseat\\s*[?!]*\\s*$");
    private static final Pattern EN_POLITE_LOCATION = Pattern.compile(
            "(?iu)\\A\\s*where\\s*,\\s*(?:by any chance|if you know)\\s*,\\s*"
                    + "(?:is|are)\\s+(?:the\\s+)?(?<subject>[^,;?!\\r\\n]+?)\\s*[?!]*\\s*\\z");
    private static final Pattern VI_POLITE_LOCATION = Pattern.compile(
            "(?iu)\\A\\s*(?:(?:bạn|anh|chị)\\s+có\\s+(?:nhớ|biết)\\s+"
                    + "|(?:bạn|anh|chị)\\s+cho\\s+(?:tôi|mình)\\s+hỏi\\s+)"
                    + "(?<subject>[^,;?!\\r\\n]+?)\\s+(?:ở|tại)\\s+đâu"
                    + "(?:\\s+(?:không|nhỉ))?\\s*[?!]*\\s*\\z");
    private static final Pattern EN_DIRECT_LOCATION = Pattern.compile(
            "(?iu)\\A\\s*where\\s+(?:is|are)\\s+(?:the\\s+)?(?<subject>[^,;?!\\r\\n]+?)\\s*[?!]*\\s*\\z");
    private static final Pattern LOCATION_PROPOSAL = Pattern.compile(
            "(?iuU)\\b(?:propos(?:ed|al)|tentative|dự kiến|du kien|đề xuất|de xuat)\\b");
    private static final Pattern NON_LOCATION_SUBJECT = Pattern.compile(
            "(?iuU)\\b(?:code|password|pin|link|phone|e-?mail|serial|tracking|key|mã|mật khẩu|"
                    + "liên kết|đường dẫn|điện thoại|số lượng|bao nhiêu|là gì|or|hoặc)\\b|[\\p{N}]");
    private static final Set<String> VI_QUERY_SCAFFOLD_TERMS = Set.of(
            "gi", "nao", "biet", "giup", "xin", "can", "muon");
    /** Folded interrogatives stripped from provider-first salient terms: they never appear in answer messages. */
    public static final Set<String> PROVIDER_FIRST_QUESTION_WORDS = Set.of(
            "ai", "khi", "dau", "may", "sao", "vay", "nhi", "nhe", "la", "co", "khong",
            "a", "ban", "da", "dang", "tung", "roi", "duoc", "voi",
            "moi", "vua", "noi", "nhan", "bao", "nha", "nguoi",
            "who", "what", "when", "where", "which", "why", "whom", "whose",
            "is", "are", "was", "were", "the", "does", "did", "do");
    private static final List<String> VI_QUERY_SCAFFOLD_PHRASES = List.of(
            "giai thich", "tim kiem", "tim hieu", "tim cach", "bao nhieu", "chi tiet",
            "vui long", "the nao", "khi nao", "goi y", "keo dai", "may ngay", "bao lau");
    // Match before folding to preserve words such as "ở đầu", "máy" and the name "Nhi".
    public static final String VI_PLACE_VALUE = "(?:đâu|dau|(?:chỗ|cho|phòng|phong|địa điểm|dia diem)\\s+(?:nào|nao))";
    private static final Pattern VI_DIRECT_LOCATION = Pattern.compile(
            "(?iu)\\A\\s*(?<subject>[^,;?!\\r\\n]+?)\\s+(?:ở|tại)\\s+"
                    + VI_PLACE_VALUE + "(?:\\s+nhỉ)?\\s*[?!]*\\s*\\z");
    private static final Pattern VI_PLACE_CUE = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:ở|o|tại|tai)\\s+" + VI_PLACE_VALUE + "(?![\\p{L}\\p{N}])");
    private static final Pattern VI_CLOCK_CUE = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(?:(?:lúc|luc)\\s+)?"
                    + "(?:mấy\\s+giờ|mấy\\s+gio|may\\s+giờ|may\\s+gio)(?![\\p{L}\\p{N}])");
    private static final Pattern VI_DEMONSTRATIVE_FRAME = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])"
                    + "(?:(?:việc|viec|cái|cai|chuyện|chuyen|điều|dieu|vấn\\s+đề|van\\s+de|vụ|vu|"
                    + "sự\\s+việc|su\\s+viec)\\s+(?:này|nay|đó|do|ấy|ay|kia|nọ|no|đấy|day)|"
                    + "(?:cái|cai|chuyện|chuyen|điều|dieu|vụ|vu)\\s+(?:kia|nọ|no|ấy|ay))"
                    + "(?![\\p{L}\\p{N}])");
    private static final Pattern VI_AGENT_CUE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:[Dd]o|[Bb]ởi|[Bb]oi)\\s+ai(?![\\p{L}\\p{N}])");
    private static final Pattern VI_QUESTION_PARTICLE = Pattern.compile("(?iu)\\s+nhỉ\\s*(?=[?!]*\\z)");
    private static final Pattern VI_LOCATION_SUBJECT_CONJUNCTION = Pattern.compile(
            "(?iu)\\s+(?:và|va|với|voi)\\s*\\z");
    private static final Pattern VI_POLITE_REQUEST = Pattern.compile(
            "(?iu)\\A\\s*(?:(?:xin\\s+)?(?:(?:bạn|anh|chị)\\s+)?vui\\s+lòng\\s+)?"
                    + "(?:tìm\\s+giúp\\s+(?:mình|tôi|em)|cho\\s+(?:mình|tôi|em)\\s+biết)"
                    + "(?:\\s+chính\\s+xác)?\\s+");

    private RagQuestionTerms() {
    }

    public static List<String> extract(String question, SummaryLanguage language, int limit) {
        return contentTerms(question, language).stream()
                .distinct()
                .limit(Math.max(1, limit))
                .toList();
    }

    /**
     * Cue-clean content terms for open/provider retrieval: interrogatives, place/clock/agent
     * cues and demonstrative frames are removed before the term limit is applied so they do
     * not crowd out the words that actually identify the evidence.
     */
    public static List<String> openTerms(String question, SummaryLanguage language, int limit) {
        return answerTerms(question, language, limit);
    }

    public static boolean hasVietnamesePlaceOrTimeCue(String question) {
        return hasVietnamesePlaceCue(question) || hasVietnameseClockCue(question);
    }

    public static boolean hasVietnamesePlaceCue(String question) {
        return VI_PLACE_CUE.matcher(Tokenizer.nfc(question)).find();
    }

    public static boolean hasVietnameseClockCue(String question) {
        return VI_CLOCK_CUE.matcher(Tokenizer.nfc(question)).find();
    }

    public static boolean hasEnglishClockCue(String question, SummaryLanguage language) {
        return language == SummaryLanguage.EN && EN_CLOCK_CUE.matcher(Tokenizer.nfc(question)).find();
    }

    public static boolean asksWhereSomethingOpens(String question, SummaryLanguage language) {
        return language == SummaryLanguage.EN && EN_OPENING_LOCATION.matcher(Tokenizer.nfc(question)).matches();
    }

    public static boolean asksSeatingCapacity(String question, SummaryLanguage language) {
        return language == SummaryLanguage.EN && EN_SEATING_CAPACITY.matcher(Tokenizer.nfc(question)).find();
    }

    public static List<String> answerTerms(String question, SummaryLanguage language, int limit) {
        RagRelationLookup relation = RagRelationLookup.parse(question, language);
        if (relation != null) {
            return extract(relation.searchText(), language, limit);
        }
        RagCapacityLookup capacity = RagCapacityLookup.parse(question, language);
        if (capacity != null) {
            return extract(capacity.subject() + " " + capacity.unit(), language, limit);
        }
        if (language != SummaryLanguage.VI) {
            String prepared = RagQuestionNormalizer.prepareQuestion(question, false);
            String subject = hasEnglishClockCue(prepared, language)
                    ? EN_CLOCK_CUE.matcher(Tokenizer.nfc(prepared)).replaceFirst(" ") : prepared;
            return extract(subject, language, Integer.MAX_VALUE).stream()
                    .filter(term -> !EN_QUERY_SCAFFOLD_TERMS.contains(term))
                    .limit(Math.max(1, limit))
                    .toList();
        }

        String prepared = RagQuestionNormalizer.prepareQuestion(question, true);
        String withoutFrames = VI_DEMONSTRATIVE_FRAME.matcher(prepared).replaceAll(" ");
        String withoutCues = VI_POLITE_REQUEST.matcher(Tokenizer.nfc(withoutFrames)).replaceFirst("");
        withoutCues = VI_PLACE_CUE.matcher(withoutCues).replaceAll(" ");
        withoutCues = VI_CLOCK_CUE.matcher(withoutCues).replaceAll(" ");
        withoutCues = VI_AGENT_CUE.matcher(withoutCues).replaceAll(" ");
        withoutCues = VI_QUESTION_PARTICLE.matcher(withoutCues).replaceFirst("");
        String normalized = " " + RagQuestionNormalizer.normalize(withoutCues) + " ";
        Set<String> scaffold = new HashSet<>(VI_QUERY_SCAFFOLD_TERMS);
        for (String phrase : VI_QUERY_SCAFFOLD_PHRASES) {
            if (normalized.contains(" " + phrase + " ")) {
                scaffold.addAll(List.of(phrase.split(" ")));
            }
        }
        List<String> terms = extract(withoutCues, language, Integer.MAX_VALUE);
        if (!terms.isEmpty() && terms.getFirst().equals("tim")) {
            scaffold.add("tim");
        }
        return terms.stream()
                .filter(term -> !scaffold.contains(term))
                .limit(Math.max(1, limit))
                .toList();
    }

    public static List<String> answerTerms(String question, SummaryLanguage language, int limit, boolean namedSpeaker) {
        String subject = boundLocationSubject(question, language, namedSpeaker);
        return subject == null ? answerTerms(question, language, limit) : answerTerms(subject, language, limit);
    }

    public static String boundLocationSubject(String question, SummaryLanguage language, boolean namedSpeaker) {
        String subject = namedSpeaker ? null : politeLocationSubject(question, language);
        if (subject != null || RagVietnamesePlaceLookup.parse(question, language, namedSpeaker) != null) {
            return subject;
        }
        Pattern form = language == SummaryLanguage.EN ? EN_DIRECT_LOCATION
                : language == SummaryLanguage.VI ? VI_DIRECT_LOCATION : null;
        subject = locationSubject(question, language, form);
        return subject == null || LOCATION_PROPOSAL.matcher(subject).find() ? null : subject;
    }

    public static String politeLocationSubject(String question, SummaryLanguage language) {
        Pattern wrapper = language == SummaryLanguage.EN ? EN_POLITE_LOCATION
                : language == SummaryLanguage.VI ? VI_POLITE_LOCATION : null;
        return locationSubject(question, language, wrapper);
    }

    private static String locationSubject(String question, SummaryLanguage language, Pattern wrapper) {
        if (wrapper == null) return null;
        Matcher match = wrapper.matcher(Tokenizer.nfc(question));
        if (!match.matches()) return null;
        String subject = match.group("subject").strip();
        if (language == SummaryLanguage.VI) {
            subject = VI_CLOCK_CUE.matcher(subject).replaceAll(" ").strip();
            subject = VI_LOCATION_SUBJECT_CONJUNCTION.matcher(subject).replaceFirst("").strip();
        }
        return NON_LOCATION_SUBJECT.matcher(subject).find() || extract(subject, language, 2).size() < 2
                ? null : subject;
    }

    public static List<String> contentTerms(String text, SummaryLanguage language) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        com.nexachat.summary.engine.model.SummaryLanguage engineLanguage =
                language == null
                        ? com.nexachat.summary.engine.model.SummaryLanguage.AUTO
                        : com.nexachat.summary.engine.model.SummaryLanguage.valueOf(language.name());
        return RagQuestionNormalizer.segmentedTokens(text).stream()
                .filter(token -> token.folded().length() > 1)
                .filter(token -> !token.folded().codePoints().allMatch(Character::isDigit))
                .filter(token -> !StopWords.contains(token.original(), token.folded(), engineLanguage))
                .map(Tokenizer.Token::folded)
                .toList();
    }
}
