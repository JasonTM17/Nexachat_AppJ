package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.support.AdminUserNoticeText;
/**
 * The user-facing half of staff warnings: the account can read its own
 * notices and mark them read. Admin-side creation lives in
 * {@link AdminUserService#warnUser}.
 */
@RestController
@RequestMapping("/api/v1/users/me/notices")
public class UserNoticeController {

    private final JdbcTemplate jdbcTemplate;

    public UserNoticeController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record Notice(UUID id, String kind, String body, UUID alertId,
                         Instant createdAt, Instant readAt, String category, boolean custom) {
    }

    @GetMapping
    public List<Notice> list(@AuthenticationPrincipal JwtPrincipal principal,
                             @RequestParam(required = false) String lang,
                             @RequestHeader(value = "Accept-Language", required = false)
                             String acceptLanguage) {
        UUID userId = requireUserId(principal);
        if (lang != null && !lang.isBlank()) {
            AdminUserNoticeText.resolveLanguage(lang, null, null);
        }
        List<String> preferences = jdbcTemplate.query(
                "SELECT COALESCE(NULLIF(preferred_language, ''), COALESCE(translate_target_lang, '')) FROM users WHERE id = ?",
                (rs, rowNum) -> rs.getString(1), userId);
        String resolvedLang = AdminUserNoticeText.resolveLanguage(lang, acceptLanguage,
                preferences.isEmpty() ? null : preferences.getFirst());
        return jdbcTemplate.query("""
                SELECT id, kind, body, alert_id, created_at, read_at, category, user_message
                FROM user_notices WHERE user_id = ?
                ORDER BY created_at DESC LIMIT 100
                """,
                (rs, rowNum) -> {
                    String storedBody = rs.getString("body");
                    String rawCategory = rs.getString("category");
                    String category = rawCategory == null
                            ? AdminUserNoticeText.CATEGORY_LEGACY : rawCategory;
                    String userMessage = rs.getString("user_message");
                    return new Notice(
                            rs.getObject("id", UUID.class),
                            rs.getString("kind"),
                            AdminUserNoticeText.render(storedBody, category, userMessage,
                                    resolvedLang),
                            rs.getObject("alert_id", UUID.class),
                            instant(rs.getTimestamp("created_at")),
                            instant(rs.getTimestamp("read_at")),
                            category,
                            userMessage != null);
                },
                userId);
    }

    @PostMapping("/{noticeId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@AuthenticationPrincipal JwtPrincipal principal,
                         @PathVariable UUID noticeId) {
        UUID userId = requireUserId(principal);
        int updated = jdbcTemplate.update("""
                UPDATE user_notices SET read_at = now()
                WHERE id = ? AND user_id = ? AND read_at IS NULL
                """, noticeId, userId);
        if (updated == 0) {
            // Idempotent for repeat calls: an already-read notice is fine, an
            // unknown or foreign one is not.
            boolean exists = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM user_notices WHERE id = ? AND user_id = ?)",
                    Boolean.class, noticeId, userId);
            if (!Boolean.TRUE.equals(exists)) {
                throw ApiException.of(ApiErrorCode.NOTICE_NOT_FOUND, "Notice not found");
            }
        }
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
