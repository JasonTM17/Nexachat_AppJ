package com.nexachat.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.testutil.TestWaits;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MvcResult;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.conversation.event.GroupCallStateEvent;
/**
 * Server-side group-call stability regressions: a lease that vanishes between
 * the idempotent-join lookup and renewal must yield a fresh seat (not a dead
 * session id), leave must serialize room seat transitions with join on the
 * conversation row, and removing a seated member must publish the room state
 * change after the membership cascade commits.
 */
@RecordApplicationEvents
public class GroupCallStabilityIT extends FeatureItSupport {

    @Autowired
    private DataSource dataSource;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ApplicationEvents events;

    @Test
    public void idempotentJoinAcquiresFreshSeatWhenExistingSessionDisappears() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Rejoin room", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String oldSession = join(owner, root, true);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            int blocker;
            try (PreparedStatement select = lock.prepareStatement(
                    "SELECT pg_backend_pid() FROM group_call_sessions WHERE id=? FOR UPDATE")) {
                select.setObject(1, UUID.fromString(oldSession));
                try (ResultSet row = select.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    blocker = row.getInt(1);
                }
            }
            // Simulate a concurrent leave/cleanup that has deleted the row but not
            // yet committed: activeSession still sees it, the renewal blocks on the
            // row lock and then affects zero rows once the delete commits.
            try (PreparedStatement delete = lock.prepareStatement(
                    "DELETE FROM group_call_sessions WHERE id=?")) {
                delete.setObject(1, UUID.fromString(oldSession));
                assertThat(delete.executeUpdate()).isOne();
            }
            Future<MvcResult> join = pool.submit(() -> postAs(owner, root + "join", Map.of("video", false))
                    .andReturn());
            TestWaits.until("join waits on the disappearing session row",
                    () -> join.isDone() || blockedBy(blocker) > 0);
            assertThat(blockedBy(blocker)).as("join attempts to renew the existing lease first").isPositive();

            lock.commit();
            MvcResult result = join.get(15, TimeUnit.SECONDS);
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            JsonNode body = json(result);
            String freshSession = body.get("sessionId").asText();
            assertThat(freshSession).isNotEqualTo(oldSession);
            assertThat(countRows("SELECT count(*) FROM group_call_sessions WHERE user_id=?", owner.id()))
                    .isOne();
            assertThat(countRows("SELECT count(*) FROM group_call_sessions WHERE id=?",
                    UUID.fromString(freshSession))).isOne();
            postAs(owner, root + "poll", Map.of("sessionId", freshSession, "after", 0))
                    .andExpect(status().isOk());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void leaveSerializesOnTheConversationSeatTransitionLock() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Locked room", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String session = join(owner, root, false);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            int blocker;
            try (PreparedStatement select = lock.prepareStatement(
                    "SELECT pg_backend_pid() FROM conversations WHERE id=? FOR UPDATE")) {
                select.setObject(1, group);
                try (ResultSet row = select.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    blocker = row.getInt(1);
                }
            }
            Future<Integer> leave = pool.submit(() -> postAs(owner, root + "leave",
                    Map.of("sessionId", session)).andReturn().getResponse().getStatus());
            TestWaits.until("leave either finishes without locking or waits on the conversation row",
                    () -> leave.isDone() || blockedBy(blocker) > 0);
            assertThat(blockedBy(blocker))
                    .as("leave must wait for the conversation seat-transition lock")
                    .isPositive();

            lock.commit();
            assertThat(leave.get(15, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(countRows("SELECT count(*) FROM group_call_sessions WHERE id=?",
                    UUID.fromString(session))).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void removingTheLastSeatedMemberPublishesEndedRoomState() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Removal room", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        join(peer, root, false);

        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + peer.id())
                .andExpect(status().isNoContent());

        assertThat(countRows("SELECT count(*) FROM group_call_sessions WHERE conversation_id=? AND user_id=?",
                group, peer.id())).isZero();
        List<GroupCallStateEvent> ended = events.stream(GroupCallStateEvent.class)
                .filter(event -> event.conversationId().equals(group)
                        && peer.id().equals(event.actorUserId())
                        && !event.started() && event.ended())
                .toList();
        assertThat(ended).hasSize(1);
        GroupCallStateEvent event = ended.get(0);
        assertThat(event.groupTitle()).isEqualTo("Removal room");
        assertThat(event.actorDisplayName()).isEqualTo("Peer");
        assertThat(event.video()).isFalse();
        getAs(owner, root + "active")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.participants").value(0));
    }

    @Test
    public void removingASeatedMemberWhileOthersRemainPublishesUpdatedRoomState() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Shared room", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        join(owner, root, true);
        join(peer, root, false);
        long before = events.stream(GroupCallStateEvent.class)
                .filter(event -> event.conversationId().equals(group)
                        && peer.id().equals(event.actorUserId()) && !event.started())
                .count();

        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + peer.id())
                .andExpect(status().isNoContent());

        List<GroupCallStateEvent> peerUpdates = events.stream(GroupCallStateEvent.class)
                .filter(event -> event.conversationId().equals(group)
                        && peer.id().equals(event.actorUserId()) && !event.started())
                .toList();
        assertThat(peerUpdates).hasSize((int) before + 1);
        GroupCallStateEvent removal = peerUpdates.get(peerUpdates.size() - 1);
        assertThat(removal.ended()).isFalse();
        assertThat(removal.video()).isTrue();
        getAs(owner, root + "active")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(1))
                .andExpect(jsonPath("$.video").value(true));
    }

    @Test
    public void removingAMemberWithoutALiveSeatPublishesNoCallStateEvent() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Idle room", peer, third);

        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + peer.id())
                .andExpect(status().isNoContent());

        assertThat(events.stream(GroupCallStateEvent.class)
                .filter(event -> event.conversationId().equals(group))
                .count()).isZero();
    }

    private String join(Actor user, String root, boolean video) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", video))
                .andExpect(status().isOk())).get("sessionId").asText();
    }

    private int blockedBy(int blockerPid) {
        Integer waiting = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database()
                  AND wait_event_type = 'Lock'
                  AND ? = ANY(pg_blocking_pids(pid))
                """, Integer.class, blockerPid);
        return waiting == null ? 0 : waiting;
    }
}
