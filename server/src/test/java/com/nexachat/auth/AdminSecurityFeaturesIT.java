package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
    void adminSessionRevokeFollowsRotatedListedSessionToTheLiveSuccessor() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        String path = "/api/v1/admin/users/" + target.userId() + "/sessions";

        String listed = postJson(path, Map.of("purpose", "SECURITY"), admin.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String listedId = objectMapper.readTree(listed).get(0).path("id").asText();

        // The user's app rotates the refresh token after the admin loaded the
        // drawer: the listed row is now a revoked predecessor of a live tip.
        var refreshed = postJson("/api/v1/auth/refresh", Map.of("refreshToken", target.refreshToken()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode rotated = objectMapper.readTree(refreshed);
        String rotatedAccess = rotated.path("accessToken").asText();
        String rotatedRefresh = rotated.path("refreshToken").asText();
        String liveTipId = jdbcTemplate.queryForObject("""
                SELECT id::text FROM refresh_tokens
                WHERE user_id = ? AND revoked_at IS NULL ORDER BY created_at DESC LIMIT 1
                """, String.class, target.userId());
        assertThat(liveTipId).isNotEqualTo(listedId);

        postJson(path + "/" + listedId + "/revoke",
                Map.of("purpose", "SECURITY", "reason", "stale drawer id"), admin.accessToken())
                .andExpect(status().isNoContent());

        // The live successor is dead: neither rotated credential works.
        getWithAuth("/api/v1/users/me", rotatedAccess).andExpect(status().isUnauthorized());
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", rotatedRefresh))
                .andExpect(status().isUnauthorized());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_SESSION_REVOKE' AND target_id = ?
                  AND detail->>'sessionId' = ? AND detail->>'requestedSessionId' = ?
                  AND detail->>'wasActive' = 'true'
                """, Integer.class, target.userId().toString(), liveTipId, listedId)).isOne();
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
        assertThat(beforeItems.get(0).path("body").asText())
                .isEqualTo("Your account was found to violate our community rules. "
                        + "Please review the community guidelines.")
                .doesNotContain("spam warning");
        assertThat(beforeItems.get(0).path("category").asText()).isEqualTo("ACCOUNT");
        assertThat(beforeItems.get(0).path("custom").asBoolean()).isFalse();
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

    @Test
    void auditExportRequiresLiveAdminFiltersAndAudits() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod = register(ItPhoneRanges.nextPhone(getClass()));
        UUID otherActor = UUID.randomUUID();
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", mod.userId());

        String path = "/api/v1/admin/audit/export";
        mockMvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        getWithAuth(path, user.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        getWithAuth(path, mod.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getWithAuth(path + "?actorId=not-a-uuid&purpose=compliance", admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = 'AUDIT_EXPORT' AND actor_id = ?
                """, Integer.class, admin.userId())).isZero();

        String targetA = "audit-a-" + admin.userId();
        String targetB = "audit-b-" + admin.userId();
        String targetC = "audit-c-" + admin.userId();
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log
                    (actor_id, actor_role, action, target_type, target_id, reason, detail, ip, created_at)
                VALUES (?, 'ADMIN', 'AUDIT_TEST_A', 'user', ?, 'filter probe A',
                        '{"n":1}'::jsonb, '203.0.113.7', '2026-12-01T10:00:00Z')
                """, admin.userId(), targetA);
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log
                    (actor_id, actor_role, action, target_type, target_id, reason, detail, ip, created_at)
                VALUES (?, 'MODERATOR', 'AUDIT_TEST_B', 'RULE', ?, 'filter probe B',
                        NULL, '198.51.100.9', '2026-12-15T10:00:00Z')
                """, otherActor, targetB);
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log
                    (actor_id, actor_role, action, target_type, target_id, reason, detail, ip, created_at)
                VALUES (?, 'ADMIN', 'AUDIT_TEST_A', 'USER', ?, 'filter probe C',
                        NULL, '198.51.100.9', '2026-12-20T10:00:00Z')
                """, admin.userId(), targetC);

        // Case-insensitive legacy/user target type plus actor + action filters;
        // newest-first, bounded CSV with no-store and attachment headers.
        MvcResult first = getWithAuth(path + "?actorId=" + admin.userId()
                        + "&action=AUDIT_TEST_A&targetType=USER&purpose=compliance",
                        admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type",
                        matchesPattern("(?i)text/csv;\\s*charset=utf-8")))
                .andExpect(header().string("Content-Disposition",
                        matchesPattern("attachment; filename=\"admin-audit-\\d{8}T\\d{6}Z\\.csv\"")))
                .andReturn();
        String csv = first.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(3);
        assertThat(lines[0]).isEqualTo(
                "id,createdAt,actorId,actorName,actorRole,action,targetType,targetId,reason,ip,detail");
        assertThat(lines[1]).contains(",AUDIT_TEST_A,USER," + targetC + ",");
        assertThat(lines[2]).contains(",AUDIT_TEST_A,user," + targetA + ",");
        assertThat(csv).doesNotContain("AUDIT_EXPORT").doesNotContain(targetB);

        // One AUDIT_EXPORT row records the filters and the exported row count.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_EXPORT' AND actor_id = ? AND target_type = 'AUDIT'
                  AND detail->>'actorId' = ? AND detail->>'action' = 'AUDIT_TEST_A'
                  AND detail->>'targetType' = 'USER' AND detail->>'rowCount' = '2'
                  AND (detail->>'limit')::int = 5000
                """, Integer.class, admin.userId(), admin.userId().toString())).isOne();

        // Remaining filters each narrow to their expected row.
        assertThat(exportRows(path + "?actorId=" + otherActor + "&action=AUDIT_TEST_B",
                admin.accessToken())).isEqualTo(1);
        assertThat(exportRows(path + "?actorId=" + otherActor + "&targetId=" + targetB,
                admin.accessToken())).isEqualTo(1);
        assertThat(exportRows(path + "?actorId=" + admin.userId() + "&action=AUDIT_TEST_A&targetId=" + targetC,
                admin.accessToken())).isEqualTo(1);
        assertThat(exportRows(path + "?actorId=" + admin.userId() + "&ip=203.0.113.7",
                admin.accessToken())).isEqualTo(1);
        assertThat(exportRows(path + "?actorId=" + otherActor
                        + "&from=2026-12-14T00:00:00Z&to=2026-12-16T00:00:00Z",
                admin.accessToken())).isEqualTo(1);
        assertThat(exportRows(path + "?actorId=" + otherActor
                        + "&from=2026-12-16T00:00:00Z&to=2026-12-31T00:00:00Z",
                admin.accessToken())).isZero();
        // 1 + 6 successful exports, all recorded.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = 'AUDIT_EXPORT' AND actor_id = ?
                """, Integer.class, admin.userId())).isEqualTo(7);

        // The controller re-checks the live database role: even when the JWT
        // validity cache still reports ADMIN for this token, a demoted account
        // is refused and writes no export row.
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", admin.userId());
        getWithAuth(path, admin.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = 'AUDIT_EXPORT' AND actor_id = ?
                """, Integer.class, admin.userId())).isEqualTo(7);
        jdbcTemplate.update("UPDATE users SET role='ADMIN' WHERE id=?", admin.userId());
    }

    @Test
    void auditExportEscapesCsvNeutralizesFormulasAndRateLimits() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        String action = "AUDIT_CSV_TEST";
        String displayName = "=Admin, \"Root\"";
        jdbcTemplate.update("UPDATE users SET display_name = ? WHERE id = ?",
                displayName, admin.userId());
        String[][] rows = {
                {"=HYPERLINK(\"http://evil\",\"x\")", "-42"},
                {"+SUM(A1:A2)", "+target"},
                {"-1+1", "@target"},
                {"@cmd", "plain"},
                {"\tlead", "tab"},
        };
        Instant base = Instant.parse("2026-12-22T10:00:00Z");
        for (int i = 0; i < rows.length; i++) {
            String detail = i == 0 ? "{\"note\":\"a,b\"}" : null;
            jdbcTemplate.update("""
                    INSERT INTO admin_audit_log
                        (actor_id, actor_role, action, target_type, target_id, reason, detail, ip, created_at)
                    VALUES (?, 'ADMIN', ?, 'USER', ?, ?, ?::jsonb, '203.0.113.7', ?)
                    """, admin.userId(), action, rows[i][1], rows[i][0], detail,
                    java.sql.Timestamp.from(base.plusSeconds(i * 60L)));
        }

        String path = "/api/v1/admin/audit/export?actorId=" + admin.userId() + "&action=" + action
                + "&purpose=compliance";
        MvcResult result = getWithAuth(path, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type",
                        matchesPattern("(?i)text/csv;\\s*charset=utf-8")))
                .andReturn();
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(6); // header + 5 rows, newest first
        assertThat(csv).contains("'=HYPERLINK(\"\"http://evil\"\",\"\"x\"\")");
        assertThat(csv).contains("\"'=Admin, \"\"Root\"\"\"");
        assertThat(csv).contains("'+SUM(A1:A2)");
        assertThat(csv).contains("'-1+1");
        assertThat(csv).contains("'@cmd");
        assertThat(csv).contains("'\tlead");
        assertThat(csv).contains("'-42");
        assertThat(csv).contains("'+target");
        assertThat(csv).contains("'@target");
        assertThat(csv).contains("\"{\"\"note\"\":\"\"a,b\"\"}\"");
        assertThat(csv).doesNotContain("\r\n=").doesNotContain(",\"=HYPERLINK");
        assertThat(csv).doesNotContain("AUDIT_EXPORT");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_EXPORT' AND actor_id = ? AND detail->>'rowCount' = '5'
                  AND detail->>'action' = ?
                """, Integer.class, admin.userId(), action)).isOne();

        // 10 exports/min per actor; the successful export above used one slot.
        for (int i = 0; i < 9; i++) {
            getWithAuth(path, admin.accessToken()).andExpect(status().isOk());
        }
        getWithAuth(path, admin.accessToken())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").exists())
                .andExpect(header().string("Retry-After", matchesPattern("\\d+")));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = 'AUDIT_EXPORT' AND actor_id = ?
                """, Integer.class, admin.userId())).isEqualTo(10);
    }

    private int exportRows(String path, String token) throws Exception {
        String separator = path.contains("?") ? "&" : "?";
        MvcResult result = getWithAuth(path + separator + "purpose=compliance", token)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] lines = body.split("\r\n");
        return lines.length == 0 ? 0 : lines.length - 1;
    }
}
