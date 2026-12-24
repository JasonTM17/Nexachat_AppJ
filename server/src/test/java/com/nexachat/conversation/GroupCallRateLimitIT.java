package com.nexachat.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.testutil.MutableTimeMeter;
import io.github.bucket4j.TimeMeter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * M-10: the group-call signaling surface has its own per-user budgets (join 10/min,
 * poll 120/min, active discovery 120/min, signal 300/min, leave 60/min) and a
 * per-sender signal-pair budget (90/min) plus a per-sender mailbox share, so one
 * member cannot exhaust another member's mailbox or the API while a full mesh setup
 * (about 16 signals per peer pair), mute/camera toggles and a second call within a
 * minute still fit.
 */
public class GroupCallRateLimitIT extends FeatureItSupport {

    private static final MutableTimeMeter BUCKET_TIME = new MutableTimeMeter();

    /** Buckets refill greedily: freeze the clock so "N+1 is denied" is deterministic. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class FrozenBucketTime {
        @Bean
        @Primary
        public TimeMeter frozenRateLimitTimeMeter() {
            return BUCKET_TIME;
        }
    }

    @Test
    public void signalIsLimitedPerUserAndPerPairWithoutFillingPeerMailbox() throws Exception {
        Actor sender = newUser("Sender"), r1 = newUser("R1"), r2 = newUser("R2"),
                r3 = newUser("R3"), r4 = newUser("R4"), r5 = newUser("R5");
        UUID group = createGroup(sender, "Signal limits", r1, r2, r3, r4, r5);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String senderSession = join(sender, root);
        String r1Session = join(r1, root);
        String r2Session = join(r2, root);
        String r3Session = join(r3, root);
        String r4Session = join(r4, root);
        join(r5, root);
        String small = "{\"type\":\"offer\",\"sdp\":\"v=0\"}";

        // Pair budget: 90 signals to r1 in three batches of 30 (below the 32-message
        // per-sender mailbox share; each batch is read and acknowledged by r1 polling).
        for (int batch = 0; batch < 3; batch++) {
            for (int i = 0; i < 30; i++) {
                signal(sender, root, senderSession, r1Session, small).andExpect(status().isNoContent());
            }
            assertThat(drain(r1, root, r1Session, 30).toString()).contains(senderSession);
        }
        // The 91st signal to r1 exceeds the per-pair bucket (90/min), while the
        // sender's per-user budget still has room. The rejected attempt consumed one
        // per-user token: 90 + 1 = 91.
        assertRateLimited(signal(sender, root, senderSession, r1Session, small), "to this participant");
        postAs(r1, root + "poll", Map.of("sessionId", r1Session, "after", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signals").isEmpty());

        // r2 and r3 are separate pairs with their own 90/min budgets (91 + 90 + 90 = 271).
        for (Actor recipient : List.of(r2, r3)) {
            String session = recipient == r2 ? r2Session : r3Session;
            for (int batch = 0; batch < 3; batch++) {
                for (int i = 0; i < 30; i++) {
                    signal(sender, root, senderSession, session, small).andExpect(status().isNoContent());
                }
                assertThat(drain(recipient, root, session, 30).get("signals").size()).isEqualTo(30);
            }
        }

        // 29 more signals to r4 fit the remaining per-user tokens (271 + 29 = 300).
        // r4's pair bucket has used only 29 of 90 and its mailbox is far from full,
        // so the next signal is refused by the per-user budget, not the pair or mailbox.
        for (int i = 0; i < 29; i++) {
            signal(sender, root, senderSession, r4Session, small).andExpect(status().isNoContent());
        }
        assertRateLimited(signal(sender, root, senderSession, r4Session, small),
                "Too many group call signals");

        // The 29 accepted signals are still queued for r4; no denied signal was stored.
        JsonNode r4Inbox = json(postAs(r4, root + "poll", Map.of("sessionId", r4Session, "after", 0))
                .andExpect(status().isOk()));
        assertThat(r4Inbox.get("signals").size()).isEqualTo(29);
        assertThat(r4Inbox.toString()).contains(senderSession);
    }

    @Test
    public void oneSenderCannotFillAnotherMembersMailbox() throws Exception {
        Actor sender = newUser("Sender"), r1 = newUser("R1"), r2 = newUser("R2");
        UUID group = createGroup(sender, "Mailbox quota", r1, r2);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String senderSession = join(sender, root);
        String r1Session = join(r1, root);
        String r2Session = join(r2, root);
        String large = "x".repeat(65_536);

        for (int i = 0; i < 4; i++) {
            signal(sender, root, senderSession, r1Session, large).andExpect(status().isNoContent());
        }
        // 4 × 64 KiB fills the sender's 256 KiB share of r1's 1 MiB mailbox.
        assertRateLimited(signal(sender, root, senderSession, r1Session, large), "Call mailbox is full");

        // The sender can still reach another participant, and another sender can
        // still reach r1: the per-sender share leaves the rest of the mailbox free.
        signal(sender, root, senderSession, r2Session, "{\"offer\":1}").andExpect(status().isNoContent());
        signal(r2, root, r2Session, r1Session, "{\"offer\":2}").andExpect(status().isNoContent());

        JsonNode polled = json(postAs(r1, root + "poll", Map.of("sessionId", r1Session, "after", 0))
                .andExpect(status().isOk()));
        assertThat(polled.get("signals").size()).isEqualTo(5);
        long fromR2 = StreamSupport.stream(polled.get("signals").spliterator(), false)
                .filter(signal -> signal.get("from").asText().equals(r2Session))
                .count();
        assertThat(fromR2).isOne();
    }

    @Test
    public void joinAndPollAreRateLimitedWithRetryHints() throws Exception {
        Actor user = newUser("Joiner"), peer = newUser("Peer");
        UUID group = createGroup(user, "Join limits", peer);
        String root = "/api/v1/conversations/" + group + "/group-call/";

        for (int i = 0; i < 10; i++) {
            String session = join(user, root);
            postAs(user, root + "leave", Map.of("sessionId", session)).andExpect(status().isNoContent());
        }
        assertRateLimited(postAs(user, root + "join", Map.of("video", false)), "Too many group call join");
        assertThat(countRows("SELECT count(*) FROM group_call_sessions WHERE user_id=?", user.id())).isZero();

        // One active session; 120 polls/min are allowed (the web client polls 1-2s),
        // the 121st is refused before extending the lease.
        String session = join(peer, root);
        for (int i = 0; i < 120; i++) {
            postAs(peer, root + "poll", Map.of("sessionId", session, "after", 0))
                    .andExpect(status().isOk());
        }
        assertRateLimited(postAs(peer, root + "poll", Map.of("sessionId", session, "after", 0)),
                "Too many group call poll requests");
    }

    @Test
    public void activeDiscoveryIsRateLimitedSeparatelyFromInCallPolling() throws Exception {
        Actor user = newUser("Discoverer"), peer = newUser("Peer");
        UUID group = createGroup(user, "Active limits", peer);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String active = root + "active";

        for (int i = 0; i < 120; i++) {
            getAs(user, active).andExpect(status().isOk());
        }
        assertRateLimited(getAs(user, active), "Too many group call active checks");

        // Exhausting discovery does not consume the caller's join or in-call poll budget.
        String session = join(user, root);
        postAs(user, root + "poll", Map.of("sessionId", session, "after", 0))
                .andExpect(status().isOk());
    }

    private String join(Actor user, String root) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", true))
                .andExpect(status().isOk())).get("sessionId").asText();
    }

    /** Reads a mailbox batch with {@code after=0} and then acknowledges it with the latest seq. */
    private JsonNode drain(Actor recipient, String root, String session, int expected) throws Exception {
        JsonNode polled = json(postAs(recipient, root + "poll", Map.of("sessionId", session, "after", 0))
                .andExpect(status().isOk()));
        assertThat(polled.get("signals").size()).isEqualTo(expected);
        long latest = 0;
        for (JsonNode signal : polled.get("signals")) {
            latest = Math.max(latest, signal.get("seq").asLong());
        }
        postAs(recipient, root + "poll", Map.of("sessionId", session, "after", latest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signals").isEmpty());
        return polled;
    }

    private ResultActions signal(Actor sender, String root, String session, String to, String payload)
            throws Exception {
        return postAs(sender, root + "signal",
                Map.of("sessionId", session, "to", to, "payload", payload));
    }

    private void assertRateLimited(ResultActions actions, String messagePart) throws Exception {
        MvcResult result = actions
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").isNumber())
                .andReturn();
        JsonNode body = json(result);
        long retryAfter = body.at("/error/details/retryAfterSeconds").asLong();
        assertThat(retryAfter).isPositive();
        assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After"))).isEqualTo(retryAfter);
        assertThat(body.at("/error/message").asText()).contains(messagePart);
    }
}
