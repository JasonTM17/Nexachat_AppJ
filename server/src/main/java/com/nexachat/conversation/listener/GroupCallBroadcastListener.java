package com.nexachat.conversation.listener;

import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.nexachat.conversation.event.GroupCallStateEvent;
/**
 * AFTER_COMMIT STOMP fan-out for {@link GroupCallStateEvent}.
 * Sends per-viewer snapshots to {@code /user/queue/inbox} respecting either-direction
 * blocks for both seat visibility and starter identity.
 */
@Component
public class GroupCallBroadcastListener {

    private static final Logger log = LoggerFactory.getLogger(GroupCallBroadcastListener.class);

    public record GroupCallUpdatePayload(
            boolean active,
            int participants,
            boolean video,
            boolean started,
            boolean ended,
            UUID starterUserId,
            String starterName,
            String groupName,
            long startedAtMs
    ) {
    }

    public record ActiveSeat(UUID userId, boolean video) {
    }

    private final JdbcTemplate db;
    private final SimpMessagingTemplate messaging;

    public GroupCallBroadcastListener(JdbcTemplate db, SimpMessagingTemplate messaging) {
        this.db = db;
        this.messaging = messaging;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onGroupCallState(GroupCallStateEvent event) {
        if (event == null || event.conversationId() == null) {
            return;
        }
        UUID convId = event.conversationId();
        List<UUID> members = db.queryForList("""
                SELECT m.user_id
                FROM conversation_members m
                JOIN users u ON u.id = m.user_id
                WHERE m.conversation_id = ?
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, UUID.class, convId);
        if (members == null || members.isEmpty()) {
            return;
        }
        List<ActiveSeat> seats = db.query("""
                SELECT s.user_id, s.video
                FROM group_call_sessions s
                JOIN users u ON u.id = s.user_id
                WHERE s.conversation_id = ?
                  AND s.expires_at > now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, (rs, i) -> new ActiveSeat(rs.getObject(1, UUID.class), rs.getBoolean(2)), convId);
        if (seats == null) {
            seats = List.of();
        }

        Set<UUID> relevantUsers = new HashSet<>();
        for (ActiveSeat seat : seats) {
            if (seat.userId() != null) {
                relevantUsers.add(seat.userId());
            }
        }
        if (event.actorUserId() != null) {
            relevantUsers.add(event.actorUserId());
        }
        Map<UUID, Set<UUID>> blocksByMember = loadBlockEdges(members, relevantUsers);

        long occurredMs = event.occurredAt() != null ? event.occurredAt().toEpochMilli() : System.currentTimeMillis();
        for (UUID viewerId : members) {
            Set<UUID> blockedWithViewer = blocksByMember.getOrDefault(viewerId, Set.of());
            int participants = 0;
            boolean hasVideo = false;
            for (ActiveSeat seat : seats) {
                if (seat.userId() != null && blockedWithViewer.contains(seat.userId())) {
                    continue;
                }
                participants++;
                if (seat.video()) {
                    hasVideo = true;
                }
            }
            boolean active = participants > 0;
            boolean actorBlocked = event.actorUserId() != null && blockedWithViewer.contains(event.actorUserId());
            boolean alertStarted = event.started() && active && !actorBlocked && !viewerId.equals(event.actorUserId());
            boolean isEnded = !active;
            GroupCallUpdatePayload payload = new GroupCallUpdatePayload(
                    active,
                    participants,
                    active && hasVideo,
                    alertStarted,
                    isEnded,
                    actorBlocked ? null : event.actorUserId(),
                    actorBlocked ? null : event.actorDisplayName(),
                    event.groupTitle(),
                    alertStarted ? occurredMs : 0L);
            EventEnvelope envelope = EventEnvelope.of(WsEventType.GROUP_CALL_UPDATED, convId, payload);
            messaging.convertAndSendToUser(viewerId.toString(), "/queue/inbox", envelope);
        }
        log.debug("GROUP_CALL_UPDATED fanned out for {} to {} members (started={}, ended={}, seats={})",
                convId, members.size(), event.started(), event.ended(), seats.size());
    }

    private Map<UUID, Set<UUID>> loadBlockEdges(List<UUID> members, Set<UUID> relevantUsers) {
        if (relevantUsers.isEmpty()) {
            return Map.of();
        }
        Set<UUID> memberSet = new HashSet<>(members);
        List<UUID[]> edges = db.query("""
                SELECT b.blocker_id, b.blocked_id
                FROM user_blocks b
                WHERE b.blocker_id = ANY(?) OR b.blocked_id = ANY(?)
                """,
                ps -> {
                    var arr = ps.getConnection().createArrayOf("uuid", relevantUsers.toArray(UUID[]::new));
                    ps.setArray(1, arr);
                    ps.setArray(2, arr);
                },
                (rs, i) -> new UUID[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)});
        Map<UUID, Set<UUID>> out = new HashMap<>();
        if (edges == null) {
            return out;
        }
        for (UUID[] edge : edges) {
            UUID a = edge[0];
            UUID b = edge[1];
            if (memberSet.contains(a) && relevantUsers.contains(b)) {
                out.computeIfAbsent(a, ignored -> new HashSet<>()).add(b);
            }
            if (memberSet.contains(b) && relevantUsers.contains(a)) {
                out.computeIfAbsent(b, ignored -> new HashSet<>()).add(a);
            }
        }
        return out;
    }
}
