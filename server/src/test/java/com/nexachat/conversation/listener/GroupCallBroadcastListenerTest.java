package com.nexachat.conversation.listener;

import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.conversation.event.GroupCallStateEvent;
public class GroupCallBroadcastListenerTest {

    @Test
    public void startedEventFansOutPerViewerWithSelfAndBlockFiltering() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        GroupCallBroadcastListener listener = new GroupCallBroadcastListener(db, messaging);

        UUID convId = UUID.randomUUID();
        UUID starter = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID blockedMember = UUID.randomUUID();
        Instant occurred = Instant.parse("2026-12-20T02:00:00Z");

        when(db.queryForList(contains("FROM conversation_members"), eq(UUID.class), eq(convId)))
                .thenReturn(List.of(starter, member, blockedMember));
        when(db.query(contains("FROM group_call_sessions"), any(RowMapper.class), eq(convId)))
                .thenReturn(List.of(new GroupCallBroadcastListener.ActiveSeat(starter, true)));
        when(db.query(contains("FROM user_blocks"), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(List.<UUID[]>of(new UUID[]{blockedMember, starter}));

        listener.onGroupCallState(new GroupCallStateEvent(
                convId, "Weekend Plan", starter, "Alice", true, false, true, occurred));

        Map<String, EventEnvelope> sent = captureByUser(messaging);
        assertThat(sent).containsOnlyKeys(starter.toString(), member.toString(), blockedMember.toString());

        var starterEnv = sent.get(starter.toString());
        assertThat(starterEnv.eventType()).isEqualTo(WsEventType.GROUP_CALL_UPDATED);
        var starterPayload = (GroupCallBroadcastListener.GroupCallUpdatePayload) starterEnv.payload();
        assertThat(starterPayload.active()).isTrue();
        assertThat(starterPayload.participants()).isEqualTo(1);
        assertThat(starterPayload.video()).isTrue();
        assertThat(starterPayload.started()).isFalse();
        assertThat(starterPayload.ended()).isFalse();

        var memberPayload = (GroupCallBroadcastListener.GroupCallUpdatePayload) sent.get(member.toString()).payload();
        assertThat(memberPayload.active()).isTrue();
        assertThat(memberPayload.participants()).isEqualTo(1);
        assertThat(memberPayload.video()).isTrue();
        assertThat(memberPayload.started()).isTrue();
        assertThat(memberPayload.ended()).isFalse();
        assertThat(memberPayload.starterUserId()).isEqualTo(starter);
        assertThat(memberPayload.starterName()).isEqualTo("Alice");
        assertThat(memberPayload.groupName()).isEqualTo("Weekend Plan");
        assertThat(memberPayload.startedAtMs()).isEqualTo(occurred.toEpochMilli());

        var blockedPayload = (GroupCallBroadcastListener.GroupCallUpdatePayload) sent.get(blockedMember.toString()).payload();
        assertThat(blockedPayload.active()).isFalse();
        assertThat(blockedPayload.participants()).isZero();
        assertThat(blockedPayload.video()).isFalse();
        assertThat(blockedPayload.started()).isFalse();
        assertThat(blockedPayload.ended()).isTrue();
        assertThat(blockedPayload.starterUserId()).isNull();
        assertThat(blockedPayload.starterName()).isNull();
    }

    @Test
    public void endedEventMarksRoomInactiveForEveryMember() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        GroupCallBroadcastListener listener = new GroupCallBroadcastListener(db, messaging);

        UUID convId = UUID.randomUUID();
        UUID starter = UUID.randomUUID();
        UUID member = UUID.randomUUID();

        when(db.queryForList(contains("FROM conversation_members"), eq(UUID.class), eq(convId)))
                .thenReturn(List.of(starter, member));
        when(db.query(contains("FROM group_call_sessions"), any(RowMapper.class), eq(convId)))
                .thenReturn(List.of());
        when(db.query(contains("FROM user_blocks"), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(List.<UUID[]>of());

        listener.onGroupCallState(new GroupCallStateEvent(
                convId, "Weekend Plan", starter, "Alice", false, true, false, Instant.now()));

        Map<String, EventEnvelope> sent = captureByUser(messaging);
        assertThat(sent).containsOnlyKeys(starter.toString(), member.toString());
        for (EventEnvelope envelope : sent.values()) {
            var payload = (GroupCallBroadcastListener.GroupCallUpdatePayload) envelope.payload();
            assertThat(payload.active()).isFalse();
            assertThat(payload.participants()).isZero();
            assertThat(payload.video()).isFalse();
            assertThat(payload.started()).isFalse();
            assertThat(payload.ended()).isTrue();
        }
    }

    private static Map<String, EventEnvelope> captureByUser(SimpMessagingTemplate messaging) {
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<EventEnvelope> envCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(messaging, org.mockito.Mockito.atLeastOnce()).convertAndSendToUser(
                userCaptor.capture(), eq("/queue/inbox"), envCaptor.capture());
        Map<String, EventEnvelope> map = new java.util.HashMap<>();
        List<String> users = userCaptor.getAllValues();
        List<EventEnvelope> envs = envCaptor.getAllValues();
        for (int i = 0; i < users.size(); i++) {
            map.put(users.get(i), envs.get(i));
        }
        return map;
    }
}
