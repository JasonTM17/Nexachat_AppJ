package com.nexachat.mail.model;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.util.Locale;
/**
 * Category for important announcement and app-update broadcast emails.
 * Controls badge styling, accent color, and contextual callout blocks.
 */
public enum AnnouncementEmailCategory {
    IMPORTANT,
    APP_UPDATE,
    SECURITY;

    public static AnnouncementEmailCategory parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return IMPORTANT;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (AnnouncementEmailCategory candidate : values()) {
            if (candidate.name().equals(normalized)) {
                return candidate;
            }
        }
        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unsupported emailCategory");
    }

    /**
     * Resolves an explicit category strictly, or infers one from announcement titles
     * when the admin omits {@code emailCategory}.
     */
    public static AnnouncementEmailCategory resolve(String raw, String titleVi, String titleEn, boolean hasAppUpdate) {
        if (raw != null && !raw.isBlank()) {
            return parseOrDefault(raw);
        }
        String combined = ((titleVi == null ? "" : titleVi) + " " + (titleEn == null ? "" : titleEn))
                .toLowerCase(Locale.ROOT);
        if (containsAny(combined, "bảo mật", "security", "khẩn cấp", "urgent", "mật khẩu", "password", "xác minh")) {
            return SECURITY;
        }
        if (containsAny(combined, "cập nhật", "update", "phiên bản", "version", "release", "nâng cấp", "apk")) {
            return APP_UPDATE;
        }
        if (hasAppUpdate && containsAny(combined, "app", "ứng dụng", "android")) {
            return APP_UPDATE;
        }
        return IMPORTANT;
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
