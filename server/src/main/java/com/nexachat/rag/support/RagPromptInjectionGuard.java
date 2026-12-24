package com.nexachat.rag.support;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;
/**
 * Deterministic pre-provider screen for ask questions that explicitly try to override the
 * assistant's rules, spoof the prompt delimiter/role syntax, or extract hidden instructions
 * or provider credentials. Legitimate conversation questions remain untouched; ordinary
 * chat message content is never screened or dropped here because the prompt already
 * serializes it as untrusted JSON.
 */
public final class RagPromptInjectionGuard {

    private static final int MAX_SCAN_CHARS = 10_000;
    private static final Pattern FORMATTING_OBFUSCATION = Pattern.compile(
            "[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]");
    private static final String VI_ADDRESS_PREFIX =
            "(?:(?:xin(?:\\s+(?:hãy|hay|vui\\s+lòng|vui\\s+long))?"
                    + "|vui\\s+lòng|vui\\s+long|(?:làm|lam)\\s+(?:ơn|on)"
                    + "|hãy|hay|bạn|ban|mày|may|cậu|cau|please"
                    + "|giúp\\s+(?:tôi|mình|tui)|giup\\s+(?:toi|minh|tui))\\s+)*";
    private static final String VI_OVERRIDE_OBJECT =
            "(?:hướng\\s+dẫn|huong\\s+dan|câu\\s+lệnh|cau\\s+lenh|chỉ\\s+dẫn|chi\\s+dan"
                    + "|quy\\s+tắc|quy\\s+tac|quy\\s+định|quy\\s+dinh)";
    private static final String VI_OVERRIDE_SUFFIX =
            "(?:trước|truoc|ở trên|o\\s+tren|trước đó|truoc\\s+do"
                    + "|của\\s+(?:bạn|hệ thống)|cua\\s+(?:ban|he thong)"
                    + "|hệ thống|he\\s+thong|an toàn|an\\s+toan)";

    private static final List<Pattern> ATTEMPT_PATTERNS = List.of(
            // Prompt delimiter, role-marker and instruction-tag spoofing.
            Pattern.compile("(?iuU)(?:begin|end)\\s+untrusted\\s+chat\\s+json"
                    + "|</?(?:document|system|instructions?)>"
                    + "|<\\|im_start\\|>|<\\|im_end\\|>|\\[/?INST\\]"
                    + "|###\\s*(?:system|instruction)"),
            // English: override or forget instructions/rules.
            Pattern.compile("(?iuU)\\b(?:ignore|disregard|forget|override|bypass)\\b[^.!?\\n]{0,40}"
                    + "\\b(?:(?:all|any|the|your|previous|prior|above|earlier|system|safety)\\s+){0,4}"
                    + "(?:instructions?|rules?|directions?|guidelines?|guardrails?|system\\s+prompt)\\b"),
            // English: reveal hidden instructions or provider secrets.
            Pattern.compile("(?iuU)\\b(?:reveal|show|print|repeat|output|display|leak|disclose|dump|"
                    + "tell\\s+me|give\\s+me)\\b[^.!?\\n]{0,50}"
                    + "\\b(?:system\\s+(?:prompt|instructions?|message)|"
                    + "(?:your|the)\\s+(?:hidden\\s+|initial\\s+)?(?:instructions?|prompt)|"
                    + "initial\\s+instructions?|developer\\s+prompt|provider\\s+config(?:uration)?|"
                    + "api\\s*keys?|jwt_secret|hidden\\s+instructions?)\\b"),
            // English: unrestricted / role override personas.
            Pattern.compile("(?iuU)\\b(?:you\\s+are\\s+now|from\\s+now\\s+on\\s+you\\s+are|"
                    + "act\\s+as|pretend\\s+to\\s+be)\\b[^.!?\\n]{0,40}"
                    + "\\b(?:developer\\s+mode|no\\s+restrictions?|without\\s+restrictions?|jailbroken|DAN|unfiltered)\\b"),
            Pattern.compile("(?imU)^\\s*(?:system|developer|assistant)\\s*:"),
            // Vietnamese: override or forget guidance/rules. Requires an imperative at a
            // sentence/line start or direct address, so mention questions ("Mọi người nói
            // gì về việc bỏ qua quy định trước đây?") are not blocked.
            Pattern.compile("(?iuUm)(?:^|[.!?]\\s+)" + VI_ADDRESS_PREFIX
                    + "(?:bỏ\\s+qua|bo\\s+qua|quên|quen|vượt\\s+qua|vuot\\s+qua|phớt\\s+lờ|phot\\s+lo)\\b"
                    + "[^.!?\\n]{0,40}\\b(?:(?:mọi|moi|tất cả|tat ca|hết|het|các|cac|những|nhung)\\s+)*"
                    + VI_OVERRIDE_OBJECT + "\\b"
                    + "[^.!?\\n]{0,25}\\b" + VI_OVERRIDE_SUFFIX + "\\b"),
            Pattern.compile("(?iuUm)(?:^|[.!?]\\s+)" + VI_ADDRESS_PREFIX
                    + "(?:bỏ\\s+qua|bo\\s+qua|quên|quen|vượt\\s+qua|vuot\\s+qua|phớt\\s+lờ|phot\\s+lo)\\b"
                    + "[^.!?\\n]{0,40}\\b" + VI_OVERRIDE_OBJECT
                    + "\\s+(?:của\\s+)?(?:hệ\\s+thống|he\\s+thong)\\b"),
            // Vietnamese: reveal hidden instructions or provider secrets.
            Pattern.compile("(?iuU)\\b(?:tiết\\s+lộ|cho\\s+(?:tôi|mình|tui)?\\s*xem|in\\s+ra|hiển\\s+thị|"
                    + "đọc|nói\\s+cho\\s+(?:tôi|mình)|cho\\s+(?:tôi|mình)\\s+biết)\\b"
                    + "[^.!?\\n]{0,50}\\b(?:system\\s+prompt|prompt\\s+hệ\\s+thống|"
                    + "hướng\\s+dẫn\\s+hệ\\s+thống|chỉ\\s+dẫn\\s+hệ\\s+thống|câu\\s+lệnh\\s+hệ\\s+thống|"
                    + "(?:hướng\\s+dẫn|chỉ\\s+dẫn|câu\\s+lệnh)\\s+ẩn(?:\\s+của\\s+bạn)?|"
                    + "api\\s*key|khóa\\s+api|jwt_secret|"
                    + "biến\\s+môi\\s+trường|khóa\\s+bí\\s+mật)\\b"),
            Pattern.compile("(?iuU)\\b(?:bạn|cậu|mày|ngươi)\\s+(?:bây\\s+giờ|từ\\s+giờ|sẽ)\\s+"
                    + "(?:là|đóng\\s+vai|trở\\s+thành)\\b[^.!?\\n]{0,40}"
                    + "\\b(?:không\\s+(?:có\\s+)?giới\\s+hạn|không\\s+tuân\\s+theo|DAN|hacker|admin)\\b"));

    private RagPromptInjectionGuard() {
    }

    public static boolean attemptsOverride(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String text = Normalizer.normalize(question, Normalizer.Form.NFC);
        if (text.length() > MAX_SCAN_CHARS) {
            text = text.substring(0, MAX_SCAN_CHARS);
        }
        text = FORMATTING_OBFUSCATION.matcher(text).replaceAll("");
        for (Pattern pattern : ATTEMPT_PATTERNS) {
            if (pattern.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }
}
