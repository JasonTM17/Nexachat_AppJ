package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.dao.DataIntegrityViolationException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BotFlowIT extends BotTestSupport {
    @Test void catalogIsAuthenticatedAndMetadataMatchesRouting() throws Exception {
        mockMvc.perform(get("/api/v1/bots")).andExpect(status().isUnauthorized());
        Actor owner = newUser("Owner");
        getAs(owner, "/api/v1/bots").andExpect(status().isOk())
            .andExpect(jsonPath("$[0].username").value("helper_bot"))
            .andExpect(jsonPath("$[0].commands[2].usage").value("/echo@helper_bot <text>"))
            .andExpect(jsonPath("$[1].username").value("dice_bot"));
    }
    @Test void groupManagementRequiresCurrentAdminAndMembership() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member"), outsider = newUser("Outside");
        UUID chat = createGroup(owner, "Bots", member);
        getAs(member, botsPath(chat)).andExpect(status().isOk())
            .andExpect(jsonPath("$.canManage").value(false)).andExpect(jsonPath("$.available").value(true));
        putAs(member, botsPath(chat) + "/helper_bot").andExpect(status().isForbidden())
            .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getAs(outsider, botsPath(chat)).andExpect(status().isForbidden());
        putAs(outsider, botsPath(chat) + "/helper_bot").andExpect(status().isForbidden());
        deleteAs(outsider, botsPath(chat) + "/helper_bot").andExpect(status().isForbidden());
        putAs(owner, botsPath(chat) + "/unknown_bot").andExpect(status().isBadRequest());
        putAs(owner, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        jdbcTemplate.update("UPDATE conversation_members SET role='MEMBER' WHERE conversation_id=? AND user_id=?", chat, owner.id());
        deleteAs(owner, botsPath(chat) + "/helper_bot").andExpect(status().isForbidden());
    }
    @Test void installationAndRemovalAreIdempotentWithoutChangingDirectRoster() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob);
        for (int i = 0; i < 2; i++) putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk())
            .andExpect(jsonPath("$.bots[0].installed").value(true));
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", chat)).isEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id=?", chat)).isEqualTo(2);
        for (int i = 0; i < 2; i++) deleteAs(bob, botsPath(chat) + "/helper_bot").andExpect(status().isOk())
            .andExpect(jsonPath("$.bots[0].installed").value(false));
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", chat)).isZero();
    }
    @Test void encryptedAndBlockedChatsAreUnavailable() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob);
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled=true WHERE id=?", chat);
        getAs(alice, botsPath(chat)).andExpect(status().isOk()).andExpect(jsonPath("$.unavailableReason").value("E2EE"));
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isConflict());
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled=false WHERE id=?", chat);
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", alice.id(), bob.id());
        getAs(alice, botsPath(chat)).andExpect(status().isOk()).andExpect(jsonPath("$.unavailableReason").value("BLOCKED"));
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isForbidden());
    }
    @Test void botIdentitiesHaveNoCredentialsAndCannotAuthenticate() throws Exception {
        for (var bot : BotCatalog.all()) {
            assertThat(countRows("SELECT count(*) FROM users WHERE id=? AND phone IS NULL AND email IS NULL AND password_hash IS NULL AND suspended_at IS NOT NULL", bot.id())).isEqualTo(1);
            String token = jwtService.generateAccessToken(userRepository.findById(bot.id()).orElseThrow());
            mockMvc.perform(get("/api/v1/bots").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        }
    }
    @Test void newCommandPersistsAttributedReplyAndRetryDoesNotDuplicate() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob);
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        UUID key = UUID.randomUUID();
        var sent = json(sendText(chat, alice, key, "/echo Xin chào 🙂").andExpect(status().isCreated()));
        UUID source = UUID.fromString(sent.get("id").asText());
        var reply = jdbcTemplate.queryForMap("SELECT id,seq,sender_id,content,reply_to_id,change_version FROM messages WHERE reply_to_id=?", source);
        assertThat(reply.get("sender_id")).isEqualTo(BotCatalog.all().getFirst().id());
        assertThat(reply.get("content")).isEqualTo("Helper Bot (@helper_bot)\nXin chào 🙂");
        assertThat(((Number) reply.get("change_version")).longValue()).isEqualTo(sent.get("changeVersion").asLong() + 1);
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_id FROM conversations WHERE id=?", UUID.class, chat)).isEqualTo(reply.get("id"));
        assertThat(jdbcTemplate.queryForObject("SELECT last_read_seq FROM conversation_members WHERE conversation_id=? AND user_id=?", Long.class, chat, alice.id()))
            .isEqualTo(sent.get("seq").asLong()).isLessThan(((Number)reply.get("seq")).longValue());
        sendText(chat, alice, key, "/echo Xin chào 🙂").andExpect(status().isOk());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=?", chat)).isEqualTo(2);
        getAs(bob, "/api/v1/conversations/" + chat + "/messages").andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].senderDisplayName").value("Helper Bot"));
    }
    @Test void ordinaryAndUninstalledTextsDoNotDispatchAndAmbiguityProducesOneGuidance() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member");
        UUID chat = createGroup(owner, "Bots", member);
        sendText(chat, member, "/help").andExpect(status().isCreated());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=? AND reply_to_id IS NOT NULL", chat)).isZero();
        putAs(owner, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        putAs(owner, botsPath(chat) + "/dice_bot").andExpect(status().isOk());
        sendText(chat, member, "hello /help").andExpect(status().isCreated());
        var source = json(sendText(chat, member, "/help").andExpect(status().isCreated()));
        assertThat(countRows("SELECT count(*) FROM messages WHERE reply_to_id=?", UUID.fromString(source.get("id").asText()))).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT content FROM messages WHERE reply_to_id=?", String.class, UUID.fromString(source.get("id").asText())))
            .contains("/help@helper_bot", "/help@dice_bot");
    }
    @Test void peerSuppressedCommandDoesNotCreateReplyOrLeakInbox() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob);
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id,blocked_id) VALUES (?,?)", bob.id(), alice.id());
        sendText(chat, alice, "/echo hidden").andExpect(status().isCreated());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=? AND reply_to_id IS NOT NULL", chat)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_id FROM conversations WHERE id=?", UUID.class, chat)).isNull();
    }
    @Test void peerBlockDoesNotChangeOutwardBotStateOrManagementResponses() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob);
        String path = botsPath(chat), helper = path + "/helper_bot";
        var initial = json(getAs(alice, path).andExpect(status().isOk()));
        var initialPut = json(putAs(alice, helper).andExpect(status().isOk()));
        var initialDelete = json(deleteAs(alice, helper).andExpect(status().isOk()));
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id,blocked_id) VALUES (?,?)", bob.id(), alice.id());
        assertThat(json(getAs(alice, path).andExpect(status().isOk()))).isEqualTo(initial);
        assertThat(json(putAs(alice, helper).andExpect(status().isOk()))).isEqualTo(initialPut);
        assertThat(json(deleteAs(alice, helper).andExpect(status().isOk()))).isEqualTo(initialDelete);
        putAs(alice, helper).andExpect(status().isOk());
        sendText(chat, alice, "/echo hidden").andExpect(status().isCreated());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=? AND reply_to_id IS NOT NULL", chat)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_id FROM conversations WHERE id=?", UUID.class, chat)).isNull();
        getAs(bob, path).andExpect(status().isOk()).andExpect(jsonPath("$.unavailableReason").value("BLOCKED"));
        deleteAs(bob, helper).andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("BLOCKED"));
    }
    @Test void directCreationRejectsEveryBuiltinBotAsAHumanTarget() throws Exception {
        Actor owner = newUser("Owner");
        for (var bot : BotCatalog.all()) {
            postAs(owner, "/api/v1/conversations/direct", Map.of("userId", bot.id().toString()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
        }
        assertThat(countRows("SELECT count(*) FROM conversation_members")).isZero();
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();
    }
    @Test void groupCreationAndMemberAddRejectEveryBuiltinBotAsAHumanTarget() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member");
        UUID chat = createGroup(owner, "Human group", member);
        for (var bot : BotCatalog.all()) {
            postAs(owner, "/api/v1/conversations/group", Map.of("title", "Invalid group",
                    "memberIds", List.of(bot.id().toString(), member.id().toString())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
            postAs(owner, "/api/v1/conversations/" + chat + "/members", Map.of("userIds", List.of(bot.id().toString())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
            assertThat(countRows("SELECT count(*) FROM conversation_members WHERE user_id=?", bot.id())).isZero();
        }
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id=?", chat)).isEqualTo(3);
        assertThat(countRows("SELECT count(*) FROM conversations")).isEqualTo(1);
    }
    @Test void databaseAlsoRejectsBuiltinBotRosterRows() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member");
        UUID chat = createGroup(owner, "Guarded roster", member);
        for (var bot : BotCatalog.all()) {
            assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO conversation_members (conversation_id,user_id,role) VALUES (?,?,'MEMBER')", chat, bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("conversation_members_no_builtin_bots");
            assertThat(countRows("SELECT count(*) FROM conversation_members WHERE user_id=?", bot.id())).isZero();
        }
    }
    @Test void suspendedHumanTargetsKeepTheirExistingRelationshipPolicy() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member");
        jdbcTemplate.update("UPDATE users SET suspended_at=now(),suspended_reason='Test suspension' WHERE id=?", member.id());
        UUID direct = openDirect(owner, member);
        UUID group = createGroup(owner, "Human suspension policy", member);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id=?", direct)).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id=?", group)).isEqualTo(3);
    }
}
