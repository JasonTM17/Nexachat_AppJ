package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** End-to-end coverage for session control, notice history, and safety-report assignment. */
class AdminSecurityFeaturesIT extends SecurityITBase {

    @Test
    void adminSessionListRevokeIsAdminOnlyPurposeBoundAndImmediate() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", mod.userId());
        String path = "/api/v1/admin/users/" + target.userId() + "/sessions";

        String list = postJson(path, Map.of("purpose", "SECURITY"), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        JsonNode sessions = objectMapper.readTree(list);
        assertThat(sessions.size()).isGreaterThanOrEqualTo(1);
        String sessionId = sessions.get(0).get("id").asText();
        assertThat(list).doesNotContain("token_hash", "tokenHash", "replay", "refreshToken");

        postJson(path, Map.of("purpose", "SECURITY"), mod.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        postJson(path, Map.of("purpose", "OTHER"), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson(path + "/" + sessionId + "/revoke",
                Map.of("purpose", "SECURITY", "reason", "lost device"), admin.accessToken())
                .andExpect(status().isNoContent());

        // Both the current access token and the revoked refresh session fail immediately.
        getWithAuth("/api/v1/users/me", target.accessToken()).andExpect(status().isUnauthorized());
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", target.refreshToken()))
                .andExpect(status().isUnauthorized());

        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_SESSION_REVOKE' AND actor_id = ? AND target_id = ?
                  AND reason = 'lost device' AND detail->>'sessionId' = ?
                """, Integer.class, admin.userId(), target.userId().toString(), sessionId)).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_SESSIONS_VIEW' AND actor_id = ? AND target_id = ?
                  AND reason = 'SECURITY'
                """, Integer.class, admin.userId(), target.userId().toString())).isOne();
    }

    @Test
    void staffNoticeHistoryTracksReadStateAndSoftDeletedAccounts() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", mod.userId());

        String warning = postJson("/api/v1/admin/users/" + target.userId() + "/actions",
                Map.of("reason", "spam warning"), admin.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String noticeId = objectMapper.readTree(warning).path("id").asText();

        String before = getWithAuth("/api/v1/admin/users/" + target.userId() + "/notices",
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value(noticeId))
                .andReturn().getResponse().getContentAsString();
        JsonNode beforeItems = objectMapper.readTree(before).path("items");
        assertThat(beforeItems.get(0).path("body").asText()).contains("spam warning");
        assertThat(beforeItems.get(0).path("createdByName").asText()).isNotBlank();
        assertThat(beforeItems.get(0).path("readAt").isNull()).isTrue();

        postJson("/api/v1/users/me/notices/" + noticeId + "/read", Map.of(), target.accessToken())
                .andExpect(status().isNoContent());
        String after = getWithAuth("/api/v1/admin/users/" + target.userId() + "/notices",
                mod.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(after).path("items").get(0).path("readAt").isNull()).isFalse();

        // Soft-deleted accounts keep their moderation notice history.
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", target.userId());
        getWithAuth("/api/v1/admin/users/" + target.userId() + "/notices", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(noticeId));
        getWithAuth("/api/v1/admin/users/" + UUID.randomUUID() + "/notices", admin.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
    }

    @Test
    void safetyReportAssignmentEnforcesClaimsRevisionsAndAudit() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered mod1 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod2 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered reporter = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id IN (?, ?)",
                mod1.userId(), mod2.userId());
        UUID reportId = jdbcTemplate.queryForObject("""
                INSERT INTO reports (reporter_id, target_type, target_id, reason, details, status)
                VALUES (?, 'USER', ?, 'SPAM', 'assignment probe', 'OPEN') RETURNING id
                """, UUID.class, reporter.userId(), mod2.userId());

        getWithAuth("/api/v1/admin/reports?status=OPEN&assignee=UNASSIGNED", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value(reportId.toString()));
        getWithAuth("/api/v1/admin/reports/assignees", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.userId == '" + mod1.userId() + "')]").isNotEmpty());

        String path = "/api/v1/admin/reports/" + reportId + "/assignment";
        patchWithAuth(path, Map.of("assigneeId", mod1.userId(), "expectedRevision", 0),
                mod1.accessToken()).andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_ASSIGN' AND target_id = ? AND actor_id = ?
                """, Integer.class, reportId.toString(), mod1.userId())).isOne();

        patchWithAuth(path, Map.of("assigneeId", mod2.userId(), "expectedRevision", 1),
                mod2.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        patchWithAuth(path, Map.of("assigneeId", mod2.userId(), "expectedRevision", 1),
                admin.accessToken()).andExpect(status().isNoContent());
        patchWithAuth(path, Map.of("assigneeId", mod2.userId(), "expectedRevision", 1),
                admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_ASSIGNMENT_CONFLICT"));

        Map<String, Object> release = new HashMap<>();
        release.put("assigneeId", null);
        release.put("expectedRevision", 2);
        patchWithAuth(path, release, admin.accessToken()).andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_ASSIGN' AND target_id = ?
                """, Integer.class, reportId.toString())).isEqualTo(3);

        getWithAuth("/api/v1/admin/reports?status=OPEN&assignee=UNASSIGNED", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(reportId.toString()));
    }
}
