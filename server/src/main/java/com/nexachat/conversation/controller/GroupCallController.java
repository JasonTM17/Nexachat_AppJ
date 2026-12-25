package com.nexachat.conversation.controller;


import com.nexachat.conversation.support.GroupCallRateLimiter;
import com.nexachat.conversation.event.GroupCallStateEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.call.config.CallIceConfig;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.service.TurnCredentialsProvider;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.service.MessageService;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.nexachat.conversation.controller.GroupInfoController.notMember;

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
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate db;
    private final TurnCredentialsProvider turn;
    private final CallRegistry calls;
    private final GroupCallRateLimiter rateLimiter;
    private final ApplicationEventPublisher events;
    private final MessageService messageService;

    public GroupCallController(JdbcTemplate db, TurnCredentialsProvider turn, CallRegistry calls,
                               GroupCallRateLimiter rateLimiter) {
        this(db, turn, calls, rateLimiter, event -> {}, null);
    }

    public GroupCallController(JdbcTemplate db, TurnCredentialsProvider turn, CallRegistry calls,
                               GroupCallRateLimiter rateLimiter, ApplicationEventPublisher events) {
        this(db, turn, calls, rateLimiter, events, null);
    }

    @Autowired
    public GroupCallController(JdbcTemplate db, TurnCredentialsProvider turn, CallRegistry calls,
                               GroupCallRateLimiter rateLimiter, ApplicationEventPublisher events,
                               MessageService messageService) {
        this.db = db;
        this.turn = turn;
        this.calls = calls;
        this.rateLimiter = rateLimiter;
        this.events = events != null ? events : event -> {};
        this.messageService = messageService;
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
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(activeSnapshot(conversationId, user));
    }

    @Transactional
    @PostMapping("/join")
    public ResponseEntity<Joined> join(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID conversationId, @RequestBody Join body) {
        UUID user = principal.userId();
        rateLimiter.checkJoin(user);
        // Canonical lock order: user -> conversation -> membership -> session.
        // Serializes join against CallService invite/accept on single-node DBs.
        db.queryForList("SELECT id FROM users WHERE id=? FOR NO KEY UPDATE", UUID.class, user);
        // Lock the group before the membership, matching group mutations. Only members
        // may acquire a seat lock. Recheck membership after waiting for the lock.
        lockGroupMembership(conversationId, user);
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
            // A concurrent leave or expiry cleanup can delete the row after the lookup
            // and before renewal; only a renewed session is reusable, otherwise acquire
            // a fresh seat instead of handing back a dead session id.
            if (renewSession(existing.id())) {
                return joined(existing.id(), conversationId, user);
            }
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
        // One statement for the whole poll: membership guard (locked FOR KEY
        // SHARE like before), session/account liveness, conditional lease
        // renewal (only when the 25s lease is within 15s of expiry, so a 2s
        // polling cadence writes about once per 10s instead of every poll),
        // acknowledgement delete and the peer+signal read all share one
        // snapshot. The consumed delete and reads use disjoint seq ranges
        // (<= after vs > after), and data-modifying CTEs run even though the
        // delete output is not selected.
        List<PollRow> results = db.query("""
                WITH membership AS (
                    SELECT 1 AS ok
                    FROM conversation_members m
                    JOIN conversations c ON c.id = m.conversation_id
                    WHERE m.user_id = ? AND c.id = ? AND c.type = 'GROUP'
                    FOR KEY SHARE OF m
                ),
                session_ok AS (
                    SELECT s.id
                    FROM group_call_sessions s
                    JOIN users u ON u.id = s.user_id
                    WHERE s.conversation_id = ? AND s.user_id = ? AND s.id = ?
                      AND s.expires_at > now()
                      AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                      AND EXISTS (SELECT 1 FROM membership)
                ),
                renewed AS (
                    UPDATE group_call_sessions s
                    SET expires_at = now() + interval '25 seconds'
                    WHERE s.id = (SELECT id FROM session_ok)
                      AND s.expires_at < now() + interval '15 seconds'
                    RETURNING s.id
                ),
                consumed AS (
                    DELETE FROM group_call_signals g
                    WHERE g.recipient = ? AND g.seq <= ?
                      AND EXISTS (SELECT 1 FROM session_ok)
                    RETURNING 1
                ),
                peers AS (
                    SELECT s.id, u.display_name, s.video
                    FROM group_call_sessions s JOIN users u ON u.id = s.user_id
                    WHERE s.conversation_id = ? AND s.user_id <> ? AND s.expires_at > now()
                      AND EXISTS (SELECT 1 FROM session_ok)
                      AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                      AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE
                        (b.blocker_id = s.user_id AND b.blocked_id = ?)
                        OR (b.blocker_id = ? AND b.blocked_id = s.user_id))
                    ORDER BY s.id
                ),
                signals AS (
                    SELECT g.seq, g.sender, g.payload
                    FROM group_call_signals g
                    JOIN group_call_sessions s ON s.id = g.sender
                    JOIN users u ON u.id = s.user_id
                    WHERE g.recipient = ? AND g.seq > ? AND g.expires_at > now()
                      AND s.conversation_id = ? AND s.expires_at > now()
                      AND EXISTS (SELECT 1 FROM session_ok)
                      AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                      AND NOT EXISTS (SELECT 1 FROM user_blocks b
                        WHERE (b.blocker_id = s.user_id AND b.blocked_id = ?)
                           OR (b.blocker_id = ? AND b.blocked_id = s.user_id))
                    ORDER BY g.seq LIMIT 64
                )
                SELECT
                    EXISTS (SELECT 1 FROM membership) AS member,
                    EXISTS (SELECT 1 FROM session_ok) AS session_valid,
                    COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                    'sessionId', p.id, 'displayName', p.display_name, 'video', p.video)
                                ORDER BY p.id) FROM peers p), '[]'::jsonb) AS peers,
                    COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                    'seq', s.seq, 'from', s.sender, 'payload', s.payload)
                                ORDER BY s.seq) FROM signals s), '[]'::jsonb) AS signals
                """, ps -> {
            ps.setObject(1, user);
            ps.setObject(2, conversationId);
            ps.setObject(3, conversationId);
            ps.setObject(4, user);
            ps.setObject(5, body.sessionId());
            ps.setObject(6, body.sessionId());
            ps.setLong(7, body.after());
            ps.setObject(8, conversationId);
            ps.setObject(9, user);
            ps.setObject(10, user);
            ps.setObject(11, user);
            ps.setObject(12, body.sessionId());
            ps.setLong(13, body.after());
            ps.setObject(14, conversationId);
            ps.setObject(15, user);
            ps.setObject(16, user);
        }, (rs, rowNum) -> new PollRow(rs.getBoolean("member"), rs.getBoolean("session_valid"),
                rs.getString("peers"), rs.getString("signals")));
        PollRow row = results.isEmpty() ? null : results.get(0);
        if (row == null || !row.member()) throw notMember();
        if (!row.sessionValid()) throw missing();
        List<Peer> peers = parsePeers(row.peers());
        Set<UUID> peerIds = new HashSet<>();
        for (Peer peer : peers) {
            peerIds.add(peer.sessionId());
        }
        // Same-snapshot guard: only relay signals whose sender is a returned peer.
        List<Signal> signals = parseSignals(row.signals()).stream()
                .filter(signal -> peerIds.contains(signal.from()))
                .toList();
        return new Updates(peers, signals);
    }

    private record PollRow(boolean member, boolean sessionValid, String peers, String signals) {
    }

    private static List<Peer> parsePeers(String json) {
        JsonNode root = parseJsonArray(json);
        List<Peer> peers = new ArrayList<>(root.size());
        for (JsonNode node : root) {
            peers.add(new Peer(
                    UUID.fromString(node.path("sessionId").asText()),
                    node.path("displayName").isNull() ? null : node.path("displayName").asText(),
                    node.path("video").asBoolean()));
        }
        return peers;
    }

    private static List<Signal> parseSignals(String json) {
        JsonNode root = parseJsonArray(json);
        List<Signal> signals = new ArrayList<>(root.size());
        for (JsonNode node : root) {
            signals.add(new Signal(
                    node.path("seq").asLong(),
                    UUID.fromString(node.path("from").asText()),
                    node.path("payload").asText()));
        }
        return signals;
    }

    private static JsonNode parseJsonArray(String json) {
        try {
            JsonNode root = JSON.readTree(json == null ? "[]" : json);
            return root != null && root.isArray() ? root : JSON.createArrayNode();
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unreadable group-call poll payload", ex);
        }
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
        // Serialize the seat release with join and membership mutations on the same
        // conversation row lock (group -> membership -> session) so the last-seat
        // ended / first-seat started transitions stay linearizable.
        lockGroupMembership(conversationId, user);
        requireMember(conversationId, user);
        Active before = messageService != null ? liveCallState(conversationId) : null;
        int deleted = db.update("DELETE FROM group_call_sessions WHERE id=? AND user_id=? AND conversation_id=?",
                body.sessionId(), user, conversationId);
        if (deleted > 0) {
            Active remaining = liveCallState(conversationId);
            boolean ended = remaining.participants() == 0;
            if (ended && messageService != null) {
                boolean hadVideo = before != null && before.video();
                messageService.postSystemMessage(
                        user,
                        conversationId,
                        "CALL|COMPLETED|0|" + user + (hadVideo ? "|VIDEO" : ""));
            }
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

    private boolean renewSession(UUID session) {
        return db.update("UPDATE group_call_sessions SET expires_at=now()+interval '25 seconds' WHERE id=?",
                session) == 1;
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

    private void lockGroupMembership(UUID group, UUID user) {
        if (!Boolean.TRUE.equals(db.query("""
                SELECT c.id FROM conversations c
                WHERE c.id=? AND c.type='GROUP' AND EXISTS (
                    SELECT 1 FROM conversation_members m WHERE m.conversation_id=c.id AND m.user_id=?)
                FOR NO KEY UPDATE OF c
                """, rs -> { return rs.next(); }, group, user))) throw notMember();
    }

    private void requireMember(UUID group, UUID user) {
        if (!Boolean.TRUE.equals(db.query("""
                SELECT 1 FROM conversation_members m JOIN conversations c ON c.id=m.conversation_id
                WHERE m.user_id=? AND c.id=? AND c.type='GROUP' FOR KEY SHARE OF m
                """, rs -> { return rs.next(); }, user, group))) throw notMember();
    }

    /**
     * Membership check and live room snapshot in one read-only statement: a
     * missing row means NOT_MEMBER. The caller's own unexpired session is
     * counted, either-direction blocks hide the other member's seat, and
     * deleted/suspended accounts are excluded. No row lock is needed on this
     * discovery read.
     */
    private Active activeSnapshot(UUID group, UUID user) {
        Active snapshot = db.query("""
                SELECT live.participants, live.video
                FROM conversation_members m
                JOIN conversations c ON c.id = m.conversation_id
                CROSS JOIN LATERAL (
                    SELECT count(*)::int AS participants,
                           COALESCE(bool_or(s.video), false) AS video
                    FROM group_call_sessions s JOIN users u ON u.id = s.user_id
                    WHERE s.conversation_id = m.conversation_id AND s.expires_at > now()
                      AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                      AND NOT EXISTS (SELECT 1 FROM user_blocks b
                          WHERE (b.blocker_id = ? AND b.blocked_id = s.user_id)
                             OR (b.blocker_id = s.user_id AND b.blocked_id = ?))
                ) live
                WHERE m.conversation_id = ? AND m.user_id = ? AND c.type = 'GROUP'
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            int participants = rs.getInt(1);
            return new Active(participants > 0, participants, rs.getBoolean(2));
        }, user, user, group, user);
        if (snapshot == null) {
            throw notMember();
        }
        return snapshot;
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

    @Transactional
    @Scheduled(
            fixedDelayString = "${nexachat.group-call.cleanup-interval-ms:30000}",
            initialDelayString = "${nexachat.group-call.cleanup-interval-ms:30000}")
    public void expireSessions() {
        List<Map<String, Object>> candidates = db.queryForList("""
                SELECT conversation_id, user_id FROM group_call_sessions
                WHERE expires_at <= now()
                ORDER BY conversation_id, user_id
                """);
        if (candidates != null && !candidates.isEmpty()) {
            Set<UUID> candidateUsers = new LinkedHashSet<>();
            Set<UUID> candidateConversations = new LinkedHashSet<>();
            for (Map<String, Object> row : candidates) {
                if (row.get("user_id") instanceof UUID uid) {
                    candidateUsers.add(uid);
                }
                if (row.get("conversation_id") instanceof UUID cid) {
                    candidateConversations.add(cid);
                }
            }
            if (!candidateUsers.isEmpty()) {
                List<UUID> sortedUsers = candidateUsers.stream()
                        .sorted(java.util.Comparator.comparing(UUID::toString)).toList();
                String userPlaceholders = String.join(",", java.util.Collections.nCopies(sortedUsers.size(), "?"));
                db.queryForList("SELECT id FROM users WHERE id IN (" + userPlaceholders
                        + ") ORDER BY id FOR KEY SHARE", UUID.class, sortedUsers.toArray());
            }
            if (!candidateConversations.isEmpty()) {
                List<UUID> sortedConvs = candidateConversations.stream()
                        .sorted(java.util.Comparator.comparing(UUID::toString)).toList();
                String convPlaceholders = String.join(",", java.util.Collections.nCopies(sortedConvs.size(), "?"));
                db.queryForList("SELECT id FROM conversations WHERE id IN (" + convPlaceholders
                        + ") ORDER BY id FOR NO KEY UPDATE", UUID.class, sortedConvs.toArray());
                Map<UUID, Active> beforeByConv = new java.util.HashMap<>();
                if (messageService != null) {
                    for (UUID convId : sortedConvs) {
                        beforeByConv.put(convId, liveCallState(convId));
                    }
                }
                List<Map<String, Object>> expiredRows = db.queryForList(
                        "DELETE FROM group_call_sessions WHERE expires_at <= now() AND conversation_id IN ("
                                + convPlaceholders + ") RETURNING conversation_id, user_id",
                        sortedConvs.toArray());
                Map<UUID, List<UUID>> expiredUsersByConv = new java.util.LinkedHashMap<>();
                for (Map<String, Object> row : expiredRows) {
                    if (row.get("conversation_id") instanceof UUID cid) {
                        List<UUID> owners = expiredUsersByConv.computeIfAbsent(cid, ignored -> new ArrayList<>());
                        if (row.get("user_id") instanceof UUID uid && candidateUsers.contains(uid)) {
                            owners.add(uid);
                        }
                    }
                }
                Instant now = Instant.now();
                for (Map.Entry<UUID, List<UUID>> entry : expiredUsersByConv.entrySet()) {
                    UUID convId = entry.getKey();
                    Active remaining = liveCallState(convId);
                    boolean ended = remaining.participants() == 0;
                    if (ended && messageService != null) {
                        UUID actor = firstCurrentMember(convId, entry.getValue());
                        if (actor != null) {
                            Active before = beforeByConv.get(convId);
                            boolean hadVideo = before != null && before.video();
                            messageService.postSystemMessage(
                                    actor,
                                    convId,
                                    "CALL|COMPLETED|0|" + actor + (hadVideo ? "|VIDEO" : ""));
                        }
                    }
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
        db.update("DELETE FROM group_call_signals WHERE expires_at<=now()");
    }

    private UUID firstCurrentMember(UUID conversationId, List<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return null;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(userIds.size(), "?"));
        Object[] args = new Object[userIds.size() + 1];
        args[0] = conversationId;
        for (int i = 0; i < userIds.size(); i++) {
            args[i + 1] = userIds.get(i);
        }
        List<UUID> members = db.queryForList(
                "SELECT user_id FROM conversation_members WHERE conversation_id = ? AND user_id IN ("
                        + placeholders + ") ORDER BY user_id LIMIT 1",
                UUID.class, args);
        return members.isEmpty() ? null : members.getFirst();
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
