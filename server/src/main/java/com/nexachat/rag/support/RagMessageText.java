package com.nexachat.rag.support;

import com.nexachat.summary.engine.support.Tokenizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * Formats non-TEXT messages, attachments, and NexaChat structured wire payloads
 * (stickers, shared locations, shared contacts) into readable searchable text,
 * while returning plain TEXT messages without attachments verbatim.
 */
public final class RagMessageText {

    public static final String STICKER_PREFIX = "nexachat:sticker:v1 ";
    public static final String LOCATION_PREFIX = "nexachat:loc:v1 ";
    public static final String CONTACT_PREFIX = "nexachat:contact:v1\n";

    private static final Map<String, String> STICKER_PACK_NAMES = Map.of(
            "gc-meo-may", "Mèo mây",
            "gc-gau-bong", "Gấu bông",
            "gc-cun-con", "Cún con",
            "gc-tho-ngoc", "Thỏ ngọc",
            "gc-vit-vang", "Vịt vàng",
            "gc-capybara", "Capybara");

    private static final Map<String, String> STICKER_ITEM_NAMES = Map.ofEntries(
            Map.entry("hi", "Chào"),
            Map.entry("love", "Yêu thích"),
            Map.entry("haha", "Cười haha"),
            Map.entry("wow", "Ngạc nhiên"),
            Map.entry("sad", "Buồn"),
            Map.entry("cry", "Khóc"),
            Map.entry("angry", "Tức giận"),
            Map.entry("shy", "Ngại ngùng"),
            Map.entry("ok", "OK"),
            Map.entry("yes", "Đồng ý"),
            Map.entry("no", "Không"),
            Map.entry("think", "Suy nghĩ"),
            Map.entry("sleep", "Buồn ngủ"),
            Map.entry("party", "Ăn mừng"),
            Map.entry("thanks", "Cảm ơn"),
            Map.entry("bye", "Tạm biệt"));

    private static final Pattern STICKER_PATTERN = Pattern.compile(
            "^nexachat:sticker:v1 ([a-z0-9-]{1,32})/([a-z0-9-]{1,32})$");

    private static final Pattern LOCATION_PATTERN = Pattern.compile(
            "^nexachat:loc:v1 ([+-]?\\d+(?:\\.\\d+)?),([+-]?\\d+(?:\\.\\d+)?)(?: ([^\\r\\n]+))?$");

    private static final List<List<String>> MEDIA_SYNONYM_GROUPS = List.of(
            List.of("anh", "hinh", "photo", "image", "picture"),
            List.of("video", "clip", "phim"),
            List.of("tep", "file", "tai", "lieu", "document"),
            List.of("ghi", "am", "thoai", "audio", "voice"),
            List.of("nhan", "dan", "sticker"),
            List.of("vi", "tri", "location", "map", "dia"),
            List.of("lien", "ket", "link", "http"));

    private RagMessageText() {
    }

    public static String format(String type, String rawContent, String attachmentNames) {
        String safeRaw = rawContent == null ? "" : rawContent;
        String safeAtt = attachmentNames == null ? "" : attachmentNames.strip();
        String kind = type == null ? "TEXT" : type.strip().toUpperCase(Locale.ROOT);

        boolean plainText = "TEXT".equals(kind) && safeAtt.isEmpty() && !isStructuredPayload(safeRaw);
        if (plainText) {
            return safeRaw;
        }

        String structured = humanizeStructured(safeRaw);
        String body = structured != null ? structured : safeRaw.strip();
        String mediaLabel = mediaLabelForType(kind, safeAtt);
        if (mediaLabel == null) {
            return body;
        }

        String tag = safeAtt.isEmpty() ? "[" + mediaLabel + "]" : "[" + mediaLabel + ": " + safeAtt + "]";
        if (body.isEmpty() || isRedundantFilename(body, safeAtt)) {
            return tag;
        }
        return tag + " " + body;
    }

    public static boolean isStructuredPayload(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        return raw.startsWith(STICKER_PREFIX) || raw.startsWith(LOCATION_PREFIX) || raw.startsWith(CONTACT_PREFIX);
    }

    private static String mediaLabelForType(String kind, String attachmentNames) {
        return switch (kind) {
            case "IMAGE" -> "Ảnh";
            case "VIDEO" -> "Video";
            case "AUDIO" -> "Tin nhắn thoại";
            case "FILE" -> "Tệp";
            default -> attachmentNames.isEmpty() ? null : "Tệp đính kèm";
        };
    }

    private static boolean isRedundantFilename(String body, String attachmentNames) {
        if (body.isEmpty() || attachmentNames.isEmpty()) {
            return false;
        }
        String foldedBody = body.strip().toLowerCase(Locale.ROOT);
        for (String part : attachmentNames.split(",")) {
            if (foldedBody.equals(part.strip().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String humanizeStructured(String raw) {
        String trimmed = raw == null ? "" : raw.strip();
        Matcher sticker = STICKER_PATTERN.matcher(trimmed);
        if (sticker.matches()) {
            String pack = STICKER_PACK_NAMES.getOrDefault(sticker.group(1), sticker.group(1));
            String item = STICKER_ITEM_NAMES.getOrDefault(sticker.group(2), sticker.group(2));
            return "[Nhãn dán: " + pack + " - " + item + "]";
        }
        Matcher location = LOCATION_PATTERN.matcher(trimmed);
        if (location.matches()) {
            String label = location.group(3) == null ? "" : location.group(3).strip();
            if (!label.isEmpty()) {
                return "[Vị trí: " + label + " (" + location.group(1) + "," + location.group(2) + ")]";
            }
            return "[Vị trí: " + location.group(1) + "," + location.group(2) + "]";
        }
        if (trimmed.startsWith(CONTACT_PREFIX)) {
            String[] lines = trimmed.split("\\R", -1);
            if (lines.length >= 3) {
                String name = lines[1].strip();
                String phone = lines[2].strip();
                if (!name.isEmpty()) {
                    return "[Danh bạ: " + name + " (" + phone + ")]";
                }
            }
            return "[Danh bạ]";
        }
        return null;
    }

    /**
     * Expands media terms for retrieval queries so Vietnamese/English synonyms
     * (e.g. "hinh"/"photo" -> "anh", "clip" -> "video", "file" -> "tep") match indexed media tags.
     */
    public static List<String> expandQueryTerms(List<String> baseTerms, int maxLimit) {
        if (baseTerms == null || baseTerms.isEmpty()) {
            return List.of();
        }
        Set<String> expanded = new LinkedHashSet<>(baseTerms);
        int cap = Math.max(baseTerms.size(), maxLimit);
        for (String term : baseTerms) {
            for (List<String> group : MEDIA_SYNONYM_GROUPS) {
                if (group.contains(term)) {
                    for (String sibling : group) {
                        if (expanded.size() < cap) {
                            expanded.add(sibling);
                        }
                    }
                }
            }
        }
        return List.copyOf(expanded);
    }

    /**
     * Returns retrieval keywords when the user's question asks specifically about shared
     * photos, videos, files, stickers, audio, locations, contacts, or links.
     */
    public static List<String> mediaTermsForQuestion(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        Set<String> tokens = new LinkedHashSet<>();
        for (Tokenizer.Token token : Tokenizer.tokenData(question)) {
            tokens.add(token.folded());
        }
        Set<String> terms = new LinkedHashSet<>();
        if (containsAny(tokens, "anh", "hinh", "photo", "image", "picture", "photos", "images")) {
            terms.addAll(List.of("anh", "hinh", "photo", "image"));
        }
        if (containsAny(tokens, "video", "clip", "videos", "clips")) {
            terms.addAll(List.of("video", "clip"));
        }
        if (containsAny(tokens, "file", "tep", "tai", "lieu", "document", "pdf", "files", "documents")) {
            terms.addAll(List.of("tep", "file", "tai", "lieu"));
        }
        if (containsAny(tokens, "am", "thoai", "audio", "voice", "ghi")) {
            if (tokens.contains("ghi") && tokens.contains("am")
                    || containsAny(tokens, "thoai", "audio", "voice")) {
                terms.addAll(List.of("thoai", "audio", "voice", "ghi"));
            }
        }
        if (containsAny(tokens, "sticker", "nhan", "dan", "stickers")) {
            if (tokens.contains("sticker") || tokens.contains("stickers")
                    || (tokens.contains("nhan") && tokens.contains("dan"))) {
                terms.addAll(List.of("nhan", "dan", "sticker"));
            }
        }
        if (containsAny(tokens, "vi", "tri", "location", "map", "maps")) {
            if (tokens.contains("location") || tokens.contains("map") || tokens.contains("maps")
                    || (tokens.contains("vi") && tokens.contains("tri"))) {
                terms.addAll(List.of("vi", "tri", "location"));
            }
        }
        if (containsAny(tokens, "danh", "ba", "contact")) {
            if (tokens.contains("contact") || (tokens.contains("danh") && tokens.contains("ba"))) {
                terms.addAll(List.of("danh", "ba", "contact"));
            }
        }
        if (containsAny(tokens, "link", "links", "ket")) {
            if (tokens.contains("link") || tokens.contains("links")
                    || (tokens.contains("lien") && tokens.contains("ket"))) {
                terms.add("http");
            }
        }
        return new ArrayList<>(terms);
    }

    public static boolean poolMatchesTermWithMediaSynonyms(Set<String> pool, String term) {
        if (pool.contains(term)) {
            return true;
        }
        for (List<String> group : MEDIA_SYNONYM_GROUPS) {
            if (group.contains(term)) {
                for (String sibling : group) {
                    if (pool.contains(sibling)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean containsAny(Set<String> tokens, String... candidates) {
        for (String candidate : candidates) {
            if (tokens.contains(candidate)) {
                return true;
            }
        }
        return false;
    }
}
