package com.nexachat.rag;

import com.nexachat.summary.engine.Tokenizer;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Explicit attribution or named recent-speech query supplied in the question, resolved locally to an eligible sender. */
record AskSpeakerLookup(String name, String question, boolean ambiguous, boolean recentSpeech) {
    AskSpeakerLookup(String name, String question, boolean ambiguous) {
        this(name, question, ambiguous, false);
    }

    private static final String NAME_CHARACTERS = "[\\p{L}\\p{M}\\p{Nd} .’'-]";
    private static final String NAME = "(?<name>" + NAME_CHARACTERS + "{1,60}?)";
    private static final String VI_ATTRIBUTION = "theo (?:chính )?lời(?: của)?";
    private static final String NAME_WORD = "\\p{Lu}[\\p{L}\\p{M}’'-]*";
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
    private static final Pattern EN_RECENT_SPEECH = Pattern.compile(
            "(?iu)\\Awhat"
                    + "(?:\\s+(?:photos?|images?|pictures?|videos?|clips?|files?|documents?|stickers?|messages?|links?|location))?"
                    + "\\s+(?:did|has)\\s+(?<name>" + NAME_WORD + "(?:\\s+" + NAME_WORD + "){0,3})"
                    + "\\s+(?:just\\s+|recently\\s+|last\\s+)?(?:say|said|send|sent|share|shared|write|written|message|messaged)"
                    + "(?:\\s+(?:just\\s+now|recently|last|today|yesterday))?\\s*[?!]*\\s*\\z");
    // A member can be named naturally instead of with an attribution phrase:
    // "Minh Khoa sẽ gửi gì?" or "What did Minh Khoa say about the projector?".
    // These are soft candidates: callers must confirm the name resolves to one
    // eligible speaker and otherwise keep treating the question normally.
    private static final Pattern VI_NAMED_FACT = Pattern.compile(
            "(?iu)\\A" + VI_PROPER_NAME
                    + "\\s+(?<fact>(?:(?:sẽ|đã|vừa|mới|đang|sắp|hay|thường|có|cũng)\\s+)*"
                    + "(?:gửi|nói|nhắn|bảo|làm|viết|chọn|đặt|mua|đi|hỏi|trả lời|đề xuất|xác nhận|"
                    + "phụ trách|đồng ý|quyết định|báo|nhắc|đổi|xoá|xóa)\\b.*)\\z");
    private static final Pattern EN_NAMED_FACT = Pattern.compile(
            "(?iu)\\Awhat\\s+(?:did|does|will|has|had|is|are|was|were|do|can|should)\\s+(?-i:(?<name>"
                    + NAME_WORD + "(?:\\s+" + NAME_WORD + "){0,4}))\\s+(?<fact>.+)\\z");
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

    static AskSpeakerLookup parse(String question) {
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
        if (reported.matches() && !reported.group("fact").isBlank()) {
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
    static AskSpeakerLookup parseMention(String question) {
        if (question == null || question.isBlank()) {
            return null;
        }
        String normalized = Tokenizer.nfc(question);
        Matcher vi = VI_NAMED_FACT.matcher(normalized);
        if (vi.matches() && !vi.group("fact").isBlank()) {
            return new AskSpeakerLookup(vi.group("name").strip(), vi.group("fact").strip(), false);
        }
        Matcher en = EN_NAMED_FACT.matcher(normalized);
        if (en.matches() && !en.group("fact").isBlank()) {
            return new AskSpeakerLookup(en.group("name").strip(), en.group("fact").strip(), false);
        }
        return null;
    }

    static boolean matchesSpeakerName(String displayName, String query) {
        String target = normalizedName(displayName);
        String needle = normalizedName(query);
        if (target.isEmpty() || needle.isEmpty()) {
            return false;
        }
        if (target.equals(needle)) {
            return true;
        }
        String[] targetTokens = target.split("\\s+");
        String[] needleTokens = needle.split("\\s+");
        if (matchesTokenSequence(targetTokens, needleTokens)) {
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
        return matchesTokenSequence(foldedTarget.split("\\s+"), foldedNeedle.split("\\s+"));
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

    static String normalizedName(String label) {
        return Tokenizer.nfc(Tokenizer.nfc(label).strip().toLowerCase(Locale.ROOT));
    }

    record Binding(String name, UUID senderId, Instant admittedFrom) {
    }
}
