package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * Role matrix for AUDITOR and SUPPORT alongside ADMIN/MODERATOR:
 * AUDITOR is read-only across general staff GETs and may never mutate,
 * reveal, export or touch step-up-protected actions; SUPPORT may additionally
 * add alert notes and force-logout plain USER accounts only.
 */
class AdminRoleAccessMatrixIT extends SecurityITBase {

    private static final List<String> STAFF_READ_ENDPOINTS = List.of(
            "/api/v1/admin/me",
            "/api/v1/admin/overview",
            "/api/v1/admin/system/health",
            "/api/v1/admin/audit?purpose=role_matrix",
            "/api/v1/admin/audit/views",
            "/api/v1/admin/audit/governance",
            "/api/v1/admin/audit/archive/batches",
            "/api/v1/admin/users",
            "/api/v1/admin/users/deleted",
            "/api/v1/admin/alerts",
            "/api/v1/admin/rules",
            "/api/v1/admin/feed/reports",
            "/api/v1/admin/feed/assignees",
            "/api/v1/admin/reports",
            "/api/v1/admin/reports/assignees",
            "/api/v1/admin/rag/stats");

    private Registered staffWithRole(String phone, String role) throws Exception {
        Registered user = register(phone);
        jdbcTemplate.update("UPDATE users SET role = ? WHERE id = ?", role, user.userId());
        return user;
    }

    private UUID createAlertFixture(UUID senderId) {
        UUID chat = jdbcTemplate.queryForObject("""
                INSERT INTO conversations (type, created_by, direct_key)
                VALUES ('DIRECT', ?, ?) RETURNING id
                """, UUID.class, senderId, "role-matrix-" + UUID.randomUUID());
        UUID message = jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, gen_random_uuid(), 'TEXT', 'role matrix alert body') RETURNING id
                """, UUID.class, chat, senderId);
        return jdbcTemplate.queryForObject("""
                INSERT INTO message_alerts
                    (message_id, conversation_id, sender_id, message_seq, category, severity,
                     matched_rule_ids, snippet, status)
                VALUES (?, ?, ?, 1, 'CUSTOM', 'LOW', '{}'::uuid[], 'role matrix snippet', 'OPEN')
                RETURNING id
                """, UUID.class, message, chat, senderId);
    }

    @Test
    void auditorReadsStaffGetsButCannotMutateRevealExportOrEscalate() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered auditor = staffWithRole(ItPhoneRanges.nextPhone(getClass()), "AUDITOR");
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        UUID alertId = createAlertFixture(target.userId());

        for (String path : STAFF_READ_ENDPOINTS) {
            getWithAuth(path, auditor.accessToken())
                    .andExpect(status().isOk());
        }
        var me = getWithAuth("/api/v1/admin/me", auditor.accessToken())
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(me.getResponse().getContentAsString()).path("role").asText())
                .isEqualTo("AUDITOR");

        // ADMIN-only reads stay ADMIN-only for the read-only auditor role.
        getWithAuth("/api/v1/admin/audit/export", auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getWithAuth("/api/v1/admin/e2ee", auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));

        // Every write/reveal is rejected at the HTTP role gate (no side effects).
        postJson("/api/v1/admin/users/" + target.userId() + "/suspend",
                Map.of("reason", "auditor probe"), auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        patchWithAuth("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "ADMIN", "reason", "auditor probe"), auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        postJson("/api/v1/admin/users/" + target.userId() + "/revoke-sessions",
                Map.of("reason", "auditor probe"), auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        postJson("/api/v1/admin/alerts/" + alertId + "/notes",
                Map.of("body", "auditor note"), auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        postJson("/api/v1/admin/alerts/" + alertId + "/reveal",
                Map.of("reason", "auditor reveal"), auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        postJson("/api/v1/admin/rules",
                Map.of("name", "auditor rule", "category", "CUSTOM", "severity", "LOW",
                        "patternType", "KEYWORD", "pattern", "probe"), auditor.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + auditor.accessToken())
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isForbidden());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT role FROM users WHERE id = ?", String.class, target.userId()))
                .isEqualTo("USER");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_notes WHERE alert_id = ?", Integer.class, alertId))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE actor_id = ? AND action = 'ALERT_REVEAL'",
                Integer.class, auditor.userId())).isZero();
        // sanity: admin fixture still active, no accidental role change from auditor attempts
        getWithAuth("/api/v1/admin/me", admin.accessToken()).andExpect(status().isOk());
    }

    @Test
    void supportReadsAddsAlertNotesAndRevokesOnlyPlainUserSessions() throws Exception {
        Registered support = staffWithRole(ItPhoneRanges.nextPhone(getClass()), "SUPPORT");
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered staffTarget = staffWithRole(ItPhoneRanges.nextPhone(getClass()), "MODERATOR");
        UUID alertId = createAlertFixture(target.userId());

        for (String path : STAFF_READ_ENDPOINTS) {
            getWithAuth(path, support.accessToken()).andExpect(status().isOk());
        }
        getWithAuth("/api/v1/admin/audit/export", support.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));

        // SUPPORT may add internal alert notes.
        postJson("/api/v1/admin/alerts/" + alertId + "/notes",
                Map.of("body", "support triage note"), support.accessToken())
                .andExpect(status().isCreated());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM alert_notes WHERE alert_id = ? AND author_id = ?
                """, Integer.class, alertId, support.userId())).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'ALERT_NOTE' AND actor_id = ? AND actor_role = 'SUPPORT'
                """, Integer.class, support.userId())).isOne();

        // SUPPORT may force-logout a plain USER account.
        postJson("/api/v1/admin/users/" + target.userId() + "/revoke-sessions",
                Map.of("reason", "support sign-out"), support.accessToken())
                .andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_REVOKE_SESSIONS' AND actor_id = ? AND actor_role = 'SUPPORT'
                  AND target_id = ?
                """, Integer.class, support.userId(), target.userId().toString())).isOne();
        getWithAuth("/api/v1/users/me", target.accessToken()).andExpect(status().isUnauthorized());

        // Staff targets remain ADMIN-only for SUPPORT.
        postJson("/api/v1/admin/users/" + staffTarget.userId() + "/revoke-sessions",
                Map.of("reason", "support overreach"), support.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));

        // Everything else stays blocked at the HTTP gate.
        postJson("/api/v1/admin/users/" + target.userId() + "/suspend",
                Map.of("reason", "support suspend"), support.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        patchWithAuth("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "MODERATOR", "reason", "support role"), support.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        postJson("/api/v1/admin/alerts/" + alertId + "/reveal",
                Map.of("reason", "support reveal"), support.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void adminAssignsAuditorSupportModeratorAndUserRolesWithStepUp() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        String path = "/api/v1/admin/users/" + target.userId() + "/role";

        for (String role : List.of("AUDITOR", "SUPPORT", "MODERATOR", "USER")) {
            MvcResult result = patchWithAuthAndStepUp(path,
                    Map.of("role", role, "reason", "matrix role probe"), admin.accessToken(),
                    adminStepUp(admin, "ROLE_CHANGE"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.user.role").value(role))
                    .andReturn();
            assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                    .path("user").path("role").asText()).isEqualTo(role);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT role FROM users WHERE id = ?", String.class, target.userId()))
                    .isEqualTo(role);
        }

        // Unknown roles are rejected before any mutation.
        patchWithAuthAndStepUp(path, Map.of("role", "SUPERADMIN", "reason", "unknown role"),
                admin.accessToken(), adminStepUp(admin, "ROLE_CHANGE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // A stale/missing step-up token blocks role changes with 428.
        patchWithAuth(path, Map.of("role", "MODERATOR", "reason", "no step-up"),
                admin.accessToken())
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
    }

    @Test
    void suspendingStaffRequiresStepUpWhilePlainSuspensionDoesNot() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered auditor = staffWithRole(ItPhoneRanges.nextPhone(getClass()), "AUDITOR");
        Registered plain = register(ItPhoneRanges.nextPhone(getClass()));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/admin/users/" + auditor.userId() + "/suspend")
                        .header("Authorization", "Bearer " + admin.accessToken())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "staff suspend"))))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
        postJson("/api/v1/admin/users/" + auditor.userId() + "/suspend",
                Map.of("reason", "staff suspend"), admin.accessToken(),
                withStepUp(adminStepUp(admin, "USER_SUSPEND")))
                .andExpect(status().isNoContent());

        postJson("/api/v1/admin/users/" + plain.userId() + "/suspend",
                Map.of("reason", "plain suspend"), admin.accessToken())
                .andExpect(status().isNoContent());
    }
}
