package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Integration coverage for P2.7 bulk account moderation. */
class AdminBulkAuditIT extends SecurityITBase {

    private static final String BULK_PATH = "/api/v1/admin/users/bulk";

    @Test
    void moderatorBulkSuspendReturnsMixedPerTargetResultsAndAuditsEachTarget() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered staff = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", staff.userId());

        var result = postJson(BULK_PATH, Map.of(
                        "action", "SUSPEND",
                        "userIds", List.of(target.userId().toString(), staff.userId().toString()),
                        "reason", "raid cleanup"),
                moderator.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action").value("SUSPEND"))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.succeeded").value(1))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.results[0].userId").value(target.userId().toString()))
                .andExpect(jsonPath("$.results[0].success").value(true))
                .andExpect(jsonPath("$.results[1].userId").value(staff.userId().toString()))
                .andExpect(jsonPath("$.results[1].success").value(false))
                .andExpect(jsonPath("$.results[1].code").value("NOT_ADMIN"))
                .andReturn();
        String bulkId = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("bulkId").asText();
        assertThat(bulkId).isNotBlank();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT suspended_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                target.userId())).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT suspended_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                staff.userId())).isFalse();

        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_SUSPEND' AND target_id = ? AND actor_id = ?
                  AND detail->>'bulkId' = ? AND detail->>'bulkAction' = 'SUSPEND'
                """, Integer.class, target.userId().toString(), moderator.userId(), bulkId)).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_SUSPEND' AND target_id = ? AND actor_id = ?
                  AND detail->>'bulkId' = ? AND detail->>'denied' = 'staff-target'
                """, Integer.class, staff.userId().toString(), moderator.userId(), bulkId)).isOne();
        // The two audit rows of one request share the correlation id.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE detail->>'bulkId' = ? AND actor_id = ?
                """, Integer.class, bulkId, moderator.userId())).isEqualTo(2);
        assertThat(admin.userId()).isNotNull();
    }

    @Test
    void bulkLifecycleCoversSelfGuardSuspendUnsuspendWarnAndRevokeSessions() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered u1 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered u2 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered u3 = register(ItPhoneRanges.nextPhone(getClass()));

        var suspend = postJson(BULK_PATH, Map.of(
                        "action", "SUSPEND",
                        "userIds", List.of(admin.userId().toString(), u1.userId().toString()),
                        "reason", "wave 1"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(1))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.results[0].userId").value(admin.userId().toString()))
                .andExpect(jsonPath("$.results[0].success").value(false))
                .andExpect(jsonPath("$.results[0].code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.results[1].success").value(true))
                .andReturn();
        String suspendBulkId = objectMapper.readTree(suspend.getResponse().getContentAsString())
                .path("bulkId").asText();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT suspended_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                admin.userId())).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT suspended_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                u1.userId())).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE detail->>'bulkId' = ? AND detail->>'denied' = 'self-action'
                  AND target_id = ?
                """, Integer.class, suspendBulkId, admin.userId().toString())).isOne();

        postJson(BULK_PATH, Map.of(
                        "action", "SUSPEND",
                        "userIds", List.of(u2.userId().toString()),
                        "reason", "wave 2"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(1));

        postJson(BULK_PATH, Map.of(
                        "action", "UNSUSPEND",
                        "userIds", List.of(u1.userId().toString(), u2.userId().toString())),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(2))
                .andExpect(jsonPath("$.failed").value(0));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM users WHERE id IN (?, ?) AND suspended_at IS NOT NULL
                """, Integer.class, u1.userId(), u2.userId())).isZero();

        var warn = postJson(BULK_PATH, Map.of(
                        "action", "WARN",
                        "userIds", List.of(u1.userId().toString(), u2.userId().toString()),
                        "reason", "spam wave"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(2))
                .andExpect(jsonPath("$.results[0].noticeId").isNotEmpty())
                .andExpect(jsonPath("$.results[1].noticeId").isNotEmpty())
                .andReturn();
        String warnBulkId = objectMapper.readTree(warn.getResponse().getContentAsString())
                .path("bulkId").asText();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_notices WHERE user_id = ?", Integer.class,
                u1.userId())).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_WARN' AND detail->>'bulkId' = ? AND target_id = ?
                  AND detail->>'noticeId' IS NOT NULL
                """, Integer.class, warnBulkId, u1.userId().toString())).isOne();

        JsonNode revoke = objectMapper.readTree(postJson(BULK_PATH, Map.of(
                        "action", "REVOKE_SESSIONS",
                        "userIds", List.of(u3.userId().toString()),
                        "reason", "lost laptop"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(1))
                .andReturn().getResponse().getContentAsString());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM refresh_tokens
                WHERE user_id = ? AND revoked_at IS NULL
                """, Integer.class, u3.userId())).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_REVOKE_SESSIONS' AND detail->>'bulkId' = ?
                  AND target_id = ? AND reason = 'lost laptop'
                """, Integer.class, revoke.path("bulkId").asText(), u3.userId().toString())).isOne();
    }

    @Test
    void bulkRequestValidationAndRateLimitAreEnforced() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        String token = admin.accessToken();

        postJson(BULK_PATH, Map.of("action", "UNSUSPEND", "userIds", List.of()), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(UUID.randomUUID().toString());
        }
        postJson(BULK_PATH, Map.of("action", "UNSUSPEND", "userIds", tooMany), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postJson(BULK_PATH, Map.of("action", "UNSUSPEND",
                        "userIds", List.of(target.userId().toString(), target.userId().toString())),
                token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postJson(BULK_PATH, Map.of("action", "SUSPEND",
                        "userIds", List.of(target.userId().toString())), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postJson(BULK_PATH, Map.of("action", "DEMOTE",
                        "userIds", List.of(target.userId().toString()), "reason", "probe"), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postRaw(BULK_PATH, "{\"action\":\"SUSPEND\",\"userIds\":[\""
                        + target.userId() + "\"],\"reason\":\"bad\\u0000reason\"}", token,
                request -> request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // No audit row was written by any rejected request.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ? AND detail->>'bulkId' IS NOT NULL
                """, Integer.class, admin.userId())).isZero();

        Map<String, Object> valid = Map.of("action", "UNSUSPEND",
                "userIds", List.of(target.userId().toString()));
        for (int i = 0; i < 10; i++) {
            postJson(BULK_PATH, valid, token).andExpect(status().isOk());
        }
        postJson(BULK_PATH, valid, token)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", org.hamcrest.Matchers.matchesPattern("\\d+")))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").exists());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ? AND action = 'USER_UNSUSPEND' AND target_id = ?
                """, Integer.class, admin.userId(), target.userId().toString())).isEqualTo(10);
    }
}
