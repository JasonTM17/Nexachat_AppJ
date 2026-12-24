package com.nexachat.admin.service;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
/**
 * ADMIN-only investigation surface for an account's active refresh-token
 * sessions (the rows behind {@code users.sessionCount}). Only public session
 * metadata is returned - never token hashes, replay ciphertext, or raw tokens.
 *
 * <p>Every read is purpose-bound, rate-limited, audited and serialized behind
 * a live ADMIN role check so a cached authority on another node cannot read or
 * revoke sessions after demotion or suspension. Revoking one session marks its
 * refresh token dead and stamps the owner's access-token cutoff so access is
 * lost immediately; other sessions refresh transparently with their own
 * refresh tokens.
 */
@Service
public class AdminUserSessionService {

    public static final String PURPOSE = "FRAUD|IMPERSONATION|HARASSMENT|SECURITY";
    private static final int MAX_SESSIONS = 100;
    private static final long LIST_PER_MINUTE = 30;
    private static final long REVOKE_PER_MINUTE = 10;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final UserRepository userRepository;
    private final AccessTokenRevocationService accessTokenRevocationService;
    private final StompRevocationFence revocationFence;
    private final AdminAuthorityService authority;

    public AdminUserSessionService(JdbcTemplate jdbc,
                                   AdminAuditService audit,
                                   QuotaStore limits,
                                   UserRepository userRepository,
                                   AccessTokenRevocationService accessTokenRevocationService,
                                   StompRevocationFence revocationFence,
                                   AdminAuthorityService authority) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
        this.userRepository = userRepository;
        this.accessTokenRevocationService = accessTokenRevocationService;
        this.revocationFence = revocationFence;
        this.authority = authority;
    }

    public record SessionItem(UUID id, String deviceLabel, Instant createdAt, Instant expiresAt) {
    }

    private record SessionRow(UUID id, Instant revokedAt, Instant expiresAt,
                              UUID replacedBy, boolean active) {
    }

    @Transactional
    public List<SessionItem> list(UUID actorId, UUID userId, String purpose, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        String cleanPurpose = requirePurpose(purpose);
        consume("user-sessions:" + actorId, LIST_PER_MINUTE, "Too many session requests");
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)", Boolean.class, userId))) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        audit.record(actorId, liveRole, "USER_SESSIONS_VIEW", "USER",
                userId.toString(), cleanPurpose, Map.of("activeOnly", true), ip);
        return jdbc.query("""
                SELECT id, device_label, created_at, expires_at
                FROM refresh_tokens
                WHERE user_id = ? AND revoked_at IS NULL AND expires_at > now()
                ORDER BY created_at DESC, id
                LIMIT ?
                """, (rs, row) -> new SessionItem(
                rs.getObject("id", UUID.class),
                rs.getString("device_label"),
                instant(rs, "created_at"),
                instant(rs, "expires_at")), userId, MAX_SESSIONS);
    }

    @Transactional
    public void revoke(UUID actorId, UUID userId, UUID sessionId, String purpose,
                       String reason, String ip) {
        requireLiveAdmin(actorId);
        String cleanPurpose = requirePurpose(purpose);
        String cleanReason = requireReason(reason);
        consume("user-session-revoke:" + actorId, REVOKE_PER_MINUTE,
                "Too many session revocations");
        // Take the STOMP write fence before the user row lock: a concurrent
        // STOMP handler holds a stripe read lease while waiting for that row,
        // and accessTokenRevocationService.revoke() also needs the write fence.
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        // Authoritative live-admin check under lock, in canonical UUID order
        // with the target account, before locking refresh_tokens.
        User.Role liveRole = authority.lockActiveStaffWithUser(
                actorId, userId, true, User.Role.ADMIN);
        // Lock canonical parent order: users before refresh_tokens, matching TokenService.
        User target = userRepository.findByIdForUpdate(userId)
                .filter(user -> user.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        SessionRow session = lockSession(sessionId, userId);
        if (session == null) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Session not found");
        }
        // A listed id may have rotated while the operator was looking at the
        // drawer: the displayed row is then revoked with replaced_by pointing
        // at the live successor. Follow the chain under row locks so "Sign out
        // session" ends the actual live login instead of returning a no-op.
        UUID requestedId = sessionId;
        Set<UUID> seen = new HashSet<>();
        seen.add(session.id());
        while (session.revokedAt() != null && session.replacedBy() != null
                && seen.add(session.replacedBy())) {
            SessionRow successor = lockSession(session.replacedBy(), userId);
            if (successor == null) {
                break;
            }
            session = successor;
        }
        UUID effectiveId = session.id();
        boolean changed = session.revokedAt() == null;
        boolean wasActive = changed && session.active();
        if (changed) {
            jdbc.update("""
                    UPDATE refresh_tokens SET revoked_at = now()
                    WHERE id = ? AND user_id = ? AND revoked_at IS NULL
                    """, effectiveId, userId);
            if (wasActive) {
                // Immediate sign-out: invalidates access tokens already issued in
                // this session (and every other session refreshes transparently).
                accessTokenRevocationService.revoke(target.getId());
            }
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("sessionId", effectiveId.toString());
        if (!effectiveId.equals(requestedId)) {
            detail.put("requestedSessionId", requestedId.toString());
        }
        detail.put("wasActive", wasActive);
        detail.put("accessTokensInvalidated", wasActive);
        detail.put("purpose", cleanPurpose);
        audit.record(actorId, liveRole, "USER_SESSION_REVOKE", "USER",
                userId.toString(), cleanReason, detail, ip);
    }

    private SessionRow lockSession(UUID id, UUID userId) {
        List<SessionRow> rows = jdbc.query("""
                SELECT id, revoked_at, expires_at, replaced_by,
                       (revoked_at IS NULL AND expires_at > now()) AS active
                FROM refresh_tokens
                WHERE id = ? AND user_id = ? FOR UPDATE
                """, (rs, row) -> new SessionRow(
                rs.getObject("id", UUID.class),
                instant(rs, "revoked_at"),
                instant(rs, "expires_at"),
                rs.getObject("replaced_by", UUID.class),
                rs.getBoolean("active")), id, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void requireLiveAdmin(UUID actorId) {
        if (actorId == null || !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM users
                               WHERE id = ? AND role = 'ADMIN'
                                 AND suspended_at IS NULL AND deleted_at IS NULL)
                """, Boolean.class, actorId))) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
    }



    private void consume(String bucket, long capacity, String message) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                bucket, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static String requirePurpose(String raw) {
        if (raw == null || !raw.matches(PURPOSE)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "purpose must be FRAUD, IMPERSONATION, HARASSMENT or SECURITY");
        }
        return raw;
    }

    private static String requireReason(String raw) {
        if (raw == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        String clean = raw.strip();
        if (clean.isEmpty() || clean.length() > 500 || clean.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        return clean;
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
