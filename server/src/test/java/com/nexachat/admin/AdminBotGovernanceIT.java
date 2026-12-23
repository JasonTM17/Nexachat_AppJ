package com.nexachat.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.BotTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL + HTTP evidence for admin bot governance (V101): live-ADMIN
 * reads, summary/filter/detail projections, step-up-protected disable / enable /
 * credential revocation, pending-update fencing, owner lockout, bot API token
 * effect, owner rotation recovery and immutable audit rows.
 */
class AdminBotGovernanceIT extends BotTestSupport {

    private static final String BASE = "/api/v1/admin/bots";
    private static final String PURPOSE = "BOT_GOVERNANCE";
    private static final UUID HELPER_BOT = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private Actor admin;
    private Actor moderator;
    private Actor auditor;
    private Actor support;
    private Actor owner;
    private Actor alice;
    private Actor bob;

    @BeforeEach
    void governanceActors() {
        admin = withRole(newUser("Gov Admin"), "ADMIN");
        moderator = withRole(newUser("Gov Mod"), "MODERATOR");
        auditor = withRole(newUser("Gov Auditor"), "AUDITOR");
        support = withRole(newUser("Gov Support"), "SUPPORT");
        owner = newUser("Gov Owner");
        alice = newUser("Gov Alice");
        bob = newUser("Gov Bob");
    }

    private ResultActions mutate(Actor actor, UUID botId, String action, String reason,
                                boolean withStepUp) throws Exception {
        var request = post(BASE + "/" + botId + "/" + action)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor));
        if (withStepUp) {
            request.header("X-Admin-Step-Up", adminStepUp(actor, PURPOSE));
        }
        return mockMvc.perform(request
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
    }

    private IssuedBot preparedBot(String username, UUID chat, Actor sender) throws Exception {
        IssuedBot bot = createOwnedExternalBot(owner, username, "Governance " + username);
        setPingCommand(bot);
        installExternalBot(alice, chat, username);
        sendPingCommand(chat, sender, username, "pending");
        return bot;
    }

    private long auditCount(String action, UUID botId) {
        return jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = ? AND target_type = 'BOT' AND target_id = ?
                """, Long.class, action, botId.toString());
    }

    private JsonNode findItem(JsonNode page, String username) {
        for (JsonNode item : page.path("items")) {
            if (username.equals(item.path("username").asText())) {
                return item;
            }
        }
        throw new AssertionError("Bot not found in page: " + username);
    }

    @Test
    void adminListsBotsWithSummaryFiltersDetailAndRoleGuards() throws Exception {
        UUID chat = openDirect(alice, bob);
        IssuedBot bot = preparedBot("gov_alpha_bot", chat, alice);
        long generation = jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, bot.id());

        MvcResult listed = getAs(admin, BASE + "?size=100")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        JsonNode page = json(listed);
        JsonNode alpha = findItem(page, "gov_alpha_bot");
        assertThat(alpha.path("kind").asText()).isEqualTo("EXTERNAL");
        assertThat(alpha.path("enabled").asBoolean()).isTrue();
        assertThat(alpha.path("adminDisabled").asBoolean()).isFalse();
        assertThat(alpha.path("deleted").asBoolean()).isFalse();
        assertThat(alpha.path("ownerId").asText()).isEqualTo(owner.id().toString());
        assertThat(alpha.path("ownerDisplayName").asText()).isEqualTo("Gov Owner");
        assertThat(alpha.path("commandCount").asLong()).isEqualTo(1);
        assertThat(alpha.path("installCount").asLong()).isEqualTo(1);
        assertThat(alpha.path("credentialActive").asBoolean()).isTrue();
        assertThat(alpha.path("credentialGeneration").asLong()).isEqualTo(1);
        assertThat(alpha.path("delivery").path("mode").asText()).isEqualTo("POLLING");
        assertThat(alpha.path("delivery").path("pendingUpdateCount").asLong()).isEqualTo(1);
        assertThat(alpha.path("delivery").path("generation").asLong()).isEqualTo(generation);

        JsonNode summary = page.path("summary");
        assertThat(summary.path("builtin").asLong()).isEqualTo(2);
        assertThat(summary.path("external").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(summary.path("enabled").asLong()).isGreaterThanOrEqualTo(3);
        assertThat(summary.path("polling").asLong()).isGreaterThanOrEqualTo(3);
        assertThat(summary.path("pendingUpdates").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(summary.path("inFlightUpdates").asLong()).isZero();

        JsonNode builtins = json(getAs(admin, BASE + "?kind=BUILTIN")
                .andExpect(status().isOk()).andReturn());
        assertThat(builtins.path("items")).hasSize(2);
        assertThat(findItem(builtins, "helper_bot").path("kind").asText()).isEqualTo("BUILTIN");

        JsonNode byQuery = json(getAs(admin, BASE + "?q=gov_alpha&status=ACTIVE&delivery=POLLING")
                .andExpect(status().isOk()).andReturn());
        assertThat(byQuery.path("total").asLong()).isEqualTo(1);
        assertThat(findItem(byQuery, "gov_alpha_bot").path("id").asText())
                .isEqualTo(bot.id().toString());

        JsonNode byOwner = json(mockMvc.perform(get(BASE)
                        .param("q", "Gov Owner").param("kind", "EXTERNAL")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andReturn());
        assertThat(byOwner.path("total").asLong()).isEqualTo(1);

        MvcResult detail = getAs(admin, BASE + "/" + bot.id())
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        JsonNode detailJson = json(detail);
        assertThat(detailJson.path("bot").path("username").asText()).isEqualTo("gov_alpha_bot");
        assertThat(detailJson.path("bot").path("ownerEmail").isNull()).isTrue();
        assertThat(detailJson.path("adminDisabledBy").isNull()).isTrue();
        assertThat(detailJson.path("commands")).hasSize(1);
        assertThat(detailJson.path("commands").get(0).path("command").asText()).isEqualTo("ping");

        for (Actor staff : new Actor[]{moderator, auditor, support}) {
            getAs(staff, BASE)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
            getAs(staff, BASE + "/" + bot.id())
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        }
        getAs(alice, BASE).andExpect(status().isForbidden());
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());

        getAs(admin, BASE + "?kind=BOGUS")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getAs(admin, BASE + "?status=OPEN")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getAs(admin, BASE + "?delivery=EMAIL")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getAs(admin, BASE + "/" + UUID.randomUUID())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
    }

    @Test
    void disableQuarantinesBotDropsPendingUpdatesAndBlocksOwnerReenable() throws Exception {
        UUID chat = openDirect(alice, bob);
        IssuedBot bot = preparedBot("gov_disable_bot", chat, alice);
        long beforeGeneration = jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, bot.id());
        String token = bot.token();

        mutate(admin, bot.id(), "disable", "Abuse investigation", false)
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT enabled FROM bots WHERE id = ?", Boolean.class, bot.id())).isTrue();
        assertThat(auditCount("BOT_DISABLE", bot.id())).isZero();

        // ADMIN is enforced before step-up/state for non-admin staff.
        mutate(moderator, bot.id(), "disable", "Moderator attempt", true)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        assertThat(auditCount("BOT_DISABLE", bot.id())).isZero();

        MvcResult disabled = mutate(admin, bot.id(), "disable", "  Abuse investigation  ", true)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        JsonNode disabledJson = json(disabled);
        assertThat(disabledJson.path("bot").path("adminDisabled").asBoolean()).isTrue();
        assertThat(disabledJson.path("bot").path("enabled").asBoolean()).isFalse();
        assertThat(disabledJson.path("bot").path("adminDisabledReason").asText())
                .isEqualTo("Abuse investigation");
        assertThat(disabledJson.path("adminDisabledBy").asText()).isEqualTo(admin.id().toString());
        assertThat(disabledJson.path("adminDisabledByName").asText()).isEqualTo("Gov Admin");
        assertThat(disabledJson.path("bot").path("delivery").path("pendingUpdateCount").asLong())
                .isZero();
        assertThat(disabledJson.path("bot").path("delivery").path("generation").asLong())
                .isGreaterThan(beforeGeneration);

        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT enabled, admin_disabled_by, admin_disabled_reason, delivery_generation
                FROM bots WHERE id = ?
                """, bot.id());
        assertThat(row.get("enabled")).isEqualTo(false);
        assertThat(row.get("admin_disabled_by")).isEqualTo(admin.id());
        assertThat(row.get("admin_disabled_reason")).isEqualTo("Abuse investigation");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT state || '|' || drop_reason || '|' || (lease_id IS NULL) || '|' || (lease_until IS NULL)
                FROM bot_updates WHERE bot_id = ?
                """, String.class, bot.id())).isEqualTo("DROPPED|ADMIN_DISABLED|true|true");

        Map<String, Object> audit = jdbcTemplate.queryForMap("""
                SELECT actor_id, actor_role, reason, detail::text AS detail
                FROM admin_audit_log WHERE action = 'BOT_DISABLE' AND target_type = 'BOT'
                  AND target_id = ?
                """, bot.id().toString());
        assertThat(audit.get("actor_id")).isEqualTo(admin.id());
        assertThat(audit.get("actor_role")).isEqualTo("ADMIN");
        assertThat(audit.get("reason")).isEqualTo("Abuse investigation");
        assertThat(String.valueOf(audit.get("detail"))).contains("gov_disable_bot").contains("pendingDropped");

        // Disabled bot API token is refused; owner cannot clear the admin block.
        mockMvc.perform(post("/api/v1/bot-api/getMe").header("X-NexaChat-Bot-Token", token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        mockMvc.perform(patch("/api/v1/bots/me/" + bot.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("BOT_UNAVAILABLE"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT enabled FROM bots WHERE id = ?", Boolean.class, bot.id())).isFalse();

        // Repeat disable is idempotent and does not add a second audit row.
        mutate(admin, bot.id(), "disable", "Second attempt", true).andExpect(status().isOk());
        assertThat(auditCount("BOT_DISABLE", bot.id())).isEqualTo(1);

        mutate(admin, bot.id(), "enable", "Cleared", false)
                .andExpect(status().isPreconditionRequired());
        MvcResult enabled = mutate(admin, bot.id(), "enable", "Cleared", true)
                .andExpect(status().isOk()).andReturn();
        JsonNode enabledJson = json(enabled);
        assertThat(enabledJson.path("bot").path("enabled").asBoolean()).isTrue();
        assertThat(enabledJson.path("bot").path("adminDisabled").asBoolean()).isFalse();
        assertThat(enabledJson.path("adminDisabledBy").isNull()).isTrue();
        assertThat(enabledJson.path("adminDisabledByName").isNull()).isTrue();
        assertThat(auditCount("BOT_ENABLE", bot.id())).isEqualTo(1);
        mockMvc.perform(post("/api/v1/bot-api/getMe").header("X-NexaChat-Bot-Token", token))
                .andExpect(status().isOk());

        mutate(admin, bot.id(), "enable", "Repeat", true).andExpect(status().isOk());
        assertThat(auditCount("BOT_ENABLE", bot.id())).isEqualTo(1);

        mutate(admin, HELPER_BOT, "disable", "Builtin attempt", true)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT enabled FROM bots WHERE id = ?", Boolean.class, HELPER_BOT)).isTrue();
        assertThat(auditCount("BOT_DISABLE", HELPER_BOT)).isZero();
    }

    @Test
    void revokeCredentialsFencesDeliveryAndAllowsOwnerRotationRecovery() throws Exception {
        UUID chat = openDirect(alice, bob);
        IssuedBot bot = preparedBot("gov_revoke_bot", chat, alice);
        long beforeGeneration = jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, bot.id());

        mutate(admin, bot.id(), "revoke-credentials", "Token leaked", false)
                .andExpect(status().isPreconditionRequired());

        MvcResult revoked = mutate(admin, bot.id(), "revoke-credentials", "Token leaked", true)
                .andExpect(status().isOk()).andReturn();
        JsonNode revokedJson = json(revoked);
        assertThat(revokedJson.path("bot").path("credentialActive").asBoolean()).isFalse();
        assertThat(revokedJson.path("bot").path("credentialGeneration").asLong()).isEqualTo(2);
        assertThat(revokedJson.path("bot").path("delivery").path("pendingUpdateCount").asLong())
                .isZero();
        assertThat(revokedJson.path("bot").path("delivery").path("generation").asLong())
                .isGreaterThan(beforeGeneration);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT token_hash IS NULL FROM bots WHERE id = ?", Boolean.class, bot.id())).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT state || '|' || drop_reason FROM bot_updates WHERE bot_id = ?
                """, String.class, bot.id())).isEqualTo("DROPPED|ADMIN_CREDENTIAL_REVOKE");
        assertThat(auditCount("BOT_CREDENTIAL_REVOKE", bot.id())).isEqualTo(1);

        mockMvc.perform(post("/api/v1/bot-api/getMe").header("X-NexaChat-Bot-Token", bot.token()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));

        // Repeat revoke when already inactive is idempotent (no extra audit).
        mutate(admin, bot.id(), "revoke-credentials", "Repeat", true).andExpect(status().isOk());
        assertThat(auditCount("BOT_CREDENTIAL_REVOKE", bot.id())).isEqualTo(1);

        // Owner can recover with an explicit rotation using a fresh idempotency key.
        MvcResult rotated = mockMvc.perform(post("/api/v1/bots/me/" + bot.id() + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode rotatedJson = json(rotated);
        String freshToken = rotatedJson.path("token").asText();
        assertThat(freshToken).startsWith("nxb_").isNotEqualTo(bot.token());
        assertThat(rotatedJson.path("bot").path("credentialActive").asBoolean()).isTrue();
        assertThat(rotatedJson.path("bot").path("credentialGeneration").asLong()).isEqualTo(3);
        mockMvc.perform(post("/api/v1/bot-api/getMe").header("X-NexaChat-Bot-Token", freshToken))
                .andExpect(status().isOk());

        mutate(admin, HELPER_BOT, "revoke-credentials", "Builtin attempt", true)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(auditCount("BOT_CREDENTIAL_REVOKE", HELPER_BOT)).isZero();
    }

    @Test
    void webhookHealthIsProjectedWithoutUrlSecretsAndErrorFilterWorks() throws Exception {
        UUID chat = openDirect(alice, bob);
        IssuedBot bot = createOwnedExternalBot(owner, "gov_hook_bot", "Governance Hook");
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config
                SET mode = 'WEBHOOK', webhook_url = ?, last_error_at = now(),
                    last_error_code = 'RECEIVER_TIMEOUT', next_retry_at = now() + interval '1 minute'
                WHERE bot_id = ?
                """, "https://hooks.example.test/nexa?token=super-secret#fragment", bot.id());

        MvcResult detail = getAs(admin, BASE + "/" + bot.id())
                .andExpect(status().isOk()).andReturn();
        JsonNode delivery = json(detail).path("bot").path("delivery");
        assertThat(delivery.path("mode").asText()).isEqualTo("WEBHOOK");
        assertThat(delivery.path("webhookEndpoint").asText())
                .isEqualTo("https://hooks.example.test/nexa");
        assertThat(delivery.path("secretConfigured").asBoolean()).isFalse();
        assertThat(delivery.path("lastErrorCode").asText()).isEqualTo("RECEIVER_TIMEOUT");
        assertThat(detail.getResponse().getContentAsString()).doesNotContain("super-secret")
                .doesNotContain("fragment");

        JsonNode errors = json(getAs(admin, BASE + "?delivery=ERROR")
                .andExpect(status().isOk()).andReturn());
        assertThat(errors.path("items").toString()).contains("gov_hook_bot");
        assertThat(errors.path("summary").path("deliveryErrors").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(errors.path("summary").path("webhook").asLong()).isGreaterThanOrEqualTo(1);
    }
}
