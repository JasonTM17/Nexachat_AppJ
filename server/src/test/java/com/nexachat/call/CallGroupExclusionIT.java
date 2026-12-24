package com.nexachat.call;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.call.exception.CallException;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallSignal;
import com.nexachat.call.model.CallState;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.service.CallService;
/**
 * B-01: a group-call seat and a direct call are mutually exclusive in both
 * directions. Direct invites/accepts consult {@code group_call_sessions};
 * {@code group-call/join} keeps consulting the direct call registry.
 */
public class CallGroupExclusionIT extends FeatureItSupport {

    @Autowired
    private CallService calls;
    @Autowired
    private CallRegistry registry;

    @Test
    public void groupCallParticipantIsBusyForDirectInvite() throws Exception {
        Actor caller = newUser("Caller"), callee = newUser("Callee"), other = newUser("Other");
        UUID direct = openDirect(caller, callee);
        UUID group = createGroup(caller, "Call room", callee, other);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String calleeSession = join(callee, root);

        UUID callId = UUID.randomUUID();
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.INVITE, callId, null, null));

        CallSession busy = registry.find(callId).orElseThrow();
        assertThat(busy.state()).isEqualTo(CallState.ENDED);
        assertThat(busy.endReason()).isEqualTo(CallEndReason.BUSY);
        assertThat(registry.activeCallForUser(caller.id())).isEmpty();
        assertThat(registry.activeCallForUser(callee.id())).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state || ':' || end_reason FROM call_records WHERE call_id=?",
                String.class, callId)).isEqualTo("ENDED:BUSY");

        // Once the group lease is released, a direct invite rings normally again.
        postAs(callee, root + "leave", Map.of("sessionId", calleeSession))
                .andExpect(status().isNoContent());
        UUID next = UUID.randomUUID();
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.INVITE, next, null, null));
        assertThat(registry.find(next).orElseThrow().state()).isEqualTo(CallState.RINGING);
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.CANCEL, next, null, null));
    }

    @Test
    public void groupCallParticipantCannotSendDirectInviteAndDirectCallBlocksGroupJoin() throws Exception {
        Actor caller = newUser("Caller"), callee = newUser("Callee"), other = newUser("Other");
        UUID direct = openDirect(caller, callee);
        UUID group = createGroup(caller, "Call room", callee, other);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String callerSession = join(caller, root);

        UUID blocked = UUID.randomUUID();
        assertThatThrownBy(() -> calls.signal(direct, caller.id(),
                new CallSignal(CallSignal.Type.INVITE, blocked, null, null)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);
        assertThat(registry.find(blocked)).isEmpty();
        assertThat(countRows("SELECT count(*) FROM call_records WHERE call_id=?", blocked)).isZero();

        postAs(caller, root + "leave", Map.of("sessionId", callerSession))
                .andExpect(status().isNoContent());

        // A user in a direct call (ringing or active) still cannot join a group call.
        UUID ringing = UUID.randomUUID();
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.INVITE, ringing, null, null));
        postAs(caller, root + "join", Map.of("video", false)).andExpect(status().isConflict());
        calls.signal(direct, callee.id(), new CallSignal(CallSignal.Type.ACCEPT, ringing, null, null));
        postAs(caller, root + "join", Map.of("video", false)).andExpect(status().isConflict());
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.END, ringing, null, null));
    }

    @Test
    public void acceptIsRefusedWhenEitherPartyHoldsAGroupLease() throws Exception {
        Actor caller = newUser("Caller"), callee = newUser("Callee"), other = newUser("Other");
        UUID direct = openDirect(caller, callee);
        UUID group = createGroup(caller, "Call room", callee, other);

        UUID callId = UUID.randomUUID();
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.INVITE, callId, null, null));
        // Simulate the narrow race where the callee acquires a group lease after
        // ringing: the direct call must not become ACTIVE for both parties.
        UUID calleeLease = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_call_sessions (id, conversation_id, user_id, video, expires_at)
                VALUES (?, ?, ?, false, now() + interval '25 seconds')
                """, calleeLease, group, callee.id());
        assertThatThrownBy(() -> calls.signal(direct, callee.id(),
                new CallSignal(CallSignal.Type.ACCEPT, callId, null, null)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);

        // Once the lease is gone the same acceptance succeeds.
        jdbcTemplate.update("DELETE FROM group_call_sessions WHERE id=?", calleeLease);
        calls.signal(direct, callee.id(), new CallSignal(CallSignal.Type.ACCEPT, callId, null, null));
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.ACTIVE);
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.END, callId, null, null));

        // The caller's lease is enforced symmetrically at accept time.
        UUID second = UUID.randomUUID();
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.INVITE, second, null, null));
        UUID callerLease = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_call_sessions (id, conversation_id, user_id, video, expires_at)
                VALUES (?, ?, ?, false, now() + interval '25 seconds')
                """, callerLease, group, caller.id());
        assertThatThrownBy(() -> calls.signal(direct, callee.id(),
                new CallSignal(CallSignal.Type.ACCEPT, second, null, null)))
                .isInstanceOf(CallException.class)
                .extracting("code").isEqualTo(CallException.Code.CALL_STATE_INVALID);
        jdbcTemplate.update("DELETE FROM group_call_sessions WHERE id=?", callerLease);
        calls.signal(direct, caller.id(), new CallSignal(CallSignal.Type.CANCEL, second, null, null));
    }

    private String join(Actor user, String root) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", true))
                .andExpect(status().isOk())).get("sessionId").asText();
    }
}
