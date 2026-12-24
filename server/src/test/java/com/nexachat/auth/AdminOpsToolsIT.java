package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.notification.service.MockFcmGateway;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/** Integration coverage for P3.10 data-subject, notification and retention tools. */
class AdminOpsToolsIT extends SecurityITBase {

    @Autowired
    private MockFcmGateway mockFcmGateway;

    @BeforeEach
    void cleanOpsRows() {
        jdbcTemplate.update("DELETE FROM admin_broadcast_history");
        jdbcTemplate.update("DELETE FROM admin_audit_exports");
        mockFcmGateway.clear();
    }

    @Test
    void dataExportIsAdminOnlyAuditedNoStoreAndExcludesMessageBodies() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered peer = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());

        var direct = postJson("/api/v1/conversations/direct",
                Map.of("userId", peer.userId().toString()), target.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID conversationId = UUID.fromString(objectMapper
                .readTree(direct.getResponse().getContentAsString()).path("id").asText());
        String secretBody = "TOP-SECRET-MESSAGE-" + UUID.randomUUID();
        postJson("/api/v1/conversations/" + conversationId + "/messages",
                Map.of("clientMessageId", UUID.randomUUID().toString(),
                        "type", "TEXT", "content", secretBody), target.accessToken())
                .andExpect(status().isCreated());
        postJson("/api/v1/admin/users/" + target.userId() + "/actions",
                Map.of("reason", "warning probe"), admin.accessToken())
                .andExpect(status().isOk());

        String path = "/api/v1/admin/users/" + target.userId() + "/data-export";
        postJson(path, Map.of("reason", "data subject request"), moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        postJson(path, Map.of(), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/users/" + UUID.randomUUID() + "/data-export",
                Map.of("reason", "unknown target"), admin.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));

        MvcResult result = postJson(path,
                Map.of("reason", "data subject request", "purpose", "DSR-42"), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.subjectUserId").value(target.userId().toString()))
                .andExpect(jsonPath("$.requestedBy").value(admin.userId().toString()))
                .andExpect(jsonPath("$.reason").value("data subject request"))
                .andExpect(jsonPath("$.purpose").value("DSR-42"))
                .andExpect(jsonPath("$.profile.id").value(target.userId().toString()))
                .andExpect(jsonPath("$.counts.sentMessages").value(1))
                .andExpect(jsonPath("$.counts.conversations").value(1))
                .andExpect(jsonPath("$.counts.activeSessions").value(1))
                .andExpect(jsonPath("$.notices[0].kind").value("WARNING"))
                .andExpect(jsonPath("$.conversations[0].conversationId").value(conversationId.toString()))
                .andExpect(jsonPath("$.conversations[0].type").value("DIRECT"))
                .andExpect(jsonPath("$.limits.messageBodiesIncluded").value(false))
                .andExpect(jsonPath("$.limits.authSecretsIncluded").value(false))
                .andExpect(jsonPath("$.excluded").isArray())
                .andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body)
                .doesNotContain(secretBody)
                .doesNotContain(target.refreshToken())
                .doesNotContain("passwordHash")
                .doesNotContain("password_hash\":")
                .doesNotContain("token_hash");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_DATA_EXPORT' AND actor_id = ? AND target_type = 'USER'
                  AND target_id = ? AND reason = 'data subject request'
                  AND detail->>'purpose' = 'DSR-42'
                """, Integer.class, admin.userId(), target.userId().toString())).isOne();
    }

    @Test
    void deletionStatusVerifiesTombstoneResidualChecksAndAudits() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        String path = "/api/v1/admin/users/" + target.userId() + "/deletion-status";

        getWithAuth(path, moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));

        MvcResult before = getWithAuth(path, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.deleted").value(false))
                .andExpect(jsonPath("$.passed").value(false))
                .andReturn();
        JsonNode beforeBody = objectMapper.readTree(before.getResponse().getContentAsString());
        assertThat(check(beforeBody, "deleted_at_set").path("passed").asBoolean()).isFalse();

        mockMvc.perform(delete("/api/v1/users/me")
                        .header("Authorization", "Bearer " + target.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "secret123"))))
                .andExpect(status().isNoContent());

        MvcResult after = getWithAuth(path + "?purpose=compliance_check", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.deleted").value(true))
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.deletedAt").isNotEmpty())
                .andReturn();
        JsonNode afterBody = objectMapper.readTree(after.getResponse().getContentAsString());
        assertThat(check(afterBody, "deleted_at_set").path("passed").asBoolean()).isTrue();
        assertThat(check(afterBody, "profile_scrubbed").path("passed").asBoolean()).isTrue();
        assertThat(check(afterBody, "active_refresh_tokens").path("passed").asBoolean()).isTrue();
        assertThat(check(afterBody, "retained_sent_messages").path("expected").asText())
                .isEqualTo("retained");
        for (JsonNode check : afterBody.path("checks")) {
            assertThat(check.path("passed").asBoolean())
                    .as("deletion status check " + check.path("name").asText())
                    .isTrue();
        }
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'USER_DELETION_STATUS_VIEW' AND actor_id = ?
                  AND target_id = ? AND reason = 'compliance_check'
                  AND detail->>'passed' = 'true'
                """, Integer.class, admin.userId(), target.userId().toString())).isOne();
    }

    @Test
    void testPushValidatesRecordsHistorySendsViaGatewayAndRateLimits() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target2 = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        String path = "/api/v1/admin/notifications/test-push";

        postJson(path, Map.of("userId", target.userId().toString(),
                        "title", "Hello", "body", "World", "reason", "ops check"),
                moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        postJson(path, Map.of("title", "Hello", "body", "World", "reason", "ops check"),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson(path, Map.of("userId", target.userId().toString(),
                        "title", "t".repeat(81), "body", "World", "reason", "ops check"),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson(path, Map.of("userId", target.userId().toString(),
                        "title", "Hello", "body", "b".repeat(201), "reason", "ops check"),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson(path, Map.of("userId", target.userId().toString(),
                        "title", "Hello", "body", "World", "reason", " "),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        MvcResult noDevices = postJson(path, Map.of("userId", target.userId().toString(),
                        "title", "Hello", "body", "World", "reason", "ops check"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("NO_DEVICES"))
                .andExpect(jsonPath("$.deviceCount").value(0))
                .andExpect(jsonPath("$.acceptedCount").value(0))
                .andReturn();
        String noDevicesHistoryId = objectMapper
                .readTree(noDevices.getResponse().getContentAsString()).path("historyId").asText();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_broadcast_history
                WHERE id = ?::uuid AND kind = 'TEST_PUSH' AND status = 'NO_DEVICES'
                  AND requested_by = ? AND target_user_id = ? AND reason = 'ops check'
                """, Integer.class, noDevicesHistoryId, admin.userId(), target.userId())).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'NOTIFICATION_TEST_PUSH' AND actor_id = ? AND target_id = ?
                  AND reason = 'ops check' AND detail->>'historyId' = ?
                """, Integer.class, admin.userId(), target.userId().toString(),
                noDevicesHistoryId)).isOne();

        String deviceToken = "test-push-token-" + UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO user_device_tokens (user_id, token, platform)
                VALUES (?, ?, 'ANDROID')
                """, target2.userId(), deviceToken);
        mockFcmGateway.clear();
        MvcResult sent = postJson(path, Map.of("userId", target2.userId().toString(),
                        "title", "Test push", "body", "Hello ops", "reason", "ops validation"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.deviceCount").value(1))
                .andExpect(jsonPath("$.acceptedCount").value(1))
                .andReturn();
        String sentHistoryId = objectMapper
                .readTree(sent.getResponse().getContentAsString()).path("historyId").asText();
        assertThat(mockFcmGateway.getSentPushes()).hasSize(1);
        MockFcmGateway.SentPush push = mockFcmGateway.getSentPushes().getFirst();
        assertThat(push.token()).isEqualTo(deviceToken);
        assertThat(push.data())
                .containsEntry("type", "ADMIN_TEST_PUSH")
                .containsEntry("title", "Test push")
                .containsEntry("body", "Hello ops")
                .containsEntry("historyId", sentHistoryId);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'NOTIFICATION_TEST_PUSH' AND actor_id = ? AND target_id = ?
                  AND detail->>'historyId' = ? AND detail->>'status' = 'SENT'
                """, Integer.class, admin.userId(), target2.userId().toString(),
                sentHistoryId)).isOne();

        MvcResult history = getWithAuth("/api/v1/admin/notifications/history?targetUserId="
                        + target2.userId(), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        String historyBody = history.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode historyRows = objectMapper.readTree(historyBody);
        assertThat(historyRows).hasSize(1);
        assertThat(historyRows.get(0).path("id").asText()).isEqualTo(sentHistoryId);
        assertThat(historyRows.get(0).path("status").asText()).isEqualTo("SENT");
        assertThat(historyRows.get(0).path("acceptedCount").asInt()).isOne();
        assertThat(historyBody).doesNotContain(deviceToken);

        MvcResult filtered = getWithAuth("/api/v1/admin/notifications/history?status=NO_DEVICES",
                admin.accessToken())
                .andExpect(status().isOk())
                .andReturn();
        JsonNode filteredRows = objectMapper.readTree(filtered.getResponse().getContentAsString());
        assertThat(filteredRows).isNotEmpty();
        for (JsonNode row : filteredRows) {
            assertThat(row.path("status").asText()).isEqualTo("NO_DEVICES");
        }
        assertThat(filtered.getResponse().getContentAsString()).contains(noDevicesHistoryId);
        getWithAuth("/api/v1/admin/notifications/history", moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getWithAuth("/api/v1/admin/notifications/history?status=BOGUS", admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Per-target budget: 3/minute. One push already sent; two more pass, next is 429.
        Map<String, Object> target2Push = Map.of("userId", target2.userId().toString(),
                "title", "Test push", "body", "Again", "reason", "ops validation");
        postJson(path, target2Push, admin.accessToken()).andExpect(status().isOk());
        postJson(path, target2Push, admin.accessToken()).andExpect(status().isOk());
        postJson(path, target2Push, admin.accessToken())
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", matchesPattern("\\d+")))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").exists());
    }

    @Test
    void retentionPreviewIsAdminOnlyReadOnlyAuditedAndAuditedPerCall() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        jdbcTemplate.update("""
                INSERT INTO refresh_tokens (user_id, token_hash, expires_at)
                VALUES (?, encode(digest(gen_random_uuid()::text, 'sha256'), 'hex'),
                        now() - interval '60 days')
                """, target.userId());
        long tokensBefore = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long.class, target.userId());
        long usersBefore = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM users", Long.class);

        String path = "/api/v1/admin/retention/preview";
        getWithAuth(path, moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getWithAuth(path + "?purpose=" + "p".repeat(201), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        MvcResult result = getWithAuth(path + "?purpose=quarterly_review", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.readOnly").value(true))
                .andExpect(jsonPath("$.jobs.length()").value(20))
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        JsonNode refreshJob = null;
        for (JsonNode job : body.path("jobs")) {
            if ("refresh-tokens".equals(job.path("job").asText())) {
                refreshJob = job;
            }
        }
        assertThat(refreshJob).isNotNull();
        assertThat(refreshJob.path("table").asText()).isEqualTo("refresh_tokens");
        assertThat(refreshJob.path("eligibleRows").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(body.path("totalEligible").asLong()).isGreaterThanOrEqualTo(1L);
        long totalEligible = body.path("totalEligible").asLong();

        // No rows were deleted.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long.class,
                target.userId())).isEqualTo(tokensBefore);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users", Long.class))
                .isEqualTo(usersBefore);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'RETENTION_PREVIEW' AND actor_id = ? AND target_type = 'RETENTION'
                  AND reason = 'quarterly_review' AND detail->>'totalEligible' = ?
                """, Integer.class, admin.userId(), Long.toString(totalEligible))).isOne();
    }

    private static JsonNode check(JsonNode body, String name) {
        for (JsonNode check : body.path("checks")) {
            if (name.equals(check.path("name").asText())) {
                return check;
            }
        }
        throw new AssertionError("Missing deletion check: " + name);
    }
}
