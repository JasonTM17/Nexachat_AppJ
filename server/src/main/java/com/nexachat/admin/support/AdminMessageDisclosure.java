package com.nexachat.admin.support;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.summary.support.SafetyConsentLock;
import com.nexachat.user.model.UserAuthValidity;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/**
 * Shared plaintext-disclosure gate for staff message investigations. Used by
 * both the per-sender message monitor and the report evidence view so both
 * paths enforce the same live-admin, non-E2EE, consent/opt-out, recall,
 * expiry, peer-suppressed and type protections.
 */
public final class AdminMessageDisclosure {

    private static final String STATE = """
            CASE
              WHEN m.deleted_at IS NOT NULL THEN 'REMOVED'
              WHEN m.expires_at <= clock_timestamp() THEN 'EXPIRED'
              WHEN c.e2ee_enabled OR m.encryption IS NOT NULL THEN 'ENCRYPTED'
              WHEN m.type <> 'TEXT' OR m.content IS NULL OR m.peer_suppressed
                OR EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                    WHERE o.conversation_id=m.conversation_id AND o.user_id=m.sender_id)
                THEN 'PROTECTED'
              ELSE 'AVAILABLE'
            END
            """;
    private static final String SOURCE = """
            FROM messages m JOIN conversations c ON c.id=m.conversation_id
            JOIN users u ON u.id=m.sender_id
            WHERE m.sender_id=? AND u.deleted_at IS NULL AND m.type <> 'SYSTEM'
            """;

    private AdminMessageDisclosure() {
    }

    public record Body(String content, Instant expiresAt) {
    }

    /**
     * Live ADMIN re-check inside the transaction. Locks the administrator row
     * FOR SHARE (fresh READ COMMITTED snapshot, matching the user -> message
     * lock order) and re-validates the access token version/expiry so a
     * concurrent demotion, suspension or revocation wins over the JWT cache.
     */
    public static boolean isLiveAdmin(JdbcTemplate jdbc, JwtPrincipal principal) {
        if (principal == null) {
            return false;
        }
        List<Boolean> valid = jdbc.query("""
                SELECT tokens_valid_after, access_token_version FROM users WHERE id=? AND role='ADMIN'
                  AND suspended_at IS NULL AND deleted_at IS NULL FOR SHARE
                """, (rs, i) -> UserAuthValidity.matchesAccessToken(principal.issuedAt(),
                        principal.accessTokenVersion(), rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant(),
                        rs.getLong(2)), principal.userId());
        return !valid.isEmpty() && valid.getFirst() && principal.expiresAt() != null
                && principal.expiresAt().isAfter(Instant.now());
    }

    /**
     * Returns the current plaintext body of {@code message} sent by
     * {@code sender} only when every disclosure protection allows it. Callers
     * must be inside a transaction: the shared consent lock and FOR SHARE row
     * locks are transaction-scoped, and the final SELECT gets a fresh snapshot.
     */
    public static List<Body> eligibleBody(JdbcTemplate jdbc, UUID sender, UUID message) {
        List<UUID> chats = jdbc.queryForList(
                "SELECT conversation_id FROM messages WHERE id=? AND sender_id=?", UUID.class, message, sender);
        if (chats.isEmpty() || !SafetyConsentLock.tryScan(jdbc, chats.getFirst(), sender)) {
            return List.of();
        }
        UUID chat = chats.getFirst();
        // Preserve user -> conversation -> message lock order. The separate final SELECT
        // gets a fresh snapshot, including opt-outs, recalls and time spent waiting.
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? AND deleted_at IS NULL FOR SHARE",
                UUID.class, sender).isEmpty()
                || jdbc.queryForList("SELECT id FROM conversations WHERE id=? AND NOT e2ee_enabled FOR SHARE",
                        UUID.class, chat).isEmpty()
                || jdbc.queryForList("SELECT id FROM messages WHERE id=? AND conversation_id=? AND sender_id=? FOR SHARE",
                        UUID.class, message, chat, sender).isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT m.content, m.expires_at " + SOURCE +
                        " AND m.id=? AND m.conversation_id=? AND (" + STATE + ")='AVAILABLE'",
                (rs, i) -> new Body(rs.getString(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant()), sender, message, chat);
    }
}
