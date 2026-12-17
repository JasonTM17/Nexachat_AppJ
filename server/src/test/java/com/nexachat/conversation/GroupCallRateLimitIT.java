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

import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * M-10: the group-call signaling surface has its own per-user budgets (join 10/min,
 * poll 120/min, signal 60/min, leave 60/min, signal-pair 20/min) and a per-sender
 * mailbox share, so one member cannot exhaust another member's mailbox or the API.
 */
class GroupCallRateLimitIT extends FeatureItSupport {

    private static final MutableTimeMeter BUCKET_TIME = new MutableTimeMeter();

    /** Buckets refill greedily: freeze the clock so "N+1 is denied" is deterministic. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FrozenBucketTime {
        @Bean
        @Primary
        TimeMeter frozenRateLimitTimeMeter() {
            return BUCKET_TIME;
        }
    }

    @Test
    void signalIsLimitedPerUserAndPerPairWithoutFillingPeerMailbox() throws Exception {
        Actor sender = newUser("Sender"), r1 = newUser("R1"), r2 = newUser("R2"), r3 = newUser("R3");
        UUID group = createGroup(sender, "Signal limits", r1, r2, r3);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String senderSession = join(sender, root);
        String r1Session = join(r1, root);
        String r2Session = join(r2, root);
        String r3Session = join(r3, root);
        String small = "{\"type\":\"offer\",\"sdp\":\"v=0\"}";

        for (int i = 0; i < 20; i++) {
            signal(sender, root, senderSession, r1Session, small).andExpect(status().isNoContent());
        }
        // 21st signal to r1 exceeds the per-pair bucket (20/min), while the sender's
        // per-user budget still has room.
        assertRateLimited(signal(sender, root, senderSession, r1Session, small), "to this participant");

        // r2 and r3 are separate pairs. The rejected attempt above also consumed one
        // per-user token: 20 + 1 + 19 + 20 = 60 allowed user tokens.
        for (int i = 0; i < 19; i++) {
            signal(sender, root, senderSession, r2Session, small).andExpect(status().isNoContent());
        }
        for (int i = 0; i < 20; i++) {
            signal(sender, root, senderSession, r3Session, small).andExpect(status().isNoContent());
        }
        assertRateLimited(signal(sender, root, senderSession, r2Session, small), "Too many group call signals");

        // Per-pair and per-user limits are rejections, not a filled mailbox: r1 got all 20.
        JsonNode polled = json(postAs(r1, root + "poll", Map.of("sessionId", r1Session, "after", 0))
                .andExpect(status().isOk()));
        assertThat(polled.get("signals").size()).isEqualTo(20);
        assertThat(polled.toString()).contains(senderSession);
    }

    @Test
    void oneSenderCannotFillAnotherMembersMailbox() throws Exception {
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
    void joinAndPollAreRateLimitedWithRetryHints() throws Exception {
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

    private String join(Actor user, String root) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", true))
                .andExpect(status().isOk())).get("sessionId").asText();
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
