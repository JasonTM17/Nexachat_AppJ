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
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

import static com.nexachat.conversation.GroupInfoController.notMember;

/** WebRTC signaling only. Short leases follow current membership across API instances. */
@RestController
@RequestMapping("/api/v1/conversations/{conversationId}/group-call")
public class GroupCallController {
    private final JdbcTemplate db;
    private final TurnCredentialsProvider turn;
    private final CallRegistry calls;

    public GroupCallController(JdbcTemplate db, TurnCredentialsProvider turn, CallRegistry calls) {
        this.db = db;
        this.turn = turn;
        this.calls = calls;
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

    @Transactional
    @PostMapping("/join")
    public ResponseEntity<Joined> join(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID conversationId, @RequestBody Join body) {
        UUID user = principal.userId();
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
        List<Peer> peers = peers(conversationId, user);
        if (calls.activeCallForUser(user).isPresent() || peers.size() >= 6
                || peers.size() != db.queryForObject("""
                    SELECT count(*) FROM group_call_sessions
                    WHERE conversation_id=? AND expires_at>now()
                    """, Integer.class, conversationId)) {
            throw busy();
        }
        UUID session = UUID.randomUUID();
        int inserted = db.update("""
                INSERT INTO group_call_sessions (id, conversation_id, user_id, video, expires_at)
                VALUES (?, ?, ?, ?, now() + interval '25 seconds') ON CONFLICT DO NOTHING
                """, session, conversationId, user, body.video());
        if (inserted == 0) throw busy();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(new Joined(session, peers, turn.currentIceConfig().iceServers()));
    }

    @Transactional
    @PostMapping("/poll")
    public Updates poll(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId,
                        @Valid @RequestBody Poll body) {
        UUID user = principal.userId();
        requireMember(conversationId, user);
        if (db.update("""
                UPDATE group_call_sessions SET expires_at=now()+interval '25 seconds'
                WHERE conversation_id=? AND user_id=? AND id=? AND expires_at>now()
                """, conversationId, user, body.sessionId()) != 1) throw missing();
        db.update("DELETE FROM group_call_signals WHERE recipient=? AND seq<=?", body.sessionId(), body.after());
        List<Peer> peers = peers(conversationId, user);
        List<Signal> signals = db.query("""
                SELECT seq, sender, payload FROM group_call_signals
                WHERE recipient=? AND seq>? AND expires_at>now() ORDER BY seq LIMIT 64
                """, (rs, i) -> new Signal(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3)),
                body.sessionId(), body.after());
        return new Updates(peers, signals.stream()
                .filter(s -> peers.stream().anyMatch(p -> p.sessionId().equals(s.from()))).toList());
    }

    @Transactional
    @PostMapping("/signal")
    public ResponseEntity<Void> signal(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID conversationId, @Valid @RequestBody Send body) {
        UUID user = principal.userId();
        requireMember(conversationId, user);
        if (body.payload().indexOf(0) >= 0) throw GroupInfoController.invalid();
        // Lock the mailbox before allocating a sequence. Two writers must not commit in reverse order.
        Boolean allowed = db.query("""
                SELECT true FROM group_call_sessions src JOIN group_call_sessions dst
                    ON src.conversation_id=dst.conversation_id AND src.id<>dst.id
                WHERE src.id=? AND src.conversation_id=? AND src.user_id=? AND src.expires_at>now()
                    AND dst.id=? AND dst.expires_at>now()
                    AND NOT EXISTS (SELECT 1 FROM user_blocks b
                        WHERE (b.blocker_id=src.user_id AND b.blocked_id=dst.user_id)
                           OR (b.blocker_id=dst.user_id AND b.blocked_id=src.user_id))
                FOR NO KEY UPDATE OF dst
                """, rs -> { return rs.next(); }, body.sessionId(), conversationId, user, body.to());
        if (!Boolean.TRUE.equals(allowed)) throw missing();
        if (db.queryForObject("""
                SELECT count(*)>=128 OR coalesce(sum(octet_length(payload)),0)+?>1048576
                FROM group_call_signals WHERE recipient=? AND expires_at>now()
                """, Boolean.class, body.payload().getBytes(java.nio.charset.StandardCharsets.UTF_8).length, body.to())) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Call mailbox is full");
        }
        db.update("INSERT INTO group_call_signals (sender, recipient, payload) VALUES (?, ?, ?)",
                body.sessionId(), body.to(), body.payload());
        return ResponseEntity.noContent().build();
    }

    @Transactional
    @PostMapping("/leave")
    public ResponseEntity<Void> leave(@AuthenticationPrincipal JwtPrincipal principal,
                                      @PathVariable UUID conversationId, @Valid @RequestBody Leave body) {
        requireMember(conversationId, principal.userId());
        db.update("DELETE FROM group_call_sessions WHERE id=? AND user_id=? AND conversation_id=?",
                body.sessionId(), principal.userId(), conversationId);
        return ResponseEntity.noContent().build();
    }

    private void requireMember(UUID group, UUID user) {
        if (!Boolean.TRUE.equals(db.query("""
                SELECT 1 FROM conversation_members m JOIN conversations c ON c.id=m.conversation_id
                WHERE m.user_id=? AND c.id=? AND c.type='GROUP' FOR KEY SHARE OF m
                """, rs -> { return rs.next(); }, user, group))) throw notMember();
    }

    private List<Peer> peers(UUID group, UUID user) {
        return db.query("""
                SELECT s.id,u.display_name,s.video FROM group_call_sessions s JOIN users u ON s.user_id=u.id
                WHERE s.conversation_id=? AND s.user_id<>? AND s.expires_at>now() AND u.deleted_at IS NULL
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
        db.update("DELETE FROM group_call_sessions WHERE expires_at<=now()");
        db.update("DELETE FROM group_call_signals WHERE expires_at<=now()");
    }

    private static ApiException busy() {
        return ApiException.of(ApiErrorCode.CALL_STATE_INVALID, "Group call unavailable");
    }

    private static ApiException missing() {
        return ApiException.of(ApiErrorCode.CALL_NOT_FOUND, "Call session not found");
    }
}
