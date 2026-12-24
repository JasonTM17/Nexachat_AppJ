package com.nexachat.bot;


import com.nexachat.bot.service.BotOwnerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos.CreateBotRequest;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerCommandRequest;
import com.nexachat.bot.dto.BotOwnerDtos.PatchBotRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL evidence for the compatible legacy catalog, additive
 * bounded discovery cursor/query contract, complete installed conversation
 * metadata and current role/quota/block/epoch installation semantics.
 */
class BotDiscoveryIT extends BotTestSupport {

    private static final String DISCOVER = "/api/v1/bots/discover";
    private static final String CATALOG = "/api/v1/bots";

    @Autowired
    private BotOwnerService ownerService;

    private record DynamicBot(UUID id, String username, long metadataVersion) {
    }

    // -------------------------------------------------------------- fixtures

    private DynamicBot createDynamicBot(Actor owner, String username, String... commands) {
        var fresh = ownerService.createBot(owner.id(), UUID.randomUUID(),
                new CreateBotRequest(username, "Bot " + username, "Discovery test bot"));
        if (commands.length > 0) {
            List<OwnerCommandRequest> rows = new ArrayList<>();
            for (String command : commands) {
                rows.add(new OwnerCommandRequest(command, "Description " + command, " <arg>"));
            }
            var updated = ownerService.replaceCommands(owner.id(), fresh.bot().id(),
                    new CommandsRequest(rows));
            return new DynamicBot(fresh.bot().id(), username, updated.metadataVersion());
        }
        return new DynamicBot(fresh.bot().id(), username, fresh.bot().metadataVersion());
    }

    private UUID seedExternalBot(UUID ownerId, String username) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, display_name, show_presence, show_seen,
                                   suspended_at, suspended_reason, account_kind)
                VALUES (?, ?, FALSE, FALSE, now(), 'Bot identity', 'BOT')
                """, id, "Bulk " + username);
        jdbcTemplate.update("""
                INSERT INTO bots (id, owner_id, kind, username, description, enabled, metadata_version)
                VALUES (?, ?, 'EXTERNAL', ?, ?, TRUE, 1)
                """, id, ownerId, username, "Seeded " + username);
        return id;
    }

    private void insertInstallation(UUID conversationId, UUID botId, UUID installedBy) {
        jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?,?,?)",
                conversationId, botId, installedBy);
    }

    private JsonNode findBot(JsonNode bots, String username) {
        for (JsonNode bot : bots) {
            if (username.equals(bot.get("username").asText())) {
                return bot;
            }
        }
        return null;
    }

    private ResultActions discoverQuery(Actor actor, String q, Integer limit, String cursor) throws Exception {
        var request = get(DISCOVER).header(HttpHeaders.AUTHORIZATION, bearer(actor));
        if (q != null) request.param("q", q);
        if (limit != null) request.param("limit", limit.toString());
        if (cursor != null) request.param("cursor", cursor);
        return mockMvc.perform(request);
    }

    // ---------------------------------------------------------------- tests

    @Test
    void legacyCatalogKeepsBuiltinsFirstAndCapsFiftyWithCurrentDynamicMetadata() throws Exception {
        mockMvc.perform(get(CATALOG)).andExpect(status().isUnauthorized());
        Actor owner = newUser("Owner");
        DynamicBot feature = createDynamicBot(owner, "aaa_feature_bot", "ping");
        for (int i = 0; i < 55; i++) {
            seedExternalBot(owner.id(), String.format("bulk_%02d_bot", i));
        }

        JsonNode catalog = json(getAs(owner, CATALOG).andExpect(status().isOk()));
        assertThat(catalog).hasSize(50);
        assertThat(catalog.get(0).get("username").asText()).isEqualTo("helper_bot");
        assertThat(catalog.get(1).get("username").asText()).isEqualTo("dice_bot");
        assertThat(catalog.get(0).get("commands").get(2).get("usage").asText())
                .isEqualTo("/echo@helper_bot <text>");
        assertThat(catalog.get(0).get("installed").asBoolean()).isFalse();
        assertThat(catalog.get(1).get("installed").asBoolean()).isFalse();

        JsonNode dynamic = findBot(catalog, "aaa_feature_bot");
        assertThat(dynamic).isNotNull();
        assertThat(dynamic.get("kind").asText()).isEqualTo("EXTERNAL");
        assertThat(dynamic.get("enabled").asBoolean()).isTrue();
        assertThat(dynamic.get("metadataVersion").asLong()).isEqualTo(feature.metadataVersion());
        assertThat(dynamic.get("commands").get(0).get("usage").asText())
                .isEqualTo("/ping@aaa_feature_bot <arg>");

        long nextVersion = ownerService.replaceCommands(owner.id(), feature.id(), new CommandsRequest(
                List.of(new OwnerCommandRequest("pong", "Updated", " <arg>")))).metadataVersion();
        JsonNode refreshed = findBot(json(getAs(owner, CATALOG).andExpect(status().isOk())), "aaa_feature_bot");
        assertThat(refreshed.get("metadataVersion").asLong()).isEqualTo(nextVersion).isGreaterThan(feature.metadataVersion());
        assertThat(refreshed.get("commands").get(0).get("command").asText()).isEqualTo("pong");

        // Disabled external profiles disappear from the compatible catalog, while built-ins stay guaranteed.
        ownerService.updateBot(owner.id(), feature.id(), new PatchBotRequest(null, null, false));
        JsonNode afterDisable = json(getAs(owner, CATALOG).andExpect(status().isOk()));
        assertThat(afterDisable).hasSize(50);
        assertThat(findBot(afterDisable, "aaa_feature_bot")).isNull();
        assertThat(afterDisable.get(0).get("username").asText()).isEqualTo("helper_bot");
        assertThat(afterDisable.get(1).get("username").asText()).isEqualTo("dice_bot");
    }

    @Test
    void discoveryPaginatesBeyondFirstFiftyWithEscapedPrefixAndQueryBoundCursor() throws Exception {
        Actor owner = newUser("Owner");
        for (int i = 0; i < 60; i++) {
            seedExternalBot(owner.id(), String.format("alpha_%02d_bot", i));
        }
        seedExternalBot(owner.id(), "alphax_bot");
        seedExternalBot(owner.id(), "under_score_bot");
        UUID disabledId = seedExternalBot(owner.id(), "zz_disabled_bot");

        // Unescaped '_' or '%' would match everything; escaped LIKE keeps literal prefix semantics.
        assertThat(json(discoverQuery(owner, "%", null, null).andExpect(status().isOk()))
                .get("items")).isEmpty();
        assertThat(json(discoverQuery(owner, "_", null, null).andExpect(status().isOk()))
                .get("items")).isEmpty();

        JsonNode first = json(discoverQuery(owner, "  ALPHA_  ", 10, null).andExpect(status().isOk()));
        assertThat(first.get("items")).hasSize(10);
        assertThat(first.get("nextCursor").isNull()).isFalse();
        List<String> seen = new ArrayList<>();
        String cursor = first.get("nextCursor").asText();
        for (JsonNode item : first.get("items")) seen.add(item.get("username").asText());

        // Cursor is bound to the normalized q: same normalized query works, a different query fails.
        JsonNode normalizedAgain = json(discoverQuery(owner, "alpha_", 10, cursor)
                .andExpect(status().isOk()));
        assertThat(normalizedAgain.get("items").get(0).get("username").asText())
                .isEqualTo("alpha_10_bot");
        discoverQuery(owner, "alphax_", 10, cursor)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        while (cursor != null) {
            JsonNode page = json(discoverQuery(owner, "alpha_", 10, cursor).andExpect(status().isOk()));
            for (JsonNode item : page.get("items")) seen.add(item.get("username").asText());
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
        }
        assertThat(seen).hasSize(60).doesNotHaveDuplicates()
                .isSorted()
                .noneMatch(name -> name.equals("alphax_bot") || name.equals("under_score_bot"))
                .startsWith("alpha_00_bot", "alpha_01_bot");

        // Default limit is 20; max 50; a 50-row page leaves 10 rows on the next page.
        JsonNode defaultPage = json(discoverQuery(owner, "alpha_", null, null).andExpect(status().isOk()));
        assertThat(defaultPage.get("items")).hasSize(20);
        JsonNode maxPage = json(discoverQuery(owner, "alpha_", 50, null).andExpect(status().isOk()));
        assertThat(maxPage.get("items")).hasSize(50);
        JsonNode tail = json(discoverQuery(owner, "alpha_", 50, maxPage.get("nextCursor").asText())
                .andExpect(status().isOk()));
        assertThat(tail.get("items")).hasSize(10);
        assertThat(tail.get("nextCursor").isNull()).isTrue();

        // Discovery finds built-in profiles by prefix and honors the current available predicate.
        JsonNode helper = json(discoverQuery(owner, "HELP", null, null).andExpect(status().isOk()));
        assertThat(helper.get("items")).hasSize(1);
        assertThat(helper.get("items").get(0).get("username").asText()).isEqualTo("helper_bot");
        assertThat(helper.get("items").get(0).get("kind").asText()).isEqualTo("BUILTIN");

        ownerService.updateBot(owner.id(), disabledId, new PatchBotRequest(null, null, false));
        JsonNode afterDisable = json(discoverQuery(owner, "zz_disabled", null, null)
                .andExpect(status().isOk()));
        assertThat(afterDisable.get("items")).isEmpty();

        discoverQuery(owner, "a".repeat(33), null, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        discoverQuery(owner, "alpha", 0, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        discoverQuery(owner, "alpha", 51, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        discoverQuery(owner, "alpha", 10, "not-a-cursor")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        discoverQuery(owner, "alpha", 10, "x".repeat(600))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    void conversationListReturnsCompleteInstalledSetAndCurrentUninstalledBuiltinMetadata() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member");
        UUID chat = createGroup(owner, "Bots discovery", member);
        DynamicBot dynamic = createDynamicBot(owner, "zz_installed_bot", "ping");
        for (int i = 0; i < 55; i++) {
            seedExternalBot(owner.id(), String.format("aa_uninstalled_%02d_bot", i));
        }

        putAs(owner, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        JsonNode installed = json(putAs(owner, botsPath(chat) + "/zz_installed_bot").andExpect(status().isOk()));
        assertThat(findBot(installed.get("bots"), "helper_bot").get("installed").asBoolean()).isTrue();
        assertThat(findBot(installed.get("bots"), "dice_bot").get("installed").asBoolean()).isFalse();
        assertThat(findBot(installed.get("bots"), "dice_bot").get("kind").asText()).isEqualTo("BUILTIN");
        JsonNode dynamicDto = findBot(installed.get("bots"), "zz_installed_bot");
        assertThat(dynamicDto).isNotNull();
        assertThat(dynamicDto.get("installed").asBoolean()).isTrue();
        assertThat(dynamicDto.get("kind").asText()).isEqualTo("EXTERNAL");
        assertThat(dynamicDto.get("enabled").asBoolean()).isTrue();
        assertThat(dynamicDto.get("metadataVersion").asLong()).isEqualTo(dynamic.metadataVersion());
        assertThat(dynamicDto.get("commands").get(0).get("usage").asText())
                .isEqualTo("/ping@zz_installed_bot <arg>");
        // Discovery pages never substitute for the complete installed set.
        assertThat(findBot(installed.get("bots"), "aa_uninstalled_00_bot")).isNull();

        // Member is read-only, admin manages; metadata updates are immediately current here.
        JsonNode memberView = json(getAs(member, botsPath(chat)).andExpect(status().isOk()));
        assertThat(memberView.get("canManage").asBoolean()).isFalse();
        assertThat(memberView.get("available").asBoolean()).isTrue();
        JsonNode adminView = json(getAs(owner, botsPath(chat)).andExpect(status().isOk()));
        assertThat(adminView.get("canManage").asBoolean()).isTrue();
        long updatedVersion = ownerService.replaceCommands(owner.id(), dynamic.id(), new CommandsRequest(
                List.of(new OwnerCommandRequest("pong", "Updated", "")))).metadataVersion();
        JsonNode current = json(getAs(owner, botsPath(chat)).andExpect(status().isOk()));
        JsonNode updatedDynamic = findBot(current.get("bots"), "zz_installed_bot");
        assertThat(updatedDynamic.get("metadataVersion").asLong()).isEqualTo(updatedVersion)
                .isGreaterThan(dynamic.metadataVersion());
        assertThat(updatedDynamic.get("commands").get(0).get("command").asText()).isEqualTo("pong");

        // Installed unavailable rows remain visible and removable; they are not silently dropped.
        ownerService.updateBot(owner.id(), dynamic.id(), new PatchBotRequest(null, null, false));
        JsonNode unavailable = json(getAs(owner, botsPath(chat)).andExpect(status().isOk()));
        JsonNode disabledDto = findBot(unavailable.get("bots"), "zz_installed_bot");
        assertThat(disabledDto.get("installed").asBoolean()).isTrue();
        assertThat(disabledDto.get("enabled").asBoolean()).isFalse();
        JsonNode removed = json(deleteAs(owner, botsPath(chat) + "/zz_installed_bot")
                .andExpect(status().isOk()));
        assertThat(findBot(removed.get("bots"), "zz_installed_bot")).isNull();
        assertThat(findBot(removed.get("bots"), "dice_bot").get("installed").asBoolean()).isFalse();
        assertThat(findBot(removed.get("bots"), "helper_bot").get("installed").asBoolean()).isTrue();
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", chat)).isEqualTo(1);
    }

    @Test
    void installAndRemoveEnforceRoleQuotaEpochAndOwnBlockOutwardOnly() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member"), outsider = newUser("Outside");
        UUID group = createGroup(owner, "Install guards", member);
        DynamicBot first = createDynamicBot(owner, "role_target_bot");
        putAs(member, botsPath(group) + "/role_target_bot")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getAs(outsider, botsPath(group)).andExpect(status().isForbidden());
        putAs(outsider, botsPath(group) + "/role_target_bot").andExpect(status().isForbidden());
        deleteAs(outsider, botsPath(group) + "/role_target_bot").andExpect(status().isForbidden());

        putAs(owner, botsPath(group) + "/unknown_bot")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        putAs(owner, botsPath(group) + "/role_target_bot").andExpect(status().isOk());
        UUID firstEpoch = jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id=? AND bot_id=?",
                UUID.class, group, first.id());
        putAs(owner, botsPath(group) + "/role_target_bot").andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id=? AND bot_id=?",
                UUID.class, group, first.id())).isEqualTo(firstEpoch);
        deleteAs(owner, botsPath(group) + "/role_target_bot").andExpect(status().isOk());
        putAs(owner, botsPath(group) + "/role_target_bot").andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id=? AND bot_id=?",
                UUID.class, group, first.id())).isNotEqualTo(firstEpoch);

        // Quota: 32 distinct installations are the cap under the conversation lock.
        UUID quotaChat = createGroup(owner, "Quota chat", member);
        List<DynamicBot> bots = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            String username = String.format("quota_%02d_bot", i);
            UUID id = seedExternalBot(owner.id(), username);
            bots.add(new DynamicBot(id, username, 1L));
        }
        for (int i = 0; i < 32; i++) {
            insertInstallation(quotaChat, bots.get(i).id(), owner.id());
        }
        putAs(owner, botsPath(quotaChat) + "/quota_32_bot")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.details.reason").value("quota"))
                .andExpect(jsonPath("$.error.details.limit").value(32));
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", quotaChat))
                .isEqualTo(32);
        JsonNode removedQuotaRow = json(deleteAs(owner, botsPath(quotaChat) + "/quota_00_bot")
                .andExpect(status().isOk()));
        assertThat(removedQuotaRow.get("bots")).hasSize(33); // 31 installed + helper_bot + dice_bot
        putAs(owner, botsPath(quotaChat) + "/quota_32_bot").andExpect(status().isOk());
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", quotaChat))
                .isEqualTo(32);

        // Outward block: only the caller's own block is disclosed; peer block stays invisible.
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob);
        String helperPath = botsPath(chat) + "/helper_bot";
        JsonNode initial = json(getAs(alice, botsPath(chat)).andExpect(status().isOk()));
        JsonNode initialPut = json(putAs(alice, helperPath).andExpect(status().isOk()));
        JsonNode initialDelete = json(deleteAs(alice, helperPath).andExpect(status().isOk()));
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id,blocked_id) VALUES (?,?)", bob.id(), alice.id());
        assertThat(json(getAs(alice, botsPath(chat)).andExpect(status().isOk()))).isEqualTo(initial);
        assertThat(json(putAs(alice, helperPath).andExpect(status().isOk()))).isEqualTo(initialPut);
        assertThat(json(deleteAs(alice, helperPath).andExpect(status().isOk()))).isEqualTo(initialDelete);
        putAs(alice, helperPath).andExpect(status().isOk());

        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id,blocked_id) VALUES (?,?)", alice.id(), bob.id());
        getAs(alice, botsPath(chat)).andExpect(status().isOk())
                .andExpect(jsonPath("$.unavailableReason").value("BLOCKED"))
                .andExpect(jsonPath("$.available").value(false));
        putAs(alice, helperPath).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("BLOCKED"));
        deleteAs(alice, helperPath).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("BLOCKED"));

        Actor carol = newUser("Carol"), dave = newUser("Dave");
        UUID encrypted = openDirect(carol, dave);
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled=true WHERE id=?", encrypted);
        getAs(carol, botsPath(encrypted)).andExpect(status().isOk())
                .andExpect(jsonPath("$.unavailableReason").value("E2EE"));
        putAs(carol, botsPath(encrypted) + "/helper_bot").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("E2EE_AI_UNAVAILABLE"));
    }
}
