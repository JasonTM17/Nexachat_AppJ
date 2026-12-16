package com.nexachat.conversation;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GroupInfoIT extends FeatureItSupport {
    @Test
    void descriptionRequiresAdminAndSettingsAndStarsArePersonal() throws Exception {
        Actor owner = newUser("Owner"), other = newUser("Other"), member = newUser("Member");
        UUID group = createGroup(owner, "First group", member, other);
        String path = "/api/v1/conversations/" + group + "/group-info";
        patchAs(member, path, Map.of("description", "not allowed", "savePhotos", "ALWAYS"))
                .andExpect(status().isForbidden());
        getAs(member, path).andExpect(jsonPath("$.savePhotos").value("DEFAULT"));
        patchAs(owner, path, Map.of("description", "  Friends  ", "savePhotos", "ALWAYS"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.description").value("Friends"));
        patchAs(owner, path, Map.of("description", "x".repeat(513))).andExpect(status().isBadRequest());
        patchAs(member, path, Map.of("savePhotos", "NEVER")).andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("Friends"));
        getAs(owner, path).andExpect(jsonPath("$.savePhotos").value("ALWAYS"));
        UUID second = createGroup(owner, "Second group", member, other);
        for (UUID id : new UUID[]{ group, second, group }) {
            String message = json(sendText(id, owner, "Saved message")).get("id").asText();
            putAs(member, "/api/v1/messages/" + message + "/star").andExpect(status().isNoContent());
        }
        getAs(owner, path).andExpect(jsonPath("$.starredCount").value(0));
        getAs(member, path).andExpect(jsonPath("$.starredCount").value(2));
        String stars = "/api/v1/messages/starred?conversationId=" + group + "&limit=1";
        var first = json(getAs(member, stars).andExpect(status().isOk()));
        assertThat(first.path("items").size()).isEqualTo(1);
        assertThat(first.path("nextCursor").asText()).isNotBlank();
        var last = json(getAs(member, stars + "&cursor=" + first.get("nextCursor").asText()));
        assertThat(last.path("items").size()).isEqualTo(1);
        assertThat(last.path("nextCursor").isNull() || last.path("nextCursor").isMissingNode()).isTrue();
        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + member.id())
                .andExpect(status().isNoContent());
        getAs(member, path).andExpect(status().isForbidden());
        getAs(member, stars).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void roomRejectsOverCapacityAndDoesNotDeliverAcrossBlocks() throws Exception {
        Actor host = newUser("Host"), guest = newUser("Guest"), late = newUser("Late");
        Actor a = newUser("A"), b = newUser("B"), c = newUser("C"), d = newUser("D");
        UUID room = createGroup(host, "Room", guest, a, b, c, d, late);
        String prefix = "/api/v1/conversations/" + room;
        String root = prefix + "/group-call/";
        String one = join(host, root), two = join(guest, root);
        for (Actor actor : java.util.List.of(a, b, c, d)) join(actor, root);
        postAs(late, root + "join", Map.of("video", false)).andExpect(status().isConflict());
        getAs(host, prefix + "/group-info").andExpect(jsonPath("$.callParticipants").value(6));
        var payload = Map.of("sessionId", one, "to", two, "payload", "offer");
        postAs(host, root + "signal", payload).andExpect(status().isNoContent());
        jdbcTemplate.update("INSERT INTO user_blocks(blocker_id,blocked_id) VALUES (?,?)", guest.id(), host.id());
        postAs(host, root + "signal", payload).andExpect(status().isNotFound());
        postAs(guest, root + "poll", Map.of("sessionId", two)).andExpect(jsonPath("$.signals").isEmpty())
                .andExpect(jsonPath("$.peers.length()").value(4));
        postAs(guest, root + "leave", Map.of("sessionId", two)).andExpect(status().isNoContent());
        postAs(guest, root + "join", Map.of("video", false)).andExpect(status().isConflict());
        join(late, root);
    }

    private String join(Actor user, String root) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", true))
                .andExpect(status().isOk())).get("sessionId").asText();
    }

    @Test
    void roomSessionsArePrivateScopedAndRevokedOnRemovalOrExpiry() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Guest"), other = newUser("Visitor");
        UUID group = createGroup(owner, "Video", peer, other);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String one = join(owner, root), two = join(peer, root);
        postAs(owner, root + "join", Map.of("video", true)).andExpect(status().isConflict());
        postAs(other, root + "poll", Map.of("sessionId", two)).andExpect(status().isNotFound());
        String third = join(other, "/api/v1/conversations/" + createGroup(owner, "Other group", peer, other)
                + "/group-call/");
        postAs(owner, root + "signal", Map.of("sessionId", one, "to", third, "payload", "{}"))
                .andExpect(status().isNotFound());
        postAs(other, root + "leave", Map.of("sessionId", two)).andExpect(status().isNoContent());
        postAs(owner, root + "signal", Map.of("sessionId", one, "to", two, "payload", "{}"))
                .andExpect(status().isNoContent());
        var poll = json(postAs(peer, root + "poll", Map.of("sessionId", two, "after", 0))
                .andExpect(jsonPath("$.signals[0].from").value(one))
                .andExpect(jsonPath("$.peers[0].displayName").value("Host")));
        long seq = poll.get("signals").get(0).get("seq").asLong();
        postAs(peer, root + "poll", Map.of("sessionId", two, "after", seq))
                .andExpect(jsonPath("$.signals").isEmpty());
        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + peer.id())
                .andExpect(status().isNoContent());
        postAs(peer, root + "poll", Map.of("sessionId", two)).andExpect(status().isForbidden());
        postAs(owner, root + "poll", Map.of("sessionId", one)).andExpect(jsonPath("$.peers").isEmpty());
        jdbcTemplate.update("UPDATE group_call_sessions SET expires_at=now() WHERE id=?", UUID.fromString(one));
        postAs(owner, root + "poll", Map.of("sessionId", one)).andExpect(status().isNotFound());
        assertThat(join(owner, root)).isNotEqualTo(one);
    }
}
