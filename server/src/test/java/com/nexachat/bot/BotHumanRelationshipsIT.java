package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.contact.service.ContactService;
import com.nexachat.conversation.service.ConversationService;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.AddMemberRequest;
import com.nexachat.conversation.dto.CreateGroupRequest;
import com.nexachat.conversation.dto.OpenDirectRequest;
import com.nexachat.invite.service.InviteService;
import com.nexachat.invite.dto.CreateInviteLinkRequest;
import com.nexachat.invite.dto.InviteLinkResponse;
import com.nexachat.invite.dto.JoinResponse;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.user.service.UserBlockService;
import com.nexachat.user.service.UserService;
import com.nexachat.user.service.UserSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL boundary evidence for human relationship, profile, roster,
 * invite and send writers: dynamic BOT identities are rejected through the
 * current authoritative account_kind while built-in bot replies/history and
 * suspended-HUMAN relationship policy stay supported.
 */
class BotHumanRelationshipsIT extends BotTestSupport {

    @Autowired
    private UserService userService;
    @Autowired
    private UserSettingsService userSettingsService;
    @Autowired
    private ContactService contactService;
    @Autowired
    private UserBlockService userBlockService;
    @Autowired
    private ConversationService conversationService;
    @Autowired
    private GroupService groupService;
    @Autowired
    private InviteService inviteService;
    @Autowired
    private MessageService messageService;

    // ------------------------------------------------- profile/contact/block

    @Test
    void botProfileContactBlockSettingsAndSearchBoundariesStayHumanOnly() throws Exception {
        Actor owner = newUser("Owner");
        Actor other = newUser("Other Human");
        Actor guardHuman = newUser("Guard Human");
        Actor suspended = newUser("Suspended Human");
        UUID botId = createExternalBot(owner, "profileguardbot", "Guard Bot");
        jdbcTemplate.update("""
                UPDATE users SET suspended_at = now(), suspended_reason = 'Policy check',
                    email = 'suspended@example.com', email_verified_at = now()
                WHERE id = ?
                """, suspended.id());

        assertThat(failure(() -> userService.getById(botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userService.updateDisplayName(botId, "Hijacked")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userService.removePhone(botId, null)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userService.linkPhone(botId, "+84912345678", null)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userSettingsService.updateSettings(botId, true, true, true)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("""
                SELECT count(*) FROM users WHERE id = ? AND display_name = 'Guard Bot'
                    AND phone IS NULL AND show_seen = FALSE AND ai_summary_consent = FALSE
                """, botId)).isEqualTo(1);

        // Human search never lists BOT display names and a BOT caller cannot search.
        var search = json(getAs(owner, "/api/v1/users/search?q=Guard").andExpect(status().isOk()));
        assertThat(search.findValuesAsText("id"))
                .contains(guardHuman.id().toString())
                .doesNotContain(botId.toString());
        assertThat(failure(() -> userService.search(botId, null, null, "Guard")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);

        // Contacts: BOT owner and BOT target are rejected before any row persists.
        assertThat(failure(() -> contactService.addByPhone(botId, "+84912345678")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> contactService.addByEmail(botId, "bot@example.com")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> contactService.updateAlias(botId, other.id(), "Alias")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> contactService.delete(botId, other.id())).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> contactService.updateAlias(owner.id(), botId, "Alias")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> contactService.delete(owner.id(), botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM contacts")).isZero();

        // Suspended HUMAN contacts remain valid relationships.
        assertThat(contactService.addByEmail(owner.id(), "suspended@example.com").contactUserId())
                .isEqualTo(suspended.id());
        assertThat(countRows("SELECT count(*) FROM contacts WHERE owner_id = ? AND contact_user_id = ?",
                owner.id(), suspended.id())).isEqualTo(1);
        contactService.delete(owner.id(), suspended.id());
        assertThat(countRows("SELECT count(*) FROM contacts")).isZero();

        // Blocks: BOT on either side is rejected; suspended HUMAN block/unblock works.
        assertThat(failure(() -> userBlockService.block(owner.id(), botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userBlockService.block(botId, owner.id())).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userBlockService.unblock(owner.id(), botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> userBlockService.unblock(botId, owner.id())).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM user_blocks")).isZero();
        userBlockService.block(owner.id(), suspended.id());
        assertThat(countRows("SELECT count(*) FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?",
                owner.id(), suspended.id())).isEqualTo(1);
        userBlockService.unblock(owner.id(), suspended.id());
        assertThat(countRows("SELECT count(*) FROM user_blocks")).isZero();

        // Suspended HUMAN settings mutations still persist.
        jdbcTemplate.update("UPDATE users SET show_seen = FALSE WHERE id = ?", suspended.id());
        assertThat(userSettingsService.updateSettings(suspended.id(), null, true, null).showSeen())
                .isTrue();
        assertThat(countRows("SELECT count(*) FROM users WHERE id = ? AND show_seen = TRUE",
                suspended.id())).isEqualTo(1);
    }

    // ------------------------------------------------------ direct/group/invite

    @Test
    void botDirectAndGroupRelationshipWritersRejectBotsAndKeepSuspendedHumans() throws Exception {
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        Actor suspended = newUser("Suspended Human");
        Actor candidate = newUser("Candidate Human");
        UUID botId = createExternalBot(alice, "groupguardbot", "Group Guard Bot");

        postAs(alice, "/api/v1/conversations/direct", Map.of("userId", botId.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();

        // A suspended HUMAN can still be the peer of a direct conversation.
        var direct = conversationService.openDirect(alice.id(),
                new OpenDirectRequest(null, suspended.id()));
        assertThat(direct.created()).isTrue();
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ?",
                direct.body().id())).isEqualTo(2);

        assertThat(failure(() -> groupService.createGroup(alice.id(),
                new CreateGroupRequest("Bot Group", List.of(botId, bob.id())))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.createGroup(botId,
                new CreateGroupRequest("Bot Group", List.of(bob.id())))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);

        UUID chat = createGroup(alice, "Human Group", bob);
        assertThat(failure(() -> groupService.addMembers(alice.id(), chat,
                new AddMemberRequest(List.of(botId)))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.addMembers(botId, chat,
                new AddMemberRequest(List.of(bob.id())))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.addMemberFromInvite(botId, chat, null)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.addMemberFromInvite(candidate.id(), chat, botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.removeMember(alice.id(), chat, botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.removeMember(botId, chat, bob.id())).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(failure(() -> groupService.leave(botId, chat)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ?", chat))
                .isEqualTo(3);
        assertThat(countRows("SELECT count(*) FROM conversations WHERE title = 'Bot Group'")).isZero();

        // Suspended HUMAN members remain supported in group rosters.
        UUID suspendedGroup = createGroup(alice, "Suspended Group", suspended);
        assertThat(countRows("""
                SELECT count(*) FROM conversation_members WHERE conversation_id = ? AND user_id = ?
                """, suspendedGroup, suspended.id())).isEqualTo(1);
    }

    @Test
    void botInviteJoinAndApprovalWritersRejectBotsWhileSuspendedHumansCanJoin() throws Exception {
        Actor admin = newUser("Admin");
        Actor member = newUser("Member");
        Actor suspended = newUser("Suspended Joiner");
        UUID botId = createExternalBot(admin, "inviteguardbot", "Invite Guard Bot");
        UUID chat = createGroup(admin, "Invite Group", member);

        InviteLinkResponse openLink = inviteService.createOrRotateInviteLink(admin.id(), chat, null);
        assertThat(failure(() -> inviteService.join(botId, openLink.token(), "127.0.0.1")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                chat, botId)).isZero();
        assertThat(countRows("SELECT count(*) FROM group_join_requests WHERE user_id = ?", botId)).isZero();

        JoinResponse suspendedJoin = inviteService.join(suspended.id(), openLink.token(), "127.0.0.1");
        assertThat(suspendedJoin.status()).isEqualTo("JOINED");
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                chat, suspended.id())).isEqualTo(1);

        InviteLinkResponse approvalLink = inviteService.createOrRotateInviteLink(admin.id(), chat,
                new CreateInviteLinkRequest(null, 10, true));
        UUID pendingRequestId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_join_requests (id, conversation_id, invite_link_id, user_id, status)
                VALUES (?, ?, ?, ?, 'PENDING')
                """, pendingRequestId, chat, approvalLink.id(), botId);
        assertThat(failure(() -> inviteService.approveJoinRequest(admin.id(), chat, pendingRequestId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM group_join_requests WHERE id = ? AND status = 'PENDING'",
                pendingRequestId)).isEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                chat, botId)).isZero();
    }

    // ----------------------------------------------------------- message send

    @Test
    void botSendIsRejectedWhileBuiltinRepliesHistoryAndSuspendedSendPolicyStayIntact() throws Exception {
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        UUID botId = createExternalBot(alice, "sendguardbot", "Send Guard Bot");
        UUID chat = openDirect(alice, bob);
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());

        var sent = json(sendText(chat, alice, "/echo hello").andExpect(status().isCreated()));
        UUID sourceId = UUID.fromString(sent.get("id").asText());
        UUID helperId = BotCatalog.all().getFirst().id();
        assertThat(countRows("SELECT count(*) FROM messages WHERE reply_to_id = ? AND sender_id = ?",
                sourceId, helperId)).isEqualTo(1);

        // History sender hydration keeps the BOT sender identity.
        getAs(bob, "/api/v1/conversations/" + chat + "/messages")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].senderId").value(helperId.toString()))
                .andExpect(jsonPath("$.items[0].senderDisplayName").value("Helper Bot"));

        // Dynamic and built-in BOT caller identities cannot use the public send path.
        assertThat(failure(() -> messageService.send(botId, chat,
                new SendMessageRequest(UUID.randomUUID(), "TEXT", "spoof", null, List.of()))).getCode())
                .isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
        assertThat(failure(() -> messageService.send(helperId, chat,
                new SendMessageRequest(UUID.randomUUID(), "TEXT", "spoof", null, List.of()))).getCode())
                .isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ?", chat)).isEqualTo(2);

        // Suspended HUMAN send policy remains the account-level refusal.
        Actor suspended = newUser("Suspended Sender");
        UUID suspendedChat = openDirect(alice, suspended);
        jdbcTemplate.update("""
                UPDATE users SET suspended_at = now(), suspended_reason = 'Policy check' WHERE id = ?
                """, suspended.id());
        assertThat(failure(() -> messageService.send(suspended.id(), suspendedChat,
                new SendMessageRequest(UUID.randomUUID(), "TEXT", "blocked", null, List.of()))).getCode())
                .isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ?", suspendedChat))
                .isZero();
    }

    // --------------------------------------------------------------- helpers

    private UUID createExternalBot(Actor owner, String username, String displayName) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, display_name, show_presence, show_seen,
                                   suspended_at, suspended_reason, account_kind)
                VALUES (?, ?, FALSE, FALSE, now(), 'Bot identity', 'BOT')
                """, id, displayName);
        jdbcTemplate.update("""
                INSERT INTO bots (id, owner_id, kind, username, description, enabled)
                VALUES (?, ?, 'EXTERNAL', ?, 'Relationship test bot', TRUE)
                """, id, owner.id(), username);
        jdbcTemplate.update("INSERT INTO bot_dispatch_config (bot_id, mode) VALUES (?, 'POLLING')", id);
        return id;
    }

    private static ApiException failure(Runnable action) {
        ApiException exception = catchThrowableOfType(ApiException.class, action::run);
        assertThat(exception).isNotNull();
        return exception;
    }
}
