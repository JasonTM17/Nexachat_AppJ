package com.nexachat.presence;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.presence.support.PresenceSessionState;
public class OnlineFriendsIT extends FeatureItSupport {
    private static final String ACTIVE = "/api/v1/friends/active";
    @Autowired public PresenceSessionState sessions;

    private JsonNode active(Actor user) throws Exception {
        return json(getAs(user, ACTIVE).andExpect(status().isOk()));
    }

    private void assertNoVisibleFriends(Actor user) throws Exception {
        var snapshot = active(user);
        for (var key : java.util.List.of("online", "offline")) {
            assertThat(snapshot.path(key).isArray()).as(key).isTrue();
            assertThat(snapshot.get(key).isEmpty()).as(key).isTrue();
        }
    }

    @Test
    public void onlyVisibleMutualFriendsAppear() throws Exception {
        Actor viewer = newUser("Viewer");
        Actor friend = newUser("Friend");
        Actor other = newUser("Other");
        mockMvc.perform(get(ACTIVE)).andExpect(status().isUnauthorized());
        sessions.setOnline(friend.id(), true);
        sessions.setOnline(viewer.id(), true);
        try {
            postAs(friend, "/api/v1/friends/" + viewer.id() + "/request", null)
                    .andExpect(status().isNoContent());
            assertThat(active(viewer).get("incomingCount").asInt()).isOne();
            assertNoVisibleFriends(viewer);
            postAs(viewer, "/api/v1/friends/" + friend.id() + "/accept", null)
                    .andExpect(status().isNoContent());
            var snapshot = active(viewer);
            assertThat(snapshot.get("incomingCount").asInt()).isZero();
            assertThat(snapshot.at("/online/0/userId").asText()).isEqualTo(friend.id().toString());
            assertThat(snapshot.get("offline").isEmpty()).isTrue();
            assertThat(snapshot.toString()).doesNotContain("lastSeen", "email", "phone", "alias");
            assertNoVisibleFriends(other);
            sessions.setOnline(friend.id(), false);
            snapshot = active(viewer);
            assertThat(snapshot.get("online").isEmpty()).isTrue();
            assertThat(snapshot.get("offline").size()).isOne();
            assertThat(snapshot.at("/offline/0/userId").asText()).isEqualTo(friend.id().toString());
            assertThat(snapshot.toString()).doesNotContain("lastSeen", "email", "phone", "alias");
            jdbcTemplate.update("UPDATE users SET show_presence = false WHERE id = ?", friend.id());
            assertNoVisibleFriends(viewer);
            sessions.setOnline(friend.id(), true);
            assertNoVisibleFriends(viewer);
            jdbcTemplate.update("UPDATE users SET show_presence = true, suspended_at = now() WHERE id = ?", friend.id());
            assertNoVisibleFriends(viewer);
            sessions.setOnline(friend.id(), false);
            jdbcTemplate.update("UPDATE users SET suspended_at = null WHERE id = ?", friend.id());
            postAs(friend, "/api/v1/users/" + viewer.id() + "/block", null)
                    .andExpect(status().is2xxSuccessful());
            assertNoVisibleFriends(viewer);
            assertNoVisibleFriends(friend);
        } finally {
            sessions.setOnline(viewer.id(), false);
            sessions.setOnline(friend.id(), false);
        }
    }
}
