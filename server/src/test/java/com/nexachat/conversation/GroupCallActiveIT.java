package com.nexachat.conversation;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * GET /conversations/{id}/group-call/active: per-viewer live room snapshot
 * ({active, participants, video}) backed by the shared group_call_sessions rows,
 * so every API instance sees join/leave/expiry transitions and the same media
 * bit as group-info.
 */
public class GroupCallActiveIT extends FeatureItSupport {

    private static final String NO_STORE = "no-store, private";

    @Test
    public void activeFollowsJoinLeaveMediaChangesAndLeaseExpiry() throws Exception {
        Actor owner = newUser("Owner"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Active room", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String active = root + "active";
        String info = "/api/v1/conversations/" + group + "/group-info";

        getAs(third, active)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, NO_STORE))
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.participants").value(0))
                .andExpect(jsonPath("$.video").value(false));

        // Audio-only room: active with one participant and no video flag.
        String ownerSession = join(owner, root, false);
        getAs(third, active)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, NO_STORE))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(1))
                .andExpect(jsonPath("$.video").value(false));

        // Mixed audio + video: the visible video session flips video true; the
        // caller's own seated session is included in the count.
        String peerSession = join(peer, root, true);
        getAs(owner, active)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, NO_STORE))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(true));
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(true));

        // Third joins audio: three seats, still a video room because of peer.
        String thirdSession = join(third, root, false);
        getAs(owner, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(3))
                .andExpect(jsonPath("$.video").value(true));
        getAs(owner, info)
                .andExpect(jsonPath("$.callParticipants").value(3))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true));

        // The only video participant leaves: active remains, video flips false.
        leave(peer, root, peerSession);
        getAs(third, active)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(false));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));

        leave(third, root, thirdSession);
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(1))
                .andExpect(jsonPath("$.video").value(false));

        leave(owner, root, ownerSession);
        getAs(owner, active)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, NO_STORE))
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.participants").value(0))
                .andExpect(jsonPath("$.video").value(false));

        // A video-only room stays video while one participant's lease is live, then
        // expires purely from the stored timestamp (no sweep needed).
        String videoOwner = join(owner, root, true);
        String audioPeer = join(peer, root, false);
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(true));

        jdbcTemplate.update(
                "UPDATE group_call_sessions SET expires_at=now()-interval '1 second' WHERE id=?",
                UUID.fromString(audioPeer));
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(1))
                .andExpect(jsonPath("$.video").value(true));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(1))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true));

        jdbcTemplate.update(
                "UPDATE group_call_sessions SET expires_at=now()-interval '1 second' WHERE id=?",
                UUID.fromString(videoOwner));
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.participants").value(0))
                .andExpect(jsonPath("$.video").value(false));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(0))
                .andExpect(jsonPath("$.callActive").value(false))
                .andExpect(jsonPath("$.callVideo").value(false));
    }

    @Test
    public void activeIsMemberScopedAndUniformForUnknownDirectAndOutsider() throws Exception {
        Actor owner = newUser("Owner"), peer = newUser("Peer"), outsider = newUser("Outsider");
        UUID group = createGroup(owner, "Scoped discovery", peer);
        UUID direct = openDirect(owner, peer);
        String active = "/api/v1/conversations/" + group + "/group-call/active";
        String directActive = "/api/v1/conversations/" + direct + "/group-call/active";
        String unknownActive = "/api/v1/conversations/" + UUID.randomUUID() + "/group-call/active";

        mockMvc.perform(get(active))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        getAs(outsider, active)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        getAs(owner, unknownActive)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        // A member of a DIRECT conversation gets the same refusal as the signaling routes.
        getAs(owner, directActive)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        getAs(owner, active).andExpect(status().isOk());

        // Removal revokes discovery together with signaling membership.
        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + peer.id())
                .andExpect(status().isNoContent());
        getAs(peer, active)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
    }

    @Test
    public void blocksAndAccountStateScopeCountsPerViewerForActiveAndGroupInfo() throws Exception {
        Actor host = newUser("Host"), guest = newUser("Guest"), third = newUser("Third");
        UUID group = createGroup(host, "Scoped counts", guest, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String active = root + "active";
        String info = "/api/v1/conversations/" + group + "/group-info";

        join(host, root, false);
        join(guest, root, true);
        join(third, root, false);
        getAs(host, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(3))
                .andExpect(jsonPath("$.video").value(true));

        // host blocks guest: guest's video session disappears from host's view, and
        // host's audio session disappears from guest's view; third still sees both.
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)",
                host.id(), guest.id());
        getAs(host, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(false));
        getAs(host, info)
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));

        getAs(guest, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(true));
        getAs(guest, info)
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true));

        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(3))
                .andExpect(jsonPath("$.video").value(true));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(3))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true));

        // Suspended accounts are hidden from everyone even while their lease row is
        // still unexpired (the session can never renew because auth rejects them).
        jdbcTemplate.update("UPDATE users SET suspended_at=now() WHERE id=?", guest.id());
        getAs(host, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(false));
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(false));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));

        // Soft-deleted accounts are hidden the same way, independent of membership cleanup.
        jdbcTemplate.update("UPDATE users SET suspended_at=NULL, deleted_at=now() WHERE id=?",
                guest.id());
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(false));

        // Expiring the remaining leases ends the visible room for everyone.
        jdbcTemplate.update("UPDATE group_call_sessions SET expires_at=now()-interval '1 second' "
                + "WHERE conversation_id=?", group);
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.participants").value(0))
                .andExpect(jsonPath("$.video").value(false));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(0))
                .andExpect(jsonPath("$.callActive").value(false))
                .andExpect(jsonPath("$.callVideo").value(false));
    }

    @Test
    public void suspendedOwnerIsHiddenFromPeersQueuedSignalsJoinAndRelay() throws Exception {
        Actor host = newUser("Host"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(host, "Suspended room", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String active = root + "active";
        String info = "/api/v1/conversations/" + group + "/group-info";
        String hostSession = join(host, root, false);
        String peerSession = join(peer, root, true);
        String thirdSession = join(third, root, false);

        // peer (still active) queues one signal to host; third queues a live one after it.
        postAs(peer, root + "signal",
                Map.of("sessionId", peerSession, "to", hostSession, "payload", "hidden"))
                .andExpect(status().isNoContent());
        postAs(third, root + "signal",
                Map.of("sessionId", thirdSession, "to", hostSession, "payload", "live"))
                .andExpect(status().isNoContent());

        // Suspend peer: a suspended account's own requests are refused at auth (covered
        // by the auth/admin suites; the IT validity cache can lag a direct DB stamp),
        // so here we verify the still-unexpired row disappears for other participants.
        jdbcTemplate.update("UPDATE users SET suspended_at=now() WHERE id=?", peer.id());

        // poll: peers omits peer; the queued signal from peer is filtered, third's survives.
        var updates = json(postAs(host, root + "poll", Map.of("sessionId", hostSession, "after", 0))
                .andExpect(status().isOk()));
        assertThat(updates.get("peers").size()).isEqualTo(1);
        assertThat(updates.at("/peers/0/sessionId").asText()).isEqualTo(thirdSession);
        assertThat(updates.get("signals").size()).isEqualTo(1);
        assertThat(updates.at("/signals/0/from").asText()).isEqualTo(thirdSession);
        assertThat(updates.at("/signals/0/payload").asText()).isEqualTo("live");
        assertThat(updates.toString()).doesNotContain(peerSession, "hidden");

        // The idempotent-join response builds peers from the same visible set.
        var rejoined = json(postAs(host, root + "join", Map.of("video", false))
                .andExpect(status().isOk()));
        assertThat(rejoined.get("sessionId").asText()).isEqualTo(hostSession);
        assertThat(rejoined.get("peers").size()).isEqualTo(1);
        assertThat(rejoined.at("/peers/0/sessionId").asText()).isEqualTo(thirdSession);

        // Signal relay to the suspended owner's old session is not found (same as blocked
        // or expired) and stores nothing.
        postAs(host, root + "signal",
                Map.of("sessionId", hostSession, "to", peerSession, "payload", "late"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("CALL_NOT_FOUND"));

        // Active/group-info agree with peers: host + third remain, both audio.
        getAs(third, active)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(false));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));

        // Suspended owner's row still occupies a seat until its 25-second lease expires.
        assertThat(countRows("SELECT count(*) FROM group_call_sessions WHERE id=? AND expires_at>now()",
                UUID.fromString(peerSession))).isOne();
    }

    private String join(Actor user, String root, boolean video) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", video))
                .andExpect(status().isOk())).get("sessionId").asText();
    }

    private void leave(Actor user, String root, String session) throws Exception {
        postAs(user, root + "leave", Map.of("sessionId", session))
                .andExpect(status().isNoContent());
    }
}
