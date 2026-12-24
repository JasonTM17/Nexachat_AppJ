package com.nexachat.friend;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class FriendFlowIT extends FeatureItSupport {
    private static final String OVERVIEW = "/api/v1/friends/overview";

    @Test
    public void onlyRecipientCanAcceptAndOnlySenderCanCancel() throws Exception {
        Actor sender = newUser("Sender");
        Actor recipient = newUser("Recipient");
        Actor unrelated = newUser("Other");
        mockMvc.perform(get(OVERVIEW)).andExpect(status().isUnauthorized());
        act(sender, sender, "request").andExpect(status().isBadRequest());
        act(sender, recipient, "request").andExpect(status().isNoContent());
        act(sender, recipient, "request").andExpect(status().isNoContent());
        act(recipient, sender, "request").andExpect(status().isConflict());
        act(sender, recipient, "accept").andExpect(status().isNotFound());
        act(sender, recipient, "decline").andExpect(status().isNotFound());
        act(recipient, sender, "cancel").andExpect(status().isNotFound());
        act(unrelated, sender, "accept").andExpect(status().isNotFound());
        assertThat(countRows("SELECT count(*) FROM contacts")).isZero();
        assertOnly(overview(sender), "outgoing", recipient);
        assertOnly(overview(recipient), "incoming", sender);
        // Pending outgoing and incoming request peers are excluded from suggestions.
        assertOnly(overview(sender), "suggestions", unrelated);
        assertOnly(overview(recipient), "suggestions", unrelated);
        assertThat(overview(unrelated).path("incoming").isEmpty()).isTrue();
        JsonNode inbox = activity(recipient);
        assertThat(inbox.path("unreadCount").asInt()).isOne();
        assertThat(inbox.at("/items/0/kind").asText()).isEqualTo("FRIEND_REQUEST");
        assertThat(inbox.at("/items/0/actorId").asText()).isEqualTo(sender.id().toString());

        act(recipient, sender, "accept").andExpect(status().isNoContent());
        // Retry after commit: mutual contacts already exist, so accept is an
        // idempotent 204 and must not post a second FRIEND_ACCEPTED notification.
        act(recipient, sender, "accept").andExpect(status().isNoContent());
        act(sender, recipient, "accept").andExpect(status().isNoContent());
        act(sender, recipient, "request").andExpect(status().isConflict());
        assertThat(countRows("SELECT count(*) FROM contacts")).isEqualTo(2);
        assertOnly(overview(sender), "friends", recipient);
        assertOnly(overview(recipient), "friends", sender);
        assertThat(overview(sender).path("outgoing").isEmpty()).isTrue();
        assertThat(overview(sender).path("suggestions").toString()).doesNotContain(recipient.id().toString());
        assertThat(activity(recipient).path("unreadCount").asInt()).isZero();
        assertThat(activity(sender).at("/items/0/kind").asText()).isEqualTo("FRIEND_ACCEPTED");
        assertThat(activity(sender).path("items").size()).isOne();
        assertThat(countRows("SELECT count(*) FROM activity_notifications WHERE kind = 'FRIEND_ACCEPTED'"))
                .isOne();
        assertThat(activity(sender).path("unreadCount").asInt()).isOne();
        assertThat(openDirect(sender, recipient)).isNotNull();
    }

    @Test
    public void suggestionsListEveryEligibleAccountAndDismissForViewerOnly() throws Exception {
        Actor viewer = newUser("Viewer");
        Actor hidden = newUser("Hidden Peer");
        Actor staff = newUser("Staff Account");
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", staff.id());
        JsonNode first = overview(viewer);
        assertOnly(first, "suggestions", hidden);
        // Staff accounts are not part of the social directory.
        assertThat(first.path("suggestions").toString()).doesNotContain(staff.id().toString());
        assertThat(first.toString()).doesNotContain("phone", "email", "lastSeen", "presence", "aliasName");
        act(viewer, hidden, "hide").andExpect(status().isNoContent());
        assertThat(overview(viewer).path("suggestions").isEmpty()).isTrue();
        assertOnly(overview(hidden), "suggestions", viewer);
        // More peers than the old 32+32 UUID window and 12-row cap could ever return.
        Actor[] peers = new Actor[80];
        for (int i = 0; i < peers.length; ++i) peers[i] = newUser("Peer %02d".formatted(i));
        // One-way contact for the peer that sorts last alphabetically must still rank first.
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?)",
                viewer.id(), peers[79].id());
        JsonNode items = overview(viewer).path("suggestions");
        assertThat(items.size()).isEqualTo(80);
        assertThat(items).isEqualTo(overview(viewer).path("suggestions"));
        List<String> ids = new ArrayList<>();
        for (JsonNode item : items) {
            assertThat(item.size()).isEqualTo(3);
            assertThat(item.has("userId") && item.has("displayName") && item.has("avatarUrl")).isTrue();
            ids.add(item.get("userId").asText());
        }
        List<String> expectedIds = new ArrayList<>();
        expectedIds.add(peers[79].id().toString());
        for (int i = 0; i < 79; ++i) expectedIds.add(peers[i].id().toString());
        assertThat(ids).containsExactlyElementsOf(expectedIds);
        assertThat(ids).doesNotContain(hidden.id().toString(), viewer.id().toString());
        assertThat(items.toString()).doesNotContain("phone", "email", "lastSeen", "presence", "aliasName");
        // Dismissal is viewer-scoped: the hidden peer still sees the viewer.
        assertThat(overview(hidden).path("suggestions").toString()).contains(viewer.id().toString());
    }

    @Test
    public void blocksAndInactiveAccountsAreExcludedInBothDirections() throws Exception {
        Actor a = newUser("A");
        Actor b = newUser("B");
        Actor deleted = newUser("Deleted");
        Actor suspended = newUser("Suspended");
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", deleted.id());
        jdbcTemplate.update("UPDATE users SET suspended_at = now() WHERE id = ?", suspended.id());
        // Deleted and suspended accounts never appear in suggestions.
        assertOnly(overview(a), "suggestions", b);
        act(a, deleted, "request").andExpect(status().isNotFound());
        act(a, suspended, "request").andExpect(status().isNotFound());
        act(a, b, "request").andExpect(status().isNoContent());
        postAs(b, "/api/v1/users/" + a.id() + "/block", null).andExpect(status().is2xxSuccessful());
        for (Actor viewer : List.of(a, b)) {
            JsonNode page = overview(viewer);
            for (String key : List.of("suggestions", "incoming", "outgoing", "friends")) {
                assertThat(page.get(key).isEmpty()).isTrue();
            }
        }
        act(b, a, "accept").andExpect(status().isNotFound());
        act(a, b, "request").andExpect(status().isNotFound());
        act(b, a, "request").andExpect(status().isNotFound());
        deleteAs(b, "/api/v1/users/" + a.id() + "/block").andExpect(status().is2xxSuccessful());
        act(b, a, "accept").andExpect(status().isNotFound());
        assertThat(activity(b).path("items").isEmpty()).isTrue();
    }

    @Test
    public void declineAndCancellationClearNotificationsAndEnforceCooldown() throws Exception {
        Actor sender = newUser("A");
        Actor recipient = newUser("B");
        act(sender, recipient, "request").andExpect(status().isNoContent());
        act(recipient, sender, "decline").andExpect(status().isNoContent());
        // Replaying a decline whose row is already closed is a no-op 204.
        act(recipient, sender, "decline").andExpect(status().isNoContent());
        MvcResult cooldown = act(sender, recipient, "request")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").isNumber())
                .andReturn();
        assertThat(json(cooldown).at("/error/details/retryAfterSeconds").asLong())
                .isBetween(1L, 86_400L);
        assertThat(activity(recipient).path("items").isEmpty()).isTrue();
        assertThat(overview(sender).path("suggestions").isEmpty()).isTrue();
        assertThat(overview(recipient).path("suggestions").isEmpty()).isTrue();
        jdbcTemplate.update("UPDATE friend_requests SET closed_at = now() - interval '25 hours'");
        assertOnly(overview(sender), "suggestions", recipient);
        assertOnly(overview(recipient), "suggestions", sender);
        act(recipient, sender, "request").andExpect(status().isNoContent());
        act(recipient, sender, "cancel").andExpect(status().isNoContent());
        act(recipient, sender, "cancel").andExpect(status().isNoContent());
        act(recipient, sender, "request").andExpect(status().isTooManyRequests());
        assertThat(activity(sender).path("items").isEmpty()).isTrue();
        assertThat(countRows("SELECT count(*) FROM contacts")).isZero();
    }

    @Test
    public void acceptancePreservesAliasesAndLegacyMutualContactsConverge() throws Exception {
        Actor a = newUser("A");
        Actor b = newUser("B");
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id, alias_name) VALUES (?, ?, 'Private')",
                a.id(), b.id());
        act(a, b, "request").andExpect(status().isNoContent());
        act(b, a, "accept").andExpect(status().isNoContent());
        assertThat(countRows("SELECT count(*) FROM contacts WHERE alias_name = 'Private'")).isOne();
        assertThat(overview(b).toString()).doesNotContain("Private");
        Actor c = newUser("C");
        act(a, c, "request").andExpect(status().isNoContent());
        postAs(a, "/api/v1/contacts", Map.of("userId", c.id())).andExpect(status().isCreated());
        postAs(c, "/api/v1/contacts", Map.of("userId", a.id())).andExpect(status().isCreated());
        assertOnly(overview(c), "friends", a);
        assertThat(activity(c).path("items").toString()).doesNotContain("FRIEND_REQUEST");
        // Already mutual contacts: accepting again is an idempotent 204.
        act(c, a, "accept").andExpect(status().isNoContent());
    }

    @Test
    public void dailyRequestQuotaReturnsRetryAfterSecondsInBodyAndHeader() throws Exception {
        Actor sender = newUser("Quota sender");
        Actor target = newUser("Quota target");
        for (int i = 0; i < 20; i++) {
            Actor recipient = newUser("Quota peer " + i);
            jdbcTemplate.update("INSERT INTO friend_requests (sender_id, recipient_id) VALUES (?, ?)",
                    sender.id(), recipient.id());
        }

        MvcResult result = act(sender, target, "request")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").isNumber())
                .andReturn();
        long retryAfter = json(result).at("/error/details/retryAfterSeconds").asLong();
        assertThat(retryAfter).isBetween(1L, 86_400L);
        assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After"))).isEqualTo(retryAfter);
        assertThat(countRows("SELECT count(*) FROM friend_requests WHERE sender_id = ? AND recipient_id = ?",
                sender.id(), target.id())).isZero();
    }

    @Test
    public void crossedSendsCannotCreateDuplicateInvitationsOrImplicitConsent() throws Exception {
        Actor a = newUser("A");
        Actor b = newUser("B");
        CountDownLatch ready = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> sendTogether(a, b, ready));
            var second = pool.submit(() -> sendTogether(b, a, ready));
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(204, 409);
        }
        assertThat(countRows("SELECT count(*) FROM friend_requests WHERE closed_at IS NULL")).isOne();
        assertThat(countRows("SELECT count(*) FROM activity_notifications WHERE kind = 'FRIEND_REQUEST'")).isOne();
        assertThat(countRows("SELECT count(*) FROM contacts")).isZero();
    }

    private int sendTogether(Actor sender, Actor recipient, CountDownLatch ready) throws Exception {
        ready.countDown();
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        return act(sender, recipient, "request").andReturn().getResponse().getStatus();
    }

    private ResultActions act(Actor actor, Actor peer, String action) throws Exception {
        return postAs(actor, "/api/v1/friends/" + peer.id() + "/" + action, null);
    }

    private JsonNode overview(Actor actor) throws Exception {
        return json(getAs(actor, OVERVIEW).andExpect(status().isOk()));
    }

    private JsonNode activity(Actor actor) throws Exception {
        return json(getAs(actor, "/api/v1/activity").andExpect(status().isOk()));
    }

    private static void assertOnly(JsonNode page, String section, Actor actor) {
        assertThat(page.get(section).size()).isOne();
        assertThat(page.get(section).get(0).get("userId").asText()).isEqualTo(actor.id().toString());
    }
}
