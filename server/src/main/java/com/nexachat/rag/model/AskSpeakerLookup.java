package com.nexachat.rag.model;

import com.nexachat.summary.engine.support.Tokenizer;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** Explicit attribution or named recent-speech query supplied in the question, resolved locally to an eligible sender. */
public record AskSpeakerLookup(String name, String question, boolean ambiguous, boolean recentSpeech) {
    public AskSpeakerLookup(String name, String question, boolean ambiguous) {
        this(name, question, ambiguous, false);
    }

    private static final String NAME_CHARACTERS = "[\\p{L}\\p{M}\\p{Nd} .’'_-]";
    private static final String NAME = "(?<name>" + NAME_CHARACTERS + "{1,60}?)";
    private static final String VI_ATTRIBUTION = "theo (?:chính )?lời(?: của)?";
    private static final String NAME_WORD = "\\p{Lu}[\\p{L}\\p{M}\\p{Nd}’'_-]*";
    private static final String VI_PROPER_NAME = "(?<name>(?-i:" + NAME_WORD + "(?: " + NAME_WORD + "){0,5}))";
    private static final String VI_RECENT_MODIFIERS =
            "(?:(?:vừa|mới|vừa\\s+mới|đã|đang|từng)\\s+)?(?:nói|nhắn|bảo|gửi|chia\\s+sẻ|đăng|viết)"
                    + "(?:\\s+(?:những|các|mấy|cái|ra|lại|cho\\s+(?:mình|tôi|nhóm|bạn)))*"
                    + "(?:\\s+(?:(?:bức|tấm|cái|file|tệp|đoạn)\\s+)?(?:ảnh|hình|hình\\s+ảnh|video|clip|file|tệp|tài\\s+liệu|"
                    + "tin\\s+nhắn|tin|sticker|nhãn\\s+dán|ghi\\s+âm|âm\\s+thanh|vị\\s+trí|danh\\s+bạ|link|liên\\s+kết|chuyện|câu|thứ))?"
                    + "\\s+gì"
                    + "(?:\\s+(?:hôm\\s+nay|hôm\\s+qua|tối\\s+qua|gần\\s+đây|mới\\s+đây|trong\\s+nhóm|vậy|thế|á|ạ|nhỉ|nha|bạn|nhé|không|hả|đó|rồi|chưa))*";
    private static final Pattern VI_RECENT_SPEECH = Pattern.compile(
            "(?iu)\\A" + VI_PROPER_NAME + "\\s+" + VI_RECENT_MODIFIERS + "\\s*[?!]*\\s*\\z");
    // Colloquial Vietnamese often puts a kinship/address noun and a resumptive
    // pronoun around the member name: "Thằng cu Huy này nó nói gì á bạn".
    // The question is accent-folded for matching, but folding preserves UTF-16
    // layout so the captured name is sliced from the original NFC text. This
    // pattern is a soft candidate only: callers resolve the name and otherwise
    // keep the ordinary retrieval route.
    private static final String VI_COLLOQUIAL_LEAD =
            "(?:(?:cho\\s+(?:minh|toi|em|anh|chi|tui)\\s+hoi|hoi(?:\\s+(?:cai|chut))?"
                    + "|the|vay|con|ban\\s+oi|hom\\s+qua|toi\\s+qua|hom\\s+nay|sang\\s+nay|chieu\\s+nay|toi\\s+nay"
                    + "|moi\\s+day|gan\\s+day|e|o)\\s+)*";
    private static final String VI_COLLOQUIAL_TITLE =
            "(?:cai\\s+)?(?:thang|con|be|co|chu|bac|anh|chi|em|ban|ong|ba|cau|mo|di|chau|chang|nang|nhoc|nho|thim|cu|nhi|dua)"
                    + "(?:\\s+(?:cu|be|nhoc|con|hoc|nho|nhi|ti|cung|ban|em|ku|anh|chi)){0,2}";
    private static final String VI_COLLOQUIAL_NAME =
            "(?<name>[\\p{L}\\p{M}\\p{Nd}._’'-]{1,30}(?:\\s+[\\p{L}\\p{M}\\p{Nd}._’'-]{1,30}){0,5}?)";
    private static final String VI_COLLOQUIAL_REFERENCE =
            "(?:\\s+(?:oi|a))?"
                    + "(?:\\s+(?:nay|do|kia|ay|no))?"
                    + "(?:\\s+(?:no|han|y|ong\\s+ay|ba\\s+ay|co\\s+ay|chu\\s+ay|bac\\s+ay|anh\\s+ay|chi\\s+ay|em\\s+ay|ban\\s+ay|nguoi\\s+ta))?";
    private static final String VI_COLLOQUIAL_MODIFIERS =
            "(?:(?:vua\\s+roi|moi\\s+day|gan\\s+day|hom\\s+qua|toi\\s+qua|hom\\s+nay|sang\\s+nay|chieu\\s+nay|toi\\s+nay"
                    + "|vua|moi|da|dang|tung|co|con|van|cu|lai|hay|thuong)\\s+)*"
                    + "(?:noi|nhan|bao|ke|gui|chia\\s+se|dang|viet|tra\\s+loi|hoi|phan\\s+hoi|binh\\s+luan|rep|reply|comment)"
                    + "(?:\\s+la)?"
                    + "(?:\\s+(?:nhung|cac|may|cai|ra|lai|cho\\s+(?:minh|toi|nhom|ban|anh|chi|em)|biet))*"
                    + "(?:\\s+(?:(?:buc|tam|cai|file|tep|doan)\\s+)?(?:anh|hinh|hinh\\s+anh|video|clip|file|tep|tai\\s+lieu|"
                    + "tin\\s+nhan|tin|sticker|nhan\\s+dan|ghi\\s+am|am\\s+thanh|vi\\s+tri|danh\\s+ba|link|lien\\s+ket|chuyen|cau|thu))?"
                    + "(?:\\s+(?:cho|voi)\\s+(?:minh|toi|ban|em|anh|chi|nhom|tui|moi\\s+nguoi|ca\\s+nhom))?"
                    + "\\s+(?:gi|nao|chua|khong)"
                    + "(?:\\s+(?:cho|voi)\\s+(?:minh|toi|ban|em|anh|chi|nhom|tui|moi\\s+nguoi|ca\\s+nhom))?"
                    + "(?:\\s+(?:ve(?:\\s+(?:viec|chuyen))?|lien\\s+quan\\s+(?:den|toi))\\s+(?<topic>.+?))?"
                    + "(?:\\s+(?:hom\\s+nay|hom\\s+qua|toi\\s+qua|sang\\s+nay|chieu\\s+nay|toi\\s+nay|gan\\s+day|moi\\s+day"
                    + "|trong\\s+nhom|moi\\s+nguoi|ca\\s+nha|vay|the|a|nhe|nha|ban|khong|ha|do|roi|chua|co|ma|da|di|coi"
                    + "|nhen|nho|oi|v|z|b|nua|nao|kia|day|nhi|mng|mn|xong"
                    + "|gan\\s+nhat|moi\\s+nhat|cuoi\\s+cung|sau\\s+cung|gan\\s+day\\s+nhat|moi\\s+day\\s+nhat"
                    + "|voi\\s+(?:ban|minh|toi|em|anh|chi|nhom|moi\\s+nguoi|ca\\s+nhom)"
                    + "|cho\\s+(?:ban|minh|toi|em|anh|chi|nhom|moi\\s+nguoi|ca\\s+nhom)))*";
    private static final String VI_COLLOQUIAL_TAIL = "[\\s\\p{P}\\p{S}]*\\z";
    private static final Pattern VI_COLLOQUIAL_RECENT_SPEECH = Pattern.compile(
            "(?iu)\\A\\s*" + VI_COLLOQUIAL_LEAD + VI_COLLOQUIAL_TITLE
                    + "\\s+" + VI_COLLOQUIAL_NAME
                    + VI_COLLOQUIAL_REFERENCE
                    + "\\s+" + VI_COLLOQUIAL_MODIFIERS
                    + VI_COLLOQUIAL_TAIL);
    private static final Pattern VI_NAMED_RECENT_SPEECH = Pattern.compile(
            "(?iu)\\A\\s*" + VI_COLLOQUIAL_LEAD + VI_COLLOQUIAL_NAME
                    + VI_COLLOQUIAL_REFERENCE
                    + "\\s+" + VI_COLLOQUIAL_MODIFIERS
                    + VI_COLLOQUIAL_TAIL);
    /** Lower-case grammar words that must not be mistaken for a member name. */
    private static final Set<String> VI_COLLOQUIAL_GRAMMAR_WORDS = Set.of(
            "nay", "do", "kia", "ay", "no", "han", "y", "vay", "the", "gi", "a", "nhe", "nha",
            "khong", "roi", "chua", "vua", "moi", "co", "nua", "nao",
            "oi", "v", "z", "b", "day", "nhen", "nhung", "cac", "may", "ra", "lai", "cung",
            "nguoi", "ta", "hom", "qua", "toi", "trong", "nhom", "sau", "truoc", "biet", "nghe",
            "se", "la", "cho", "voi", "cua", "di", "coi", "mng", "mn");
    /** Lower-case grammar words that may be real member names when properly capitalised. */
    private static final Set<String> VI_COLLOQUIAL_AMBIGUOUS_WORDS = Set.of(
            "dang", "tung", "sang", "chieu", "ha", "nhi", "mai");
    /** Lower-case first-person/general pronouns are never member names. */
    private static final Set<String> VI_COLLOQUIAL_PRONOUN_WORDS = Set.of(
            "minh", "toi", "ta", "tui", "ai");
    /** Address/kinship words that are not names when used without a leading title. */
    private static final Set<String> VI_COLLOQUIAL_ADDRESS_WORDS = Set.of(
            "anh", "chi", "em", "ban", "co", "chu", "bac", "ong", "ba", "con", "be", "cu", "cau",
            "mo", "di", "chau", "chang", "nang", "nhoc", "nho", "thim", "dua", "thang",
            "toi", "y", "ta", "nguoi");
    private static final Pattern REPORTED_RECIPIENT = Pattern.compile(
            "^(?:(?:cho|voi|cua)\\s+(?:minh|toi|ban|em|anh|chi|nhom|tui|ta|chung\\s+ta|moi\\s+nguoi)\\s+)+");
    private static final Pattern INTERROGATIVE_GI_FACT = Pattern.compile(
            "^(?:(?:cai|nhung|dieu|chuyen|cau)\\s+)?gi(?:\\s|$).*");
    private static final Pattern INTERROGATIVE_ONLY_FACT = Pattern.compile(
            "^(?:ai|dau|o\\s+dau|nao|sao|the\\s+nao|nhu\\s+the\\s+nao|bao\\s+gio|khi\\s+nao|may\\s+gio|bao\\s+nhieu"
                    + "|lam\\s+sao|vi\\s+sao|tai\\s+sao|lam\\s+gi)(?:\\s+(?:vay|the|a|ha|nhi|nhe|nha|ban|day|do|roi|chua|co|khong|z|v))*$");
    private static final Pattern EN_RECENT_SPEECH = Pattern.compile(
            "(?iu)\\Awhat"
                    + "(?:\\s+(?:photos?|images?|pictures?|videos?|clips?|files?|documents?|stickers?|messages?|links?|location))?"
                    + "\\s+(?:did|has)\\s+(?<name>" + NAME_WORD + "(?:\\s+" + NAME_WORD + "){0,3})"
                    + "\\s+(?:just\\s+|recently\\s+|last\\s+)?(?:say|said|send|sent|share|shared|write|written|message|messaged)"
                    + "(?:\\s+(?:just\\s+now|recently|last|today|yesterday))?\\s*[?!]*\\s*\\z");
    // A member can be named naturally instead of with an attribution phrase:
    // "Minh Khoa sẽ gửi gì?". These are soft candidates: callers must confirm
    // the name resolves to one eligible speaker and otherwise keep treating
    // the question normally. English named questions stay on the provider-first
    // route, where member names are rewritten to sender labels.
    private static final Pattern VI_NAMED_FACT = Pattern.compile(
            "(?iu)\\A" + VI_PROPER_NAME
                    + "\\s+(?<fact>(?:(?:sẽ|đã|vừa|mới|đang|sắp|hay|thường|có|cũng)\\s+)*"
                    + "(?:gửi|nói|nhắn|bảo|kể|làm|viết|chọn|đặt|mua|đi|hỏi|trả lời|đề xuất|xác nhận|"
                    + "phụ trách|đồng ý|quyết định|báo|nhắc|đổi|xoá|xóa|chia sẻ|phản hồi|đăng|bình luận)"
                    + "(?![\\p{L}\\p{M}\\p{Nd}]).*)\\z");
    private static final Pattern SPEECH_TOPIC_FACT = Pattern.compile(
            "(?iu)\\A(?:(?:sẽ|đã|vừa|mới|đang|sắp|hay|thường|có|cũng)\\s+)*"
                    + "(?:nói|nhắn|bảo|kể|gửi|chia\\s+sẻ|đăng|viết|trả\\s+lời|hỏi|phản\\s+hồi|nhắc|báo)"
                    + "(?:\\s+(?:cho\\s+(?:mình|tôi|em|anh|chị)\\s+)?(?:biết|nghe))?"
                    + "(?:\\s+(?:những|các|cái|mấy))?"
                    + "(?:\\s+(?:là|rằng))?"
                    + "(?:\\s+gì)?"
                    + "\\s+(?:về(?:\\s+(?:việc|chuyện))?|liên\\s+quan\\s+(?:đến|tới)|về\\s+cái)\\s+"
                    + "(?<topic>.+)\\z");
    private static final Pattern PREFIX = Pattern.compile(
            "(?iu)\\A(?:according to|" + VI_ATTRIBUTION + ")\\s+" + NAME + "\\s*,\\s*(?<fact>.+)\\z");
    private static final Pattern VI_SPEAKER_CONNECTOR = Pattern.compile(
            "(?iu)\\A" + VI_ATTRIBUTION + "\\s+(?<name>" + NAME_CHARACTERS + "{1,60})"
                    + "\\s+(?<connector>thì)\\s+(?<fact>.+)\\z");
    // Bare "theo" also introduces documents and schedules. Require a name-shaped label
    // before treating the shorter question as a person attribution.
    private static final Pattern VI_SHORT_ATTRIBUTION = Pattern.compile(
            "(?iu)\\Atheo\\s+" + VI_PROPER_NAME + "\\s+(?<connector>thì)\\s+(?<fact>.+)\\z");
    private static final Pattern VI_REPORTED_QUESTION = Pattern.compile(
            "(?iu)\\A" + VI_PROPER_NAME + "\\s+(?:(?:nhắn|bảo)(?:\\s+là)?|nói\\s+(?:là|rằng))\\s+(?<fact>.+)\\z");
    private static final Pattern VI_CONNECTOR_TOKEN = Pattern.compile("(?iu)(?<!\\S)thì(?!\\S)");
    private static final Pattern OWN_MESSAGE = Pattern.compile(
            "(?iu)\\Ain (?:her|his|their) own (?:message|words),\\s*"
                    + "(?<query>(?:what|when|where|which|how many|how much) did)\\s+" + NAME
                    + "\\s+(?<fact>(?:finish|complete|say|confirm|choose|decide|state|schedule|set|report|announce)\\b.*)\\z");

    public static AskSpeakerLookup parse(String question) {
        String normalized = Tokenizer.nfc(question);
        Matcher prefix = PREFIX.matcher(normalized);
        if (prefix.matches() && !prefix.group("fact").isBlank()) {
            return new AskSpeakerLookup(prefix.group("name").strip(), prefix.group("fact").strip(), false);
        }
        Matcher conversational = VI_SPEAKER_CONNECTOR.matcher(normalized);
        if (!conversational.matches()) {
            conversational = VI_SHORT_ATTRIBUTION.matcher(normalized);
        }
        if (conversational.matches() && !conversational.group("fact").isBlank()) {
            String name = conversational.group("name").strip();
            String fact = conversational.group("fact").strip();
            boolean ambiguous = ambiguousConnector(name, conversational.group("connector"), fact);
            return new AskSpeakerLookup(name, fact, ambiguous);
        }
        Matcher reported = VI_REPORTED_QUESTION.matcher(normalized);
        if (reported.matches() && !reported.group("fact").isBlank()
                && !interrogativeFact(reported.group("fact"))) {
            return new AskSpeakerLookup(reported.group("name"), reported.group("fact").strip(), false);
        }
        Matcher own = OWN_MESSAGE.matcher(normalized);
        if (own.matches()) {
            return new AskSpeakerLookup(own.group("name").strip(), own.group("query") + " they " + own.group("fact"), false);
        }
        Matcher viRecent = VI_RECENT_SPEECH.matcher(normalized);
        if (viRecent.matches()) {
            return new AskSpeakerLookup(viRecent.group("name").strip(), normalized, false, true);
        }
        Matcher enRecent = EN_RECENT_SPEECH.matcher(normalized);
        if (enRecent.matches()) {
            return new AskSpeakerLookup(enRecent.group("name").strip(), normalized, false, true);
        }
        return null;
    }

    /** Soft speaker mention: callers resolve the name and ignore the candidate when it is not a member. */
    public static AskSpeakerLookup parseMention(String question) {
        if (question == null || question.isBlank()) {
            return null;
        }
        String normalized = Tokenizer.nfc(question);
        AskSpeakerLookup colloquial = parseColloquialRecentSpeech(normalized);
        if (colloquial != null) {
            return colloquial;
        }
        Matcher vi = VI_NAMED_FACT.matcher(normalized);
        if (vi.matches() && !vi.group("fact").isBlank()) {
            String fact = vi.group("fact").strip();
            Matcher topic = SPEECH_TOPIC_FACT.matcher(fact);
            if (topic.matches() && !topic.group("topic").isBlank()) {
                fact = topic.group("topic").strip();
            }
            return new AskSpeakerLookup(vi.group("name").strip(), fact, false);
        }
        return null;
    }

    /**
     * Colloquial titled recent-speech mention, matched on layout-preserving
     * accent-folded text so the name is sliced from the original NFC question.
     */
    private static AskSpeakerLookup parseColloquialRecentSpeech(String normalized) {
        String folded = foldAccentsPreservingLayout(normalized);
        Matcher matcher = VI_COLLOQUIAL_RECENT_SPEECH.matcher(folded);
        if (matcher.matches()) {
            String foldedName = matcher.group("name").strip();
            String name = normalized.substring(matcher.start("name"), matcher.end("name")).strip();
            if (validColloquialName(foldedName, name, false)) {
                return colloquialMatch(matcher, normalized, name);
            }
        }
        matcher = VI_NAMED_RECENT_SPEECH.matcher(folded);
        if (!matcher.matches()) {
            return null;
        }
        String foldedName = matcher.group("name").strip();
        String name = normalized.substring(matcher.start("name"), matcher.end("name")).strip();
        if (!validColloquialName(foldedName, name, true)) {
            return null;
        }
        return colloquialMatch(matcher, normalized, name);
    }

    private static AskSpeakerLookup colloquialMatch(Matcher matcher, String normalized, String name) {
        if (matcher.group("topic") != null) {
            String topic = normalized.substring(matcher.start("topic"), matcher.end("topic")).strip();
            if (!topic.isEmpty()) {
                return new AskSpeakerLookup(name, topic, false);
            }
        }
        return new AskSpeakerLookup(name, normalized.strip(), false, true);
    }

    /** True when a reported-speech tail is itself just a recent-speech question ("gì ..."). */
    private static boolean interrogativeFact(String fact) {
        String folded = Tokenizer.foldForMatching(fact)
                .replaceAll("[^\\p{L}\\p{Nd}\\s]+", " ")
                .replaceAll("\\s+", " ")
                .strip();
        String withoutRecipient = REPORTED_RECIPIENT.matcher(folded).replaceFirst("")
                .replaceFirst("^(?:(?:biet|nghe|la)\\s+)+", "")
                .strip();
        return INTERROGATIVE_GI_FACT.matcher(withoutRecipient).matches()
                || INTERROGATIVE_ONLY_FACT.matcher(withoutRecipient).matches();
    }

    private static boolean validColloquialName(String foldedName, String name, boolean untitled) {
        if (name == null || name.codePointCount(0, name.length()) < 2
                || name.codePoints().noneMatch(Character::isLetter)) {
            return false;
        }
        String[] tokens = foldedName.split("\\s+");
        if (tokens.length == 0 || tokens.length > 6) {
            return false;
        }
        if (untitled && tokens.length == 1) {
            String single = tokens[0].toLowerCase(Locale.ROOT);
            if (VI_COLLOQUIAL_GRAMMAR_WORDS.contains(single)
                    || VI_COLLOQUIAL_ADDRESS_WORDS.contains(single)
                    || (tokens[0].equals(single)
                        && (VI_COLLOQUIAL_AMBIGUOUS_WORDS.contains(single)
                            || VI_COLLOQUIAL_PRONOUN_WORDS.contains(single)))) {
                return false;
            }
        }
        boolean allAddressWords = true;
        for (String token : tokens) {
            String lower = token.toLowerCase(Locale.ROOT);
            if (VI_COLLOQUIAL_GRAMMAR_WORDS.contains(lower)
                    || (token.equals(lower) && VI_COLLOQUIAL_AMBIGUOUS_WORDS.contains(lower))) {
                return false;
            }
            if (!VI_COLLOQUIAL_ADDRESS_WORDS.contains(lower)) {
                allAddressWords = false;
            }
        }
        return !(untitled && allAddressWords);
    }

    /** Folds Vietnamese accents one-to-one per UTF-16 unit so regex offsets still index {@code text}. */
    private static String foldAccentsPreservingLayout(String text) {
        StringBuilder folded = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            int width = Character.charCount(codePoint);
            if (width == 1) {
                char value = (char) codePoint;
                if (value == ',' || value == ';' || value == ':' || value == '"' || value == '“' || value == '”') {
                    folded.append(' ');
                } else if (value == 'đ' || value == 'Đ') {
                    folded.append(value == 'đ' ? 'd' : 'D');
                } else {
                    String decomposed = Normalizer.normalize(
                            String.valueOf(value), Normalizer.Form.NFD);
                    folded.append(decomposed.isEmpty() ? value : decomposed.charAt(0));
                }
            } else {
                folded.appendCodePoint(codePoint);
            }
            index += width;
        }
        return folded.toString();
    }

    public static boolean matchesSpeakerName(String displayName, String query) {
        String target = normalizedName(displayName);
        String needle = normalizedName(query);
        if (target.isEmpty() || needle.isEmpty()) {
            return false;
        }
        if (target.equals(needle)) {
            return true;
        }
        if (matchesTokenSequence(nameTokens(target), nameTokens(needle))) {
            return true;
        }
        String foldedTarget = Tokenizer.foldForMatching(displayName);
        String foldedNeedle = Tokenizer.foldForMatching(query);
        if (foldedTarget.isEmpty() || foldedNeedle.isEmpty()) {
            return false;
        }
        if (foldedTarget.equals(foldedNeedle)) {
            return true;
        }
        return matchesTokenSequence(nameTokens(foldedTarget), nameTokens(foldedNeedle));
    }

    /** Splits names on whitespace and decorative separators such as {@code Kaito_Huy} or {@code Huy.} */
    private static String[] nameTokens(String normalizedName) {
        if (normalizedName == null || normalizedName.isBlank()) {
            return new String[0];
        }
        return Arrays.stream(normalizedName.strip().split("[^\\p{L}\\p{M}\\p{N}]+"))
                .filter(token -> !token.isEmpty())
                .toArray(String[]::new);
    }

    private static boolean matchesTokenSequence(String[] targetTokens, String[] needleTokens) {
        if (needleTokens.length == 0 || needleTokens.length > targetTokens.length) {
            return false;
        }
        if (needleTokens.length == 1 && needleTokens[0].codePointCount(0, needleTokens[0].length()) < 2) {
            return false;
        }
        for (int start = 0; start <= targetTokens.length - needleTokens.length; start++) {
            boolean allMatch = true;
            for (int offset = 0; offset < needleTokens.length; offset++) {
                if (!targetTokens[start + offset].equals(needleTokens[offset])) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                return true;
            }
        }
        return false;
    }

    private static boolean ambiguousConnector(String name, String connector, String fact) {
        // A title-cased word in the name can be followed by a lowercase separator.
        Matcher earlier = VI_CONNECTOR_TOKEN.matcher(name);
        while (earlier.find()) {
            if (!"Thì".equals(earlier.group()) || !"thì".equals(connector)) {
                return true;
            }
        }
        return VI_CONNECTOR_TOKEN.matcher(fact).find();
    }

    public static String normalizedName(String label) {
        return Tokenizer.nfc(Tokenizer.nfc(label).strip().toLowerCase(Locale.ROOT));
    }

    public record Binding(String name, UUID senderId, Instant admittedFrom) {
    }
}
