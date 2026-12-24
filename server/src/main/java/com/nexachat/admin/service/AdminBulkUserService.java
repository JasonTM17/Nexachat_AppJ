package com.nexachat.admin.service;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.event.AccessTokenValidityChangedEvent;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.nexachat.admin.event.UserAccountSuspendedEvent;
import com.nexachat.admin.support.AdminText;
import com.nexachat.admin.support.AdminUserNoticeText;
/**
 * Bulk account moderation for staff ({@code POST /api/v1/admin/users/bulk}).
 *
 * <p>Contract:
 * <ul>
 *   <li>{@code action} is one of {@code SUSPEND|UNSUSPEND|WARN|REVOKE_SESSIONS};</li>
 *   <li>{@code userIds} holds 1..50 unique, non-null UUIDs (duplicates are
 *       rejected with 400 VALIDATION_FAILED);</li>
 *   <li>{@code reason} follows the single-target rules: required (1..500) for
 *       {@code SUSPEND} and {@code WARN}, optional (max 500) for the other
 *       two; NUL bytes are rejected for every action;</li>
 *   <li>actor state and every target row are locked in canonical UUID order
 *       (plus the admin row set when a suspension may touch an ADMIN), all in
 *       one transaction. Expected per-target guard failures (self, unknown or
 *       deleted target, moderator-over-staff, last-admin) become per-target
 *       error entries with a denial audit row instead of aborting the batch;
 *       unexpected failures roll the whole transaction back;</li>
 *   <li>each successful target writes its own audit row in the same
 *       transaction; every row (success and denial) carries the same
 *       {@code bulkId} correlation id in {@code detail}.</li>
 * </ul>
 */
@Service
public class AdminBulkUserService {

    public static final int MAX_TARGETS = 50;
    static final long BULK_PER_MINUTE = 10;

    private final JdbcTemplate jdbcTemplate;
    private final UserRepository userRepository;
    private final TokenService tokenService;
    private final AccessTokenRevocationService accessTokenRevocationService;
    private final StompRevocationFence revocationFence;
    private final AdminAuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final QuotaStore limits;

    public AdminBulkUserService(JdbcTemplate jdbcTemplate,
                                UserRepository userRepository,
                                TokenService tokenService,
                                AccessTokenRevocationService accessTokenRevocationService,
                                StompRevocationFence revocationFence,
                                AdminAuditService auditService,
                                ApplicationEventPublisher eventPublisher,
                                QuotaStore limits) {
        this.jdbcTemplate = jdbcTemplate;
        this.userRepository = userRepository;
        this.tokenService = tokenService;
        this.accessTokenRevocationService = accessTokenRevocationService;
        this.revocationFence = revocationFence;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.limits = limits;
    }

    public enum BulkAction {
        SUSPEND, UNSUSPEND, WARN, REVOKE_SESSIONS
    }

    public record BulkItemResult(UUID userId, boolean success, String code, String message,
                                 UUID noticeId) {
    }

    public record BulkResult(String bulkId, String action, int total, int succeeded, int failed,
                             List<BulkItemResult> results) {
    }

    @Transactional
    public BulkResult bulk(String rawAction, List<UUID> userIds, String rawReason,
                           UUID actorId, User.Role actorRole, String ip) {
        return bulk(rawAction, userIds, rawReason, null, null, actorId, actorRole, ip);
    }

    /**
     * Bulk moderation with optional warning presentation fields: {@code category}
     * ({@code ACCOUNT|MESSAGE}, default {@code ACCOUNT}) and a user-facing
     * {@code message} for {@code WARN}; both are rejected for other actions.
     */
    @Transactional
    public BulkResult bulk(String rawAction, List<UUID> userIds, String rawReason,
                           String rawCategory, String rawMessage,
                           UUID actorId, User.Role actorRole, String ip) {
        BulkAction action = parseAction(rawAction);
        List<UUID> targets = validateTargets(userIds);
        String reason = validateReason(action, rawReason);
        String category = null;
        String userMessage = null;
        if (action == BulkAction.WARN) {
            userMessage = AdminUserNoticeText.optionalMessage(rawMessage);
            category = AdminUserNoticeText.resolveCategory(rawCategory, null);
        } else if ((rawCategory != null && !rawCategory.isBlank())
                || (rawMessage != null && !rawMessage.isBlank())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "category and message apply only to WARN");
        }
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (actorRole != User.Role.ADMIN && actorRole != User.Role.MODERATOR) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        RateLimitService.Consumption consumption = limits.tryConsume(
                "user-bulk:" + actorId, BULK_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many bulk moderation requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }

        List<UUID> sortedTargets = targets.stream().sorted().toList();
        // The STOMP write fence is taken before any user row lock, matching the
        // single-target suspend/revoke order.
        if (action == BulkAction.SUSPEND || action == BulkAction.REVOKE_SESSIONS) {
            for (UUID targetId : sortedTargets) {
                revocationFence.holdWriteUntilTransactionCompletion(targetId);
            }
        }

        // Only a suspension can hit the last-admin invariant. Size the lock set
        // from an unlocked pre-read; the authoritative role is re-checked under
        // the lock and fails closed when the pre-read missed an ADMIN target.
        int activeAdmins = -1;
        if (action == BulkAction.SUSPEND && hasAdminTarget(sortedTargets)) {
            activeAdmins = lockAdminSetAndCount(actorId, sortedTargets);
        }

        Set<UUID> lockIds = new LinkedHashSet<>();
        lockIds.add(actorId);
        lockIds.addAll(targets);
        List<UUID> sortedLockIds = lockIds.stream().sorted().toList();
        List<User> locked = userRepository.findActiveUsersByIdsForUpdate(sortedLockIds);
        Map<UUID, User> lockedById = new LinkedHashMap<>();
        for (User user : locked) {
            lockedById.put(user.getId(), user);
        }

        User actor = lockedById.get(actorId);
        if (actor == null) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        if (actor.isSuspended()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Account is suspended");
        }
        if (actor.getRole() != User.Role.ADMIN && actor.getRole() != User.Role.MODERATOR) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        User.Role effectiveActorRole = actor.getRole();

        String bulkId = UUID.randomUUID().toString();
        String actionName = auditAction(action);
        List<BulkItemResult> results = new ArrayList<>(targets.size());
        int succeeded = 0;
        int failed = 0;
        int remainingAdmins = activeAdmins;

        for (UUID targetId : targets) {
            if (targetId.equals(actorId)) {
                results.add(deny(actorId, bulkId, action, actionName, reason, targetId,
                        ApiErrorCode.FORBIDDEN,
                        "You cannot perform this action on yourself", "self-action",
                        effectiveActorRole, targets.size(), ip));
                failed++;
                continue;
            }
            User target = lockedById.get(targetId);
            if (target == null) {
                results.add(deny(actorId, bulkId, action, actionName, reason, targetId,
                        ApiErrorCode.USER_NOT_FOUND,
                        "User not found", "user-not-found", effectiveActorRole, targets.size(), ip));
                failed++;
                continue;
            }
            if (effectiveActorRole == User.Role.MODERATOR && target.getRole() != User.Role.USER) {
                results.add(deny(actorId, bulkId, action, actionName, reason, targetId,
                        ApiErrorCode.NOT_ADMIN,
                        "Admin role required for staff accounts", "staff-target",
                        effectiveActorRole, targets.size(), ip));
                failed++;
                continue;
            }
            if (action == BulkAction.SUSPEND && target.getRole() == User.Role.ADMIN
                    && (remainingAdmins < 0
                    || (!target.isSuspended() && remainingAdmins <= 1))) {
                results.add(deny(actorId, bulkId, action, actionName, reason, targetId,
                        ApiErrorCode.LAST_ADMIN,
                        "Cannot suspend the last admin", "last-admin",
                        effectiveActorRole, targets.size(), ip));
                failed++;
                continue;
            }

            boolean wasSuspended = target.isSuspended();
            UUID noticeId = applyTarget(action, target, reason, actorId, bulkId, actionName,
                    effectiveActorRole, targets.size(), ip, category, userMessage);
            // activeAdmins counts only non-suspended admins; re-suspending an
            // already-suspended admin must not consume another active slot.
            if (action == BulkAction.SUSPEND && target.getRole() == User.Role.ADMIN
                    && !wasSuspended) {
                remainingAdmins--;
            }
            results.add(new BulkItemResult(targetId, true, null, null, noticeId));
            succeeded++;
        }
        return new BulkResult(bulkId, action.name(), targets.size(), succeeded, failed,
                List.copyOf(results));
    }

    private UUID applyTarget(BulkAction action, User target, String reason, UUID actorId,
                             String bulkId, String actionName, User.Role actorRole, int bulkSize,
                             String ip, String category, String userMessage) {
        UUID targetId = target.getId();
        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("phone", maskPhone(target));
        auditDetail.put("bulkId", bulkId);
        auditDetail.put("bulkAction", action.name());
        auditDetail.put("bulkSize", bulkSize);
        switch (action) {
            case SUSPEND -> {
                if (!target.isSuspended()) {
                    target.suspend(Instant.now(), reason, actorId);
                    userRepository.save(target);
                    tokenService.revokeAllForUser(targetId);
                    accessTokenRevocationService.revoke(targetId);
                    eventPublisher.publishEvent(new UserAccountSuspendedEvent(targetId));
                } else {
                    target.suspend(target.getSuspendedAt(), reason, actorId);
                    userRepository.save(target);
                }
                auditService.record(actorId, actorRole, "USER_SUSPEND", "user", targetId.toString(),
                        reason, auditDetail, ip);
                return null;
            }
            case UNSUSPEND -> {
                if (target.isSuspended()) {
                    target.unsuspend();
                    userRepository.save(target);
                    eventPublisher.publishEvent(new AccessTokenValidityChangedEvent(targetId));
                }
                auditService.record(actorId, actorRole, "USER_UNSUSPEND", "user", targetId.toString(),
                        reason, auditDetail, ip);
                return null;
            }
            case REVOKE_SESSIONS -> {
                tokenService.revokeAllForUser(targetId);
                accessTokenRevocationService.revoke(targetId);
                auditService.record(actorId, actorRole, "USER_REVOKE_SESSIONS", "user",
                        targetId.toString(), reason, auditDetail, ip);
                return null;
            }
            case WARN -> {
                String storedBody = AdminUserNoticeText.canonicalBody(category, userMessage);
                UUID noticeId = jdbcTemplate.queryForObject("""
                        INSERT INTO user_notices
                            (user_id, alert_id, kind, body, created_by, category, user_message)
                        VALUES (?, NULL, 'WARNING', ?, ?, ?, ?) RETURNING id
                        """, UUID.class, targetId, storedBody, actorId, category, userMessage);
                auditDetail.put("noticeId", String.valueOf(noticeId));
                auditDetail.put("category", category);
                auditService.record(actorId, actorRole, "USER_WARN", "user", targetId.toString(),
                        reason, auditDetail, ip);
                return noticeId;
            }
            default -> throw new IllegalStateException("Unhandled bulk action " + action);
        }
    }

    /**
     * Pre-lock check used by the controller to require step-up before a bulk
     * suspension that targets any staff account (mirroring single-target
     * suspend). Malformed lists are left to {@link #bulk} validation.
     */
    public boolean requiresSuspendStepUp(List<UUID> userIds, UUID actorId) {
        if (userIds == null || userIds.isEmpty() || userIds.size() > MAX_TARGETS) {
            return false;
        }
        Set<UUID> candidates = new LinkedHashSet<>();
        for (UUID id : userIds) {
            if (id != null && !id.equals(actorId)) {
                candidates.add(id);
            }
        }
        if (candidates.isEmpty()) {
            return false;
        }
        String placeholders = String.join(", ", Collections.nCopies(candidates.size(), "?"));
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE id IN (" + placeholders + ") "
                        + "AND role <> 'USER' AND deleted_at IS NULL)",
                Boolean.class, candidates.toArray()));
    }

    private BulkItemResult deny(UUID actorId, String bulkId, BulkAction action, String actionName,
                                String reason, UUID targetId, ApiErrorCode code, String message,
                                String denial, User.Role actorRole, int bulkSize, String ip) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("denied", denial);
        detail.put("bulkId", bulkId);
        detail.put("bulkAction", action.name());
        detail.put("bulkSize", bulkSize);
        // Joins the caller's transaction: expected per-target failures do not
        // abort the batch, and audit rows for denials commit with the summary.
        auditService.record(actorId, actorRole, actionName, "user", targetId.toString(),
                reason, detail, ip);
        return new BulkItemResult(targetId, false, code.getCode(), message, null);
    }

    private boolean hasAdminTarget(List<UUID> targets) {
        String placeholders = String.join(", ", Collections.nCopies(targets.size(), "?"));
        List<UUID> admins = jdbcTemplate.queryForList(
                "SELECT id FROM users WHERE id IN (" + placeholders + ") "
                        + "AND role = 'ADMIN' AND deleted_at IS NULL",
                UUID.class, targets.toArray());
        return !admins.isEmpty();
    }

    /**
     * Locks every non-deleted admin row plus the actor and targets in canonical
     * id order and returns the active-admin count, mirroring the single-target
     * suspend guard.
     */
    private int lockAdminSetAndCount(UUID actorId, List<UUID> targets) {
        Set<UUID> ids = new LinkedHashSet<>();
        ids.add(actorId);
        ids.addAll(targets);
        List<UUID> sorted = ids.stream().sorted().toList();
        String placeholders = String.join(", ", Collections.nCopies(sorted.size(), "?"));
        List<Boolean> flags = jdbcTemplate.query("""
                        SELECT (role = 'ADMIN' AND suspended_at IS NULL) AS active_admin
                        FROM users
                        WHERE deleted_at IS NULL AND (role = 'ADMIN' OR id IN ("""
                        + placeholders + """
                        ))
                        ORDER BY id
                        FOR UPDATE
                        """,
                (rs, rowNum) -> rs.getBoolean("active_admin"), sorted.toArray());
        int active = 0;
        for (Boolean flag : flags) {
            if (Boolean.TRUE.equals(flag)) {
                active++;
            }
        }
        return active;
    }

    private static BulkAction parseAction(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "action is required");
        }
        try {
            return BulkAction.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "action must be SUSPEND, UNSUSPEND, WARN or REVOKE_SESSIONS");
        }
    }

    private static List<UUID> validateTargets(List<UUID> userIds) {
        if (userIds == null || userIds.isEmpty() || userIds.size() > MAX_TARGETS) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "userIds must contain between 1 and " + MAX_TARGETS + " unique user ids");
        }
        Set<UUID> seen = new HashSet<>();
        for (UUID id : userIds) {
            if (id == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "userIds must not contain null");
            }
            if (!seen.add(id)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "userIds must not contain duplicates");
            }
        }
        return List.copyOf(userIds);
    }

    private static String validateReason(BulkAction action, String rawReason) {
        AdminText.rejectNul(rawReason, "reason");
        boolean required = action == BulkAction.SUSPEND || action == BulkAction.WARN;
        if (rawReason == null) {
            if (required) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "A reason between 1 and 500 characters is required");
            }
            return null;
        }
        String trimmed = rawReason.trim();
        if (trimmed.length() > 500 || (required && trimmed.isEmpty())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String auditAction(BulkAction action) {
        return switch (action) {
            case SUSPEND -> "USER_SUSPEND";
            case UNSUSPEND -> "USER_UNSUSPEND";
            case WARN -> "USER_WARN";
            case REVOKE_SESSIONS -> "USER_REVOKE_SESSIONS";
        };
    }

    private static String maskPhone(User user) {
        String phone = user.getPhone();
        if (phone == null || phone.length() < 5) {
            return "";
        }
        return phone.substring(0, 4) + "***" + phone.substring(phone.length() - 2);
    }
}
