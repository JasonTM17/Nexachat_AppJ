package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class AdminMessageMonitorIT extends SecurityITBase {
    private static final Map<String, String> LIST = Map.of("purpose", "FRAUD");
    private static final Map<String, String> REVEAL = Map.of("purpose", "FRAUD", "reason", "Review case 12");
    private static final String TEXT = "private test message";

    private String url(Registered user) {
        return "/api/v1/admin/users/" + user.userId() + "/messages";
    }

    private UUID chat(Registered user) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO conversations (type, created_by, direct_key)
                VALUES ('DIRECT', ?, ?) RETURNING id
                """, UUID.class, user.userId(), UUID.randomUUID().toString());
    }

    private UUID send(Registered user, UUID chat) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id,sender_id,client_message_id,type,content)
                VALUES (?,?,gen_random_uuid(),'TEXT',?) RETURNING id
                """, UUID.class, chat, user.userId(), TEXT);
    }

    private org.springframework.test.web.servlet.ResultActions reveal(
            Registered actor, String path, Object body) throws Exception {
        return postJson(path, body, actor.accessToken(),
                withStepUp(adminStepUp(actor, "CONTENT_REVEAL")));
    }

    @Test
    public void listIsMetadataOnlyAndRevealIsBoundToSenderRoleReasonAndAudit() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", mod.userId());
        UUID chat = chat(user);
        UUID id = send(user, chat);
        UUID other = send(mod, chat);
        String path = url(user);
        String reveal = path + "/" + id + "/reveal";
        for (String endpoint : new String[]{path, reveal}) {
            postJson(endpoint, REVEAL).andExpect(status().isUnauthorized());
            postJson(endpoint, REVEAL, user.accessToken()).andExpect(status().isForbidden());
            postJson(endpoint, REVEAL, mod.accessToken()).andExpect(status().isForbidden());
        }
        postJson(path, Map.of("purpose", "OTHER"), admin.accessToken()).andExpect(status().isBadRequest());
        String metadata = postJson(path, LIST, admin.accessToken()).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].state").value("AVAILABLE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(metadata).doesNotContain(TEXT, "content", other.toString());
        postJson(reveal, LIST, admin.accessToken()).andExpect(status().isBadRequest());
        postJson(reveal, Map.of("purpose", "FRAUD", "reason", "  "), admin.accessToken())
                .andExpect(status().isBadRequest());
        reveal(admin, path + "/" + other + "/reveal", REVEAL).andExpect(status().isForbidden());
        reveal(admin, reveal, REVEAL).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.content").value(TEXT));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action='MESSAGE_REVEAL' AND actor_id=?
                AND target_id=? AND reason='Review case 12' AND detail->>'purpose'='FRAUD'
                AND detail->>'userId'=? AND detail::text NOT LIKE '%private test message%'
                """, Integer.class, admin.userId(), id.toString(), user.userId().toString())).isOne();
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", admin.userId());
        postJson(reveal, REVEAL, admin.accessToken()).andExpect(status().isForbidden());
        postJson(path, LIST, admin.accessToken()).andExpect(status().isForbidden());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE actor_id=? AND target_id=?
                AND action='MESSAGE_TIMELINE_DENIED' AND detail->>'denied'='access-denied'
                """, Integer.class, admin.userId(), user.userId().toString())).isOne();
    }

    @Test
    public void authenticatedEarlyDenialsAreAuditedOnceWithoutRejectedInputs() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered sender = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role='MODERATOR' WHERE id=?", mod.userId());
        UUID id = send(sender, chat(sender));
        String path = url(sender);
        String reveal = path + "/" + id + "/reveal";
        postJson(reveal, LIST, admin.accessToken()).andExpect(status().isBadRequest());
        postJson(reveal, Map.of("purpose", "FRAUD", "reason", "   "), admin.accessToken())
                .andExpect(status().isBadRequest());
        postJson(path, Map.of("purpose", TEXT), admin.accessToken()).andExpect(status().isBadRequest());
        postJson(reveal, REVEAL, mod.accessToken()).andExpect(status().isForbidden());
        postJson(path, LIST, sender.accessToken()).andExpect(status().isForbidden());
        postJson(reveal, REVEAL, sender.accessToken()).andExpect(status().isForbidden());
        postJson(reveal, REVEAL).andExpect(status().isUnauthorized());
        assertDenied(admin, "ADMIN", "MESSAGE_REVEAL_DENIED", id, sender, 400, 2);
        assertDenied(admin, "ADMIN", "MESSAGE_TIMELINE_DENIED", sender.userId(), sender, 400, 1);
        assertDenied(mod, "MODERATOR", "MESSAGE_REVEAL_DENIED", id, sender, 403, 1);
        assertDenied(sender, "USER", "MESSAGE_TIMELINE_DENIED", sender.userId(), sender, 403, 1);
        assertDenied(sender, "USER", "MESSAGE_REVEAL_DENIED", id, sender, 403, 1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE target_id IN (?, ?)
                AND action LIKE 'MESSAGE_%'
                """, Integer.class, id.toString(), sender.userId().toString())).isEqualTo(6);
    }

    private void assertDenied(Registered actor, String role, String action, UUID target, Registered sender,
                              int statusCode, int count) {
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE actor_id=? AND actor_role=? AND action=?
                AND target_id=? AND detail->>'userId'=? AND (detail->>'status')::int=?
                AND detail->>'denied' IS NOT NULL AND reason IS NULL
                AND detail::text NOT LIKE '%Review case%' AND detail::text NOT LIKE '%private test message%'
                """, Integer.class, actor.userId(), role, action, target.toString(),
                sender.userId().toString(), statusCode)).isEqualTo(count);
    }

    @Test
    public void eligibilityIsRecheckedAtRevealAndDenialsAreAudited() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        UUID chat = chat(user);
        UUID id = send(user, chat);
        String reveal = url(user) + "/" + id + "/reveal";
        postJson(url(user), LIST, admin.accessToken()).andExpect(status().isOk());
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled=true WHERE id=?", chat);
        reveal(admin, reveal, REVEAL).andExpect(status().isForbidden());
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled=false WHERE id=?", chat);
        jdbcTemplate.update("INSERT INTO conversation_ai_opt_outs(conversation_id,user_id) VALUES (?,?)",
                chat, user.userId());
        reveal(admin, reveal, REVEAL).andExpect(status().isForbidden());
        jdbcTemplate.update("DELETE FROM conversation_ai_opt_outs WHERE conversation_id=?", chat);
        for (String change : new String[]{
                "peer_suppressed=true", "peer_suppressed=false, expires_at=now()",
                "expires_at=null, encryption='E2EE_V1', e2ee_envelopes='[]'",
                "encryption='E2EE_V2', content='e2ee2:opaque'",
                "encryption=null, e2ee_envelopes=null, deleted_at=now(), content=null"}) {
            jdbcTemplate.update("UPDATE messages SET " + change + " WHERE id=?", id);
            reveal(admin, reveal, REVEAL).andExpect(status().isForbidden());
        }
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE target_id=? AND action='MESSAGE_REVEAL'
                AND detail->>'denied'='unavailable'
                """, Integer.class, id.toString())).isEqualTo(7);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE target_id=? AND action='MESSAGE_REVEAL_DENIED'
                """, Integer.class, id.toString())).isZero();
    }

    @Test
    public void disclosureIsDeniedWhileSenderIsChangingConsent() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        UUID chat = chat(user);
        UUID id = send(user, chat);
        String reveal = url(user) + "/" + id + "/reveal";
        // Use a separate connection so the app can still audit the denial with its two-slot pool.
        try (var gate = java.sql.DriverManager.getConnection(
                System.getenv().getOrDefault("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"),
                System.getenv().getOrDefault("IT_DB_USER", "nexachat"),
                System.getenv().getOrDefault("IT_DB_PASSWORD", "nexachat"))) {
            gate.setAutoCommit(false);
            var pending = new org.springframework.jdbc.core.JdbcTemplate(
                    new org.springframework.jdbc.datasource.SingleConnectionDataSource(gate, true));
            com.nexachat.summary.support.SafetyConsentLock.beforeConsentChange(pending, chat, user.userId());
            reveal(admin, reveal, REVEAL).andExpect(status().isForbidden());
            pending.update("INSERT INTO conversation_ai_opt_outs(conversation_id,user_id) VALUES (?,?)",
                    chat, user.userId());
            gate.commit();
        }
        reveal(admin, reveal, REVEAL).andExpect(status().isForbidden());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE target_id=? AND action='MESSAGE_REVEAL'
                AND detail->>'denied'='unavailable'
                """, Integer.class, id.toString())).isEqualTo(2);
    }

    @Test
    public void failedRevealStillBurnsTheStepUpToken() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        UUID chat = chat(user);
        UUID removed = send(user, chat);
        UUID eligible = send(user, chat);
        jdbcTemplate.update("UPDATE messages SET deleted_at = now(), content = NULL WHERE id = ?", removed);
        String stepUpToken = adminStepUp(admin, "CONTENT_REVEAL");

        postJson(url(user) + "/" + removed + "/reveal", REVEAL, admin.accessToken(),
                withStepUp(stepUpToken))
                .andExpect(status().isForbidden());
        // The refusal must not roll back the token consumption: replaying the
        // same step-up token against an eligible message is rejected with 428.
        postJson(url(user) + "/" + eligible + "/reveal", REVEAL, admin.accessToken(),
                withStepUp(stepUpToken))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
    }

    @Test
    public void syntacticRefusalDoesNotBurnTheStepUpToken() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        UUID chat = chat(user);
        UUID eligible = send(user, chat);
        String stepUpToken = adminStepUp(admin, "CONTENT_REVEAL");

        // NUL in the reason is a 400 validation refusal checked before redemption.
        postJson(url(user) + "/" + eligible + "/reveal",
                Map.of("purpose", "FRAUD", "reason", "bad\0reason"),
                admin.accessToken(), withStepUp(stepUpToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        // The unconsumed token still works for the valid request.
        postJson(url(user) + "/" + eligible + "/reveal", REVEAL, admin.accessToken(),
                withStepUp(stepUpToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value(TEXT));
    }

    @Test
    public void olderPagesStayStableWhileNewMessagesArrive() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        UUID chat = chat(user);
        UUID oldest = send(user, chat);
        for (int i = 0; i < 25; i++) send(user, chat);
        String page = postJson(url(user), LIST, admin.accessToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true)).andReturn().getResponse().getContentAsString();
        String cursor = objectMapper.readTree(page).path("items").get(24).path("seq").asText();
        UUID fresh = send(user, chat);
        postJson(url(user), LIST, admin.accessToken()).andExpect(jsonPath("$.items[0].id").value(fresh.toString()));
        postJson(url(user), Map.of("purpose", "FRAUD", "before", cursor), admin.accessToken())
                .andExpect(jsonPath("$.items[0].id").value(oldest.toString()))
                .andExpect(jsonPath("$.hasMore").value(false));
    }
}
