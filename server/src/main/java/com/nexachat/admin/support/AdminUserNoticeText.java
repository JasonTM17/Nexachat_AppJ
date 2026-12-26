package com.nexachat.admin.support;

import com.nexachat.common.util.TextTruncation;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.util.Locale;
import java.util.UUID;
/**
 * Structured moderation notice content and language resolution.
 *
 * <p>Legacy rows store their rendered body and use category {@code LEGACY}:
 * that text is always returned verbatim and may contain historical audit
 * reason text embedded by pre-V96 warnings. New warnings record their context
 * ({@code ACCOUNT} or {@code MESSAGE}) and an optional operator-authored
 * user-facing message. Standard notices are rendered from a neutral bilingual
 * template, so the internal audit reason is never disclosed to the recipient
 * and the recipient's language can be honored at read time.
 */
public final class AdminUserNoticeText {

    public static final String CATEGORY_LEGACY = "LEGACY";
    public static final String CATEGORY_ACCOUNT = "ACCOUNT";
    public static final String CATEGORY_MESSAGE = "MESSAGE";
    public static final int MAX_USER_MESSAGE = 500;
    public static final int MAX_BODY = 1000;

    public static final String EN_ACCOUNT_BODY =
            "Your account was found to violate our community rules. "
                    + "Please review the community guidelines.";
    public static final String VI_ACCOUNT_BODY =
            "Tài khoản của bạn đã bị phát hiện vi phạm quy tắc cộng đồng. "
                    + "Vui lòng xem lại hướng dẫn cộng đồng.";
    public static final String EN_MESSAGE_BODY =
            "Your messages were found to violate our community rules. "
                    + "Please review the community guidelines.";
    public static final String VI_MESSAGE_BODY =
            "Tin nhắn của bạn đã bị phát hiện vi phạm quy tắc cộng đồng. "
                    + "Vui lòng xem lại hướng dẫn cộng đồng.";
    public static final String JA_ACCOUNT_BODY =
            "あなたのアカウントがコミュニティルールに違反していることが確認されました。"
                    + "コミュニティガイドラインをご確認ください。";
    public static final String JA_MESSAGE_BODY =
            "あなたのメッセージがコミュニティルールに違反していることが確認されました。"
                    + "コミュニティガイドラインをご確認ください。";
    public static final String KO_ACCOUNT_BODY =
            "계정이 커뮤니티 규칙을 위반한 것으로 확인되었습니다. "
                    + "커뮤니티 가이드라인을 확인해 주세요.";
    public static final String KO_MESSAGE_BODY =
            "메시지가 커뮤니티 규칙을 위반한 것으로 확인되었습니다. "
                    + "커뮤니티 가이드라인을 확인해 주세요.";
    public static final String ZH_ACCOUNT_BODY =
            "您的账号被发现违反了社区规则。请查看社区指南。";
    public static final String ZH_MESSAGE_BODY =
            "您的消息被发现违反了社区规则。请查看社区指南。";
    public static final String ES_ACCOUNT_BODY =
            "Se detectó que tu cuenta infringió las normas de la comunidad. "
                    + "Por favor, revisa las pautas de la comunidad.";
    public static final String ES_MESSAGE_BODY =
            "Se detectó que tus mensajes infringieron las normas de la comunidad. "
                    + "Por favor, revisa las pautas de la comunidad.";

    private AdminUserNoticeText() {
    }

    /** Optional user-facing message: 1..500 chars after trim, no NUL bytes. */
    public static String optionalMessage(String raw) {
        if (raw == null) {
            return null;
        }
        AdminText.rejectNul(raw, "message");
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_USER_MESSAGE) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A message between 1 and 500 characters is required");
        }
        return trimmed;
    }

    /**
     * Warning context: explicit {@code ACCOUNT|MESSAGE} wins; otherwise an
     * alert-bound warning is about messages and a drawer warning is about the
     * account.
     */
    public static String resolveCategory(String rawCategory, UUID alertId) {
        if (rawCategory == null || rawCategory.isBlank()) {
            return alertId != null ? CATEGORY_MESSAGE : CATEGORY_ACCOUNT;
        }
        String normalized = rawCategory.trim().toUpperCase(Locale.ROOT);
        if (!CATEGORY_ACCOUNT.equals(normalized) && !CATEGORY_MESSAGE.equals(normalized)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "category must be ACCOUNT or MESSAGE");
        }
        return normalized;
    }

    /** Canonical stored body (English fallback; never contains the audit reason). */
    public static String canonicalBody(String category, String userMessage) {
        String body;
        if (userMessage != null) {
            body = userMessage;
        } else if (CATEGORY_MESSAGE.equals(category)) {
            body = EN_MESSAGE_BODY;
        } else {
            body = EN_ACCOUNT_BODY;
        }
        return TextTruncation.truncateUtf16Safe(body, MAX_BODY);
    }

    /** Renders one notice row for the requested language; legacy text is never rewritten. */
    public static String render(String storedBody, String category, String userMessage, String language) {
        if (userMessage != null && !userMessage.isBlank()) {
            return userMessage;
        }
        String lang = normalizeLanguageTag(language);
        if (CATEGORY_MESSAGE.equals(category)) {
            return switch (lang == null ? "en" : lang) {
                case "vi" -> VI_MESSAGE_BODY;
                case "ja" -> JA_MESSAGE_BODY;
                case "ko" -> KO_MESSAGE_BODY;
                case "zh" -> ZH_MESSAGE_BODY;
                case "es" -> ES_MESSAGE_BODY;
                default -> EN_MESSAGE_BODY;
            };
        }
        if (CATEGORY_ACCOUNT.equals(category)) {
            return switch (lang == null ? "en" : lang) {
                case "vi" -> VI_ACCOUNT_BODY;
                case "ja" -> JA_ACCOUNT_BODY;
                case "ko" -> KO_ACCOUNT_BODY;
                case "zh" -> ZH_ACCOUNT_BODY;
                case "es" -> ES_ACCOUNT_BODY;
                default -> EN_ACCOUNT_BODY;
            };
        }
        return storedBody == null ? "" : storedBody;
    }

    /**
     * Language precedence: explicit {@code lang} query parameter, then the
     * request {@code Accept-Language} header, then the account preference, then
     * English. Supported templates: {@code vi}, {@code en}, {@code ja},
     * {@code ko}, {@code zh}, {@code es}.
     */
    public static String resolveLanguage(String explicitLang, String acceptLanguage, String preference) {
        if (explicitLang != null && !explicitLang.isBlank()) {
            String normalized = normalizeLanguageTag(explicitLang);
            if (normalized == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "lang must be one of vi, en, ja, ko, zh, es");
            }
            return normalized;
        }
        String fromHeader = fromAcceptLanguage(acceptLanguage);
        if (fromHeader != null) {
            return fromHeader;
        }
        String fromPreference = normalizeLanguageTag(preference);
        return fromPreference == null ? "en" : fromPreference;
    }

    private static String fromAcceptLanguage(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        for (String part : header.split(",")) {
            String[] segments = part.trim().split(";");
            String normalized = normalizeLanguageTag(segments[0]);
            if (normalized == null) {
                continue;
            }
            boolean excluded = false;
            for (int i = 1; i < segments.length; i++) {
                String param = segments[i].trim().toLowerCase(Locale.ROOT);
                if (param.startsWith("q=")) {
                    try {
                        if (Double.parseDouble(param.substring(2).trim()) <= 0.0d) {
                            excluded = true;
                        }
                    } catch (NumberFormatException ignored) {
                        // Malformed quality value: keep the tag at its listed order.
                    }
                }
            }
            if (!excluded) {
                return normalized;
            }
        }
        return null;
    }

    /** Normalizes {@code vi}, {@code en}, {@code ja}, {@code ko}, {@code zh}, {@code es} tags. */
    public static String normalizeLanguageTag(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (normalized.equals("vi") || normalized.startsWith("vi-")) {
            return "vi";
        }
        if (normalized.equals("en") || normalized.startsWith("en-")) {
            return "en";
        }
        if (normalized.equals("ja") || normalized.startsWith("ja-")) {
            return "ja";
        }
        if (normalized.equals("ko") || normalized.startsWith("ko-")) {
            return "ko";
        }
        if (normalized.equals("zh") || normalized.startsWith("zh-")) {
            return "zh";
        }
        if (normalized.equals("es") || normalized.startsWith("es-")) {
            return "es";
        }
        return null;
    }
}
