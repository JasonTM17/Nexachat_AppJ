package com.nexachat.conversation;

import com.nexachat.call.CallIceConfig;
import com.nexachat.call.CallRegistry;
import com.nexachat.call.TurnCredentialsProvider;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.nexachat.conversation.GroupInfoController.notMember;

/**
 * WebRTC signaling and active-room discovery. Short leases follow current membership
 * across API instances. A session owned by a deleted or suspended account is never
 * visible or usable (active snapshot, group-info, peers, queued signals, signal relay
 * target/source, idempotent-join lookup), while its unexpired row still occupies its
 * room seat until the 25-second lease expires.
 */
@RestController
@RequestMapping("/api/v1/conversations/{conversationId}/group-call")
public class GroupCallController {
    private static final int ROOM_CAPACITY = 6;
    private static final int MAILBOX_MAX_MESSAGES = 128;
    private static final int MAILBOX_MAX_BYTES = 1_048_576;
    // One member cannot fill a peer's whole mailbox: a sender keeps at most a
    // quarter of both mailbox budgets, leaving room for the other participants.
    private static final int PAIR_MAILBOX_MAX_MESSAGES = 32;
    private static final int PAIR_MAILBOX_MAX_BYTES = 262_144;
    private static final int POLL_SIGNAL_LIMIT = 64;

    private final JdbcTemplate db;
    private final TurnCredentialsProvider turn;
    private final CallRegistry calls;
    private final GroupCallRateLimiter rateLimiter;
    private final ApplicationEventPublisher events;

    public GroupCallController(JdbcTemplate db, TurnCredentialsProvider turn, CallRegistry calls,
                               GroupCallRateLimiter rateLimiter) {
        this(db, turn, calls, rateLimiter, event -> {});
    }

    @Autowired
    public GroupCallController(JdbcTemplate db, TurnCredentialsProvider turn, CallRegistry calls,
                               GroupCallRateLimiter rateLimiter, ApplicationEventPublisher events) {
        this.db = db;
        this.turn = turn;
        this.calls = calls;
        this.rateLimiter = rateLimiter;
        this.events = events != null ? events : event -> {};
    }

    public record Join(boolean video) {}
    public record Poll(@NotNull UUID sessionId, @PositiveOrZero long after) {}
    public record Send(@NotNull UUID sessionId, @NotNull UUID to,
                       @NotBlank @Size(max = 65536) String payload) {}
    public record Leave(@NotNull UUID sessionId) {}
    public record Peer(UUID sessionId, String displayName, boolean video) {}
    public record Signal(long seq, UUID from, String payload) {}
    public record Joined(UUID sessionId, List<Peer> peers, List<CallIceConfig.IceServer> iceServers) {}
    public record Updates(List<Peer> peers, List<Signal> signals) {}
    public record Active(boolean active, int participants, boolean video) {}

    private record OwnedSession(UUID id, UUID conversationId) {}

    /**
     * Member-scoped live room snapshot for discovery and media-aware joins. Only
     * unexpired sessions of accounts that are neither deleted nor suspended are
     * counted, and either-direction blocks between the caller and a session owner
     * hide that owner from this caller. The caller's own session is included when
     * present (1..6 when active). Never cache: counts are per-viewer and expire
     * with the 25-second leases. Unknown, DIRECT and non-member conversations all
     * return the same 403 NOT_MEMBER as the signaling routes.
     */
    @GetMapping("/active")
    public ResponseEntity<Active> active(@AuthenticationPrincipal JwtPrincipal principal,
                                         @PathVariable UUID conversationId) {
        UUID user = principal.userId();
        rateLimiter.checkActive(user);
        requireMember(conversationId, user);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(activeCall(conversationId, user));
    }

    @Transactional
    @PostMapping("/join")
    public ResponseEntity<Joined> join(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID conversationId, @RequestBody Join body) {
        UUID user = principal.userId();
        rateLimiter.checkJoin(user);
        // Lock the group before the membership, matching group mutations. Only members
        // may acquire a seat lock. Recheck membership after waiting for the lock.
        if (!Boolean.TRUE.equals(db.query("""
                SELECT c.id FROM conversations c
                WHERE c.id=? AND c.type='GROUP' AND EXISTS (
                    SELECT 1 FROM conversation_members m WHERE m.conversation_id=c.id AND m.user_id=?)
                FOR NO KEY UPDATE OF c
                """, rs -> { return rs.next(); }, conversationId, user))) throw notMember();
        requireMember(conversationId, user);
        db.update("DELETE FROM group_call_sessions WHERE user_id=? AND expires_at<=now()", user);
        // A join whose response was lost is retried and must be safe: hand back the
        // session that is already active in this room instead of a 409 that leaves the
        // client with no sessionId to poll or leave. A session in another room still
        // means the account is busy.
        OwnedSession existing = activeSession(user);
        if (existing != null) {
            if (!existing.conversationId().equals(conversationId)
                    || calls.activeCallForUser(user).isPresent()) {
                throw busy();
            }
            renewSession(existing.id());
            return joined(existing.id(), conversationId, user);
        }
        if (calls.activeCallForUser(user).isPresent()) throw busy();
        // Only a genuinely full room (all six unexpired seats held, including seats held
        // by blocked, deleted or suspended owners) refuses a newcomer; hidden blocked
        // peers no longer hide free seats.
        Integer activeSeats = db.queryForObject("""
                SELECT count(*) FROM group_call_sessions
                WHERE conversation_id=? AND expires_at>now()
                """, Integer.class, conversationId);
        if (activeSeats != null && activeSeats >= ROOM_CAPACITY) {
            throw busy();
        }
        int liveSeatsBefore = countLiveSeats(conversationId);
        UUID session = UUID.randomUUID();
        int inserted = db.update("""
                INSERT INTO group_call_sessions (id, conversation_id, user_id, video, expires_at)
                VALUES (?, ?, ?, ?, now() + interval '25 seconds') ON CONFLICT DO NOTHING
                """, session, conversationId, user, body.video());
        if (inserted == 0) {
            // A concurrent join for the same user won the unique user slot. Same room
            // is still an idempotent join; another room is a busy account.
            OwnedSession raced = activeSession(user);
            if (raced != null && raced.conversationId().equals(conversationId)) {
                return joined(raced.id(), conversationId, user);
            }
            throw busy();
        }
        events.publishEvent(new GroupCallStateEvent(
                conversationId,
                groupTitle(conversationId),
                user,
                displayName(user),
                liveSeatsBefore == 0,
                false,
                body.video(),
                Instant.now()));
        return joined(session, conversationId, user);
    }

    @Transactional
    @PostMapping("/poll")
    public Updates poll(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId,
                        @Valid @RequestBody Poll body) {
        UUID user = principal.userId();
        rateLimiter.checkPoll(user);
        requireMember(conversationId, user);
        if (db.update("""
                UPDATE group_call_sessions s SET expires_at=now()+interval '25 seconds'
                WHERE s.conversation_id=? AND s.user_id=? AND s.id=? AND s.expires_at>now()
                  AND EXISTS (SELECT 1 FROM users u WHERE u.id=s.user_id
                      AND u.deleted_at IS NULL AND u.suspended_at IS NULL)
                """, conversationId, user, body.sessionId()) != 1) throw missing();
        db.update("DELETE FROM group_call_signals WHERE recipient=? AND seq<=?", body.sessionId(), body.after());
        List<Peer> peers = peers(conversationId, user);
        // Liveness and block checks run in SQL, before LIMIT: signals from senders who
        // expired, were removed, deleted or suspended their account, or were blocked
        // must not fill the 64-row window and hide live signals from other participants.
        List<Signal> signals = db.query("""
                SELECT g.seq, g.sender, g.payload
                FROM group_call_signals g
                JOIN group_call_sessions s ON s.id=g.sender
                JOIN users u ON u.id=s.user_id
                WHERE g.recipient=? AND g.seq>? AND g.expires_at>now()
                  AND s.conversation_id=? AND s.expires_at>now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM user_blocks b
                      WHERE (b.blocker_id=s.user_id AND b.blocked_id=?)
                         OR (b.blocker_id=? AND b.blocked_id=s.user_id))
                ORDER BY g.seq LIMIT 64
                """, (rs, i) -> new Signal(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3)),
                body.sessionId(), body.after(), conversationId, user, user);
        // Same-transaction guard for the narrow window between the two statements.
        return new Updates(peers, signals.stream()
                .filter(s -> peers.stream().anyMatch(p -> p.sessionId().equals(s.from()))).toList());
    }

    @Transactional
    @PostMapping("/signal")
    public ResponseEntity<Void> signal(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID conversationId, @Valid @RequestBody Send body) {
        UUID user = principal.userId();
        rateLimiter.checkSignal(user);
        requireMember(conversationId, user);
        if (body.payload().indexOf(0) >= 0) throw GroupInfoController.invalid();
        // Lock the mailbox before allocating a sequence. Two writers must not commit in reverse order.
        // Both session owners must be live accounts: a suspended or deleted member's
        // unexpired row is hidden from peers/active, so it is not a valid relay target either.
        UUID recipientUser = db.query("""
                SELECT dst.user_id FROM group_call_sessions src JOIN group_call_sessions dst
                    ON src.conversation_id=dst.conversation_id AND src.id<>dst.id
                JOIN users src_user ON src_user.id=src.user_id
                JOIN users dst_user ON dst_user.id=dst.user_id
                WHERE src.id=? AND src.conversation_id=? AND src.user_id=? AND src.expires_at>now()
                    AND src_user.deleted_at IS NULL AND src_user.suspended_at IS NULL
                    AND dst.id=? AND dst.expires_at>now()
                    AND dst_user.deleted_at IS NULL AND dst_user.suspended_at IS NULL
                    AND NOT EXISTS (SELECT 1 FROM user_blocks b
                        WHERE (b.blocker_id=src.user_id AND b.blocked_id=dst.user_id)
                           OR (b.blocker_id=dst.user_id AND b.blocked_id=src.user_id))
                FOR NO KEY UPDATE OF dst
                """, rs -> rs.next() ? rs.getObject(1, UUID.class) : null,
                body.sessionId(), conversationId, user, body.to());
        if (recipientUser == null) throw missing();
        rateLimiter.checkSignalPair(user, recipientUser);
        int payloadBytes = body.payload().getBytes(StandardCharsets.UTF_8).length;
        if (mailboxFull(body.to(), body.sessionId(), payloadBytes)) {
            throw mailboxFullError(body.to());
        }
        db.update("INSERT INTO group_call_signals (sender, recipient, payload) VALUES (?, ?, ?)",
                body.sessionId(), body.to(), body.payload());
        return ResponseEntity.noContent().build();
    }

    @Transactional
    @PostMapping("/leave")
    public ResponseEntity<Void> leave(@AuthenticationPrincipal JwtPrincipal principal,
                                      @PathVariable UUID conversationId, @Valid @RequestBody Leave body) {
        UUID user = principal.userId();
        rateLimiter.checkLeave(user);
        requireMember(conversationId, user);
        int deleted = db.update("DELETE FROM group_call_sessions WHERE id=? AND user_id=? AND conversation_id=?",
                body.sessionId(), user, conversationId);
        if (deleted > 0) {
            Active remaining = liveCallState(conversationId);
            boolean ended = remaining.participants() == 0;
            events.publishEvent(new GroupCallStateEvent(
                    conversationId,
                    groupTitle(conversationId),
                    user,
                    displayName(user),
                    false,
                    ended,
                    !ended && remaining.video(),
                    Instant.now()));
        }
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Joined> joined(UUID session, UUID conversationId, UUID user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(new Joined(session, peers(conversationId, user), turn.currentIceConfig().iceServers()));
    }

    private OwnedSession activeSession(UUID user) {
        return db.query("""
                SELECT s.id, s.conversation_id FROM group_call_sessions s
                JOIN users u ON u.id=s.user_id
                WHERE s.user_id=? AND s.expires_at>now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, rs -> rs.next()
                ? new OwnedSession(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))
                : null, user);
    }

    private void renewSession(UUID session) {
        db.update("UPDATE group_call_sessions SET expires_at=now()+interval '25 seconds' WHERE id=?", session);
    }

    /**
     * The recipient mailbox has a total budget and a per-sender budget. The per-sender
     * share bounds how much of the recipient's mailbox one member can occupy, so even
     * a valid sender cannot push every other participant's SDP/ICE out with 429s.
     */
    private boolean mailboxFull(UUID recipient, UUID sender, int payloadBytes) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT count(*) >= ?
                    OR coalesce(sum(octet_length(payload)), 0) + ? > ?
                    OR count(*) FILTER (WHERE sender=?) >= ?
                    OR coalesce(sum(octet_length(payload)) FILTER (WHERE sender=?), 0) + ? > ?
                FROM group_call_signals WHERE recipient=? AND expires_at>now()
                """, Boolean.class,
                MAILBOX_MAX_MESSAGES, payloadBytes, MAILBOX_MAX_BYTES,
                sender, PAIR_MAILBOX_MAX_MESSAGES, sender, payloadBytes, PAIR_MAILBOX_MAX_BYTES,
                recipient));
    }

    private ApiException mailboxFullError(UUID recipient) {
        Long wait = db.query("""
                SELECT GREATEST(1, COALESCE(CEIL(EXTRACT(EPOCH FROM (MIN(expires_at) - now()))), 1))::bigint
                FROM group_call_signals WHERE recipient=? AND expires_at>now()
                """, rs -> rs.next() ? rs.getLong(1) : 1L, recipient);
        long retryAfter = wait == null ? 1L : Math.max(1L, wait);
        return ApiException.of(ApiErrorCode.RATE_LIMITED, "Call mailbox is full",
                Map.of("retryAfterSeconds", retryAfter));
    }

    private void requireMember(UUID group, UUID user) {
        if (!Boolean.TRUE.equals(db.query("""
                SELECT 1 FROM conversation_members m JOIN conversations c ON c.id=m.conversation_id
                WHERE m.user_id=? AND c.id=? AND c.type='GROUP' FOR KEY SHARE OF m
                """, rs -> { return rs.next(); }, user, group))) throw notMember();
    }

    private Active activeCall(UUID group, UUID user) {
        return db.query("""
                SELECT count(*), COALESCE(bool_or(s.video), false)
                FROM group_call_sessions s JOIN users u ON u.id=s.user_id
                WHERE s.conversation_id=? AND s.expires_at>now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM user_blocks b
                      WHERE (b.blocker_id=? AND b.blocked_id=s.user_id)
                         OR (b.blocker_id=s.user_id AND b.blocked_id=?))
                """, rs -> {
            if (!rs.next()) return new Active(false, 0, false);
            int participants = rs.getInt(1);
            return new Active(participants > 0, participants, rs.getBoolean(2));
        }, group, user, user);
    }

    private List<Peer> peers(UUID group, UUID user) {
        return db.query("""
                SELECT s.id,u.display_name,s.video FROM group_call_sessions s JOIN users u ON s.user_id=u.id
                WHERE s.conversation_id=? AND s.user_id<>? AND s.expires_at>now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE
                    (b.blocker_id=s.user_id AND b.blocked_id=?) OR (b.blocker_id=? AND b.blocked_id=s.user_id))
                ORDER BY s.id
                """, (rs, n) -> new Peer(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3)),
                group, user, user, user);
    }

    @Scheduled(
            fixedDelayString = "${nexachat.group-call.cleanup-interval-ms:30000}",
            initialDelayString = "${nexachat.group-call.cleanup-interval-ms:30000}")
    public void expireSessions() {
        List<UUID> expired = db.queryForList(
                "DELETE FROM group_call_sessions WHERE expires_at<=now() RETURNING conversation_id",
                UUID.class);
        db.update("DELETE FROM group_call_signals WHERE expires_at<=now()");
        if (expired != null && !expired.isEmpty()) {
            Set<UUID> conversations = new LinkedHashSet<>(expired);
            Instant now = Instant.now();
            for (UUID convId : conversations) {
                if (convId == null) {
                    continue;
                }
                Active remaining = liveCallState(convId);
                boolean ended = remaining.participants() == 0;
                events.publishEvent(new GroupCallStateEvent(
                        convId,
                        groupTitle(convId),
                        null,
                        null,
                        false,
                        ended,
                        !ended && remaining.video(),
                        now));
            }
        }
    }

    private int countLiveSeats(UUID group) {
        Integer count = db.queryForObject("""
                SELECT count(*) FROM group_call_sessions s
                JOIN users u ON u.id = s.user_id
                WHERE s.conversation_id = ? AND s.expires_at > now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, Integer.class, group);
        return count == null ? 0 : count;
    }

    private Active liveCallState(UUID group) {
        Active state = db.query("""
                SELECT count(*), COALESCE(bool_or(s.video), false)
                FROM group_call_sessions s JOIN users u ON u.id = s.user_id
                WHERE s.conversation_id = ? AND s.expires_at > now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, rs -> {
            if (!rs.next()) return new Active(false, 0, false);
            int participants = rs.getInt(1);
            return new Active(participants > 0, participants, rs.getBoolean(2));
        }, group);
        return state != null ? state : new Active(false, 0, false);
    }

    private String groupTitle(UUID group) {
        return db.query("SELECT title FROM conversations WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, group);
    }

    private String displayName(UUID user) {
        return db.query("SELECT display_name FROM users WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, user);
    }

    private static ApiException busy() {
        return ApiException.of(ApiErrorCode.CALL_STATE_INVALID, "Group call unavailable");
    }

    private static ApiException missing() {
        return ApiException.of(ApiErrorCode.CALL_NOT_FOUND, "Call session not found");
    }
}
