package com.nexachat.admin.service;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.event.AccessTokenValidityChangedEvent;
import com.nexachat.auth.service.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.event.UserAccountSuspendedEvent;
import com.nexachat.admin.support.AdminText;
import com.nexachat.admin.support.AdminUserNoticeText;
/**
 * Account administration: filtered user listing, per-account detail counters
 * and the destructive lifecycle actions (suspend / unsuspend / revoke
 * sessions / role change / warn).
 *
 * <p>Guards baked in here rather than the controller so every caller gets the
 * same contract:
 * <ul>
 *   <li>an administrator can never act destructively on their own account;</li>
 *   <li>a MODERATOR may only act on plain USER accounts — staff accounts
 *       require an ADMIN actor;</li>
 *   <li>the last ADMIN can never be demoted;</li>
 *   <li>suspension revokes every refresh token and stamps the access-token
 *       cutoff through {@link AccessTokenRevocationService}, so the account
 *       is locked out of login, refresh, existing tokens, WebSocket and send.</li>
 * </ul>
 */
@Service
public class AdminUserService {

    private static final int MAX_PAGE_SIZE = 100;

    private final JdbcTemplate jdbcTemplate;
    private final UserRepository userRepository;
    private final TokenService tokenService;
    private final AccessTokenRevocationService accessTokenRevocationService;
    private final StompRevocationFence revocationFence;
    private final AdminAuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public AdminUserService(JdbcTemplate jdbcTemplate,
                            UserRepository userRepository,
                            TokenService tokenService,
                            AccessTokenRevocationService accessTokenRevocationService,
                            StompRevocationFence revocationFence,
                            AdminAuditService auditService,
                            ApplicationEventPublisher eventPublisher) {
        this(jdbcTemplate, userRepository, tokenService, accessTokenRevocationService,
                revocationFence, auditService, eventPublisher, null);
    }

    @Autowired
    public AdminUserService(JdbcTemplate jdbcTemplate,
                            UserRepository userRepository,
                            TokenService tokenService,
                            AccessTokenRevocationService accessTokenRevocationService,
                            StompRevocationFence revocationFence,
                            AdminAuditService auditService,
                            ApplicationEventPublisher eventPublisher,
                            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.userRepository = userRepository;
        this.tokenService = tokenService;
        this.accessTokenRevocationService = accessTokenRevocationService;
        this.revocationFence = revocationFence;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.transactionManagerProvider = transactionManagerProvider;
    }

    /** List row: profile + lifecycle flags. */
    public record UserSummary(UUID id, String phone, String displayName, String avatarUrl,
                              String email, String role, Instant suspendedAt,
                              String suspendedReason, Instant createdAt, Instant lastSeenAt,
                              Instant deletedAt) {
    }

    /** Detail adds the activity counters the drawer shows. */
    public record UserDetail(UserSummary user, long deviceCount, long sessionCount,
                             long conversationCount, long alertCount, long e2eeDeviceCount) {
        public UserDetail(UserSummary user, long deviceCount, long sessionCount,
                          long conversationCount, long alertCount) {
            this(user, deviceCount, sessionCount, conversationCount, alertCount, 0L);
        }
    }

    /** Caller-facing notice row for the warn-user drawer. */
    public record NoticeResult(UUID id, String kind, String body, Instant createdAt,
                               String category, boolean custom) {
        public NoticeResult(UUID id, String kind, String body, Instant createdAt) {
            this(id, kind, body, createdAt, AdminUserNoticeText.CATEGORY_ACCOUNT, false);
        }
    }

    /** Staff view of a moderation notice, including delivery/read state. */
    public record Notice(UUID id, String kind, String body, UUID alertId,
                         UUID createdBy, String createdByName, Instant createdAt,
                         Instant readAt, String category, boolean custom) {
    }

    /**
     * Paginated account list. {@code status} is {@code active|suspended|deleted};
     * {@code search} is a LIKE-escaped substring on phone, display name or email.
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<UserSummary> list(String search, String status, String role,
                                                    Instant createdFrom, Instant createdTo,
                                                    int page, int size) {
        AdminText.rejectNul(search, "search");
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "createdFrom must not be after createdTo");
        }
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> params = new ArrayList<>();
        if (search != null && !search.isBlank()) {
            where.append("""
                     AND (phone ILIKE ? ESCAPE '\\'
                       OR display_name ILIKE ? ESCAPE '\\'
                       OR email ILIKE ? ESCAPE '\\')
                    """);
            String pattern = "%" + escapeLike(search.trim()) + "%";
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }
        if (status != null && !status.isBlank()) {
            switch (status.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "active" -> where.append(" AND deleted_at IS NULL AND suspended_at IS NULL");
                case "suspended" -> where.append(" AND deleted_at IS NULL AND suspended_at IS NOT NULL");
                case "deleted" -> where.append(" AND deleted_at IS NOT NULL");
                default -> throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown status filter");
            }
        }
        if (role != null && !role.isBlank()) {
            where.append(" AND role = ?");
            params.add(parseRole(role).name());
        }
        if (createdFrom != null) {
            where.append(" AND created_at >= ?");
            params.add(OffsetDateTime.ofInstant(createdFrom, ZoneOffset.UTC));
        }
        if (createdTo != null) {
            where.append(" AND created_at <= ?");
            params.add(OffsetDateTime.ofInstant(createdTo, ZoneOffset.UTC));
        }
        Long total = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM users" + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((long) safePage * safeSize);
        List<UserSummary> items = jdbcTemplate.query("""
                        SELECT id, phone, display_name, avatar_url, email, role,
                               suspended_at, suspended_reason, created_at, last_seen_at, deleted_at
                        FROM users""" + where + """
                         ORDER BY created_at DESC, id LIMIT ? OFFSET ?
                        """,
                this::mapSummary, pageParams.toArray());
        long totalCount = total == null ? 0 : total;
        return new AdminAuditService.Page<>(items, safePage, safeSize, totalCount,
                (long) (safePage + 1) * safeSize < totalCount);
    }

    /** Scheduled-deletion view: tombstoned accounts, newest first, bounded. */
    @Transactional(readOnly = true)
    public List<UserSummary> deletedAccounts(int limit) {
        int capped = limit <= 0 ? 50 : Math.min(limit, 200);
        return jdbcTemplate.query("""
                        SELECT id, phone, display_name, avatar_url, email, role,
                               suspended_at, suspended_reason, created_at, last_seen_at, deleted_at
                        FROM users
                        WHERE deleted_at IS NOT NULL
                        ORDER BY deleted_at DESC, id
                        LIMIT ?
                        """,
                this::mapSummary, capped);
    }

    /** Profile plus the device/session/conversation/alert counters. */
    @Transactional(readOnly = true)
    public UserDetail detail(UUID userId) {
        UserSummary user = jdbcTemplate.query("""
                        SELECT id, phone, display_name, avatar_url, email, role,
                               suspended_at, suspended_reason, created_at, last_seen_at, deleted_at
                        FROM users WHERE id = ?
                        """,
                this::mapSummary, userId).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        long devices = count("SELECT count(*) FROM user_device_tokens WHERE user_id = ?", userId);
        long sessions = count(
                "SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL AND expires_at > now()",
                userId);
        long conversations = count(
                "SELECT count(*) FROM conversation_members WHERE user_id = ?", userId);
        long alerts = count("SELECT count(*) FROM message_alerts WHERE sender_id = ?", userId);
        long e2eeDevices = count(
                "SELECT count(*) FROM e2ee_devices WHERE user_id = ? AND revoked_at IS NULL", userId);
        return new UserDetail(user, devices, sessions, conversations, alerts, e2eeDevices);
    }

    /**
     * Staff-visible moderation notice history for one account (including
     * soft-deleted accounts, whose notices remain part of the moderation
     * record). Newest first; bounded page so a warn-heavy account cannot
     * amplify the drawer.
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<Notice> notices(UUID userId, int page, int size) {
        return notices(userId, page, size, null);
    }

    /**
     * Staff-visible notice page rendered in {@code lang} (when supplied) or
     * the target account's preferred language, falling back to English.
     * Internal audit reasons are never part of the notice body.
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<Notice> notices(UUID userId, int page, int size, String lang) {
        if (lang != null && !lang.isBlank()) {
            // Validate an explicit language before touching the target row.
            AdminUserNoticeText.resolveLanguage(lang, null, null);
        }
        List<String> preferences = jdbcTemplate.query(
                "SELECT COALESCE(translate_target_lang, '') FROM users WHERE id = ?",
                (rs, rowNum) -> rs.getString(1), userId);
        if (preferences.isEmpty()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        String resolvedLang = AdminUserNoticeText.resolveLanguage(lang, null,
                preferences.getFirst());
        int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(0, page);
        Long total = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_notices WHERE user_id = ?", Long.class, userId);
        List<Notice> items = jdbcTemplate.query("""
                        SELECT n.id, n.kind, n.body, n.alert_id, n.created_by,
                               cb.display_name AS created_by_name, n.created_at, n.read_at,
                               n.category, n.user_message
                        FROM user_notices n
                        LEFT JOIN users cb ON cb.id = n.created_by
                        WHERE n.user_id = ?
                        ORDER BY n.created_at DESC, n.id DESC
                        LIMIT ? OFFSET ?
                        """,
                (rs, rowNum) -> {
                    String storedBody = rs.getString("body");
                    String rawCategory = rs.getString("category");
                    String category = rawCategory == null
                            ? AdminUserNoticeText.CATEGORY_LEGACY : rawCategory;
                    String userMessage = rs.getString("user_message");
                    return new Notice(
                            rs.getObject("id", UUID.class),
                            rs.getString("kind"),
                            AdminUserNoticeText.render(storedBody, category, userMessage,
                                    resolvedLang),
                            rs.getObject("alert_id", UUID.class),
                            rs.getObject("created_by", UUID.class),
                            rs.getString("created_by_name"),
                            instant(rs, "created_at"),
                            instant(rs, "read_at"),
                            category,
                            userMessage != null);
                },
                userId, safeSize, (long) safePage * safeSize);
        long totalCount = total == null ? 0 : total;
        return new AdminAuditService.Page<>(items, safePage, safeSize, totalCount,
                (long) (safePage + 1) * safeSize < totalCount);
    }

    /**
     * Suspends the account: stamps the flag, revokes every refresh token and
     * stamps the access-token cutoff, all inside one transaction with the
     * STOMP write fence held until completion. Re-suspending is idempotent —
     * the stored reason is updated but no second revocation is needed.
     */
    @Transactional
    public void suspend(UUID targetId, String reason, UUID actorId, User.Role actorRole, String ip) {
        requireReason(reason);
        requireNonSelfIds(targetId, actorId);
        revocationFence.holdWriteUntilTransactionCompletion(targetId);
        // Lock the admin set only when the target can actually be an admin —
        // an unlocked pre-read sizes the lock set so plain-account suspends
        // never queue behind unrelated admin rows. Both actor and target are
        // included in the ORDER BY id lock set when lockedAdminCount runs, and
        // authoritative state for both is verified under the lock.
        int activeAdmins = isAdminTarget(targetId) ? lockedAdminCount(actorId, targetId) : -1;
        ActionContext ctx = requireActionableTarget(targetId, actorId, false);
        User actor = ctx.actor();
        User target = ctx.target();
        // The final administrator cannot lose their account — demotion has the
        // same guard, and suspension is the operational equivalent. When the
        // pre-read was stale (role became ADMIN between read and lock,
        // activeAdmins stays -1) the guard fails closed: the admin set was
        // never locked, so no count it yields can be trusted.
        if (target.getRole() == User.Role.ADMIN
                && (activeAdmins < 0 || (!target.isSuspended() && activeAdmins <= 1))) {
            denyAudit(actorId, actor.getRole(), "USER_SUSPEND", targetId, reason, ip, "last-admin");
            throw ApiException.of(ApiErrorCode.LAST_ADMIN, "Cannot suspend the last admin");
        }
        if (!target.isSuspended()) {
            target.suspend(Instant.now(), reason.trim(), actorId);
            userRepository.save(target);
            tokenService.revokeAllForUser(targetId);
            accessTokenRevocationService.revoke(targetId);
            eventPublisher.publishEvent(new UserAccountSuspendedEvent(targetId));
        } else {
            target.suspend(target.getSuspendedAt(), reason.trim(), actorId);
            userRepository.save(target);
        }
        auditService.record(actorId, actor.getRole(), "USER_SUSPEND", "user", targetId.toString(),
                reason.trim(), Map.of("phone", maskPhone(target)), ip);
    }

    @Transactional
    public void unsuspend(UUID targetId, String reason, UUID actorId, User.Role actorRole, String ip) {
        AdminText.rejectNul(reason, "reason");
        ActionContext ctx = requireActionableTarget(targetId, actorId, false);
        User target = ctx.target();
        if (target.isSuspended()) {
            target.unsuspend();
            userRepository.save(target);
            // Tokens stay valid; only the cached validity snapshot is stale.
            eventPublisher.publishEvent(new AccessTokenValidityChangedEvent(targetId));
        }
        auditService.record(actorId, ctx.actor().getRole(), "USER_UNSUSPEND", "user", targetId.toString(),
                reason == null ? null : reason.trim(), Map.of("phone", maskPhone(target)), ip);
    }

    /** Force-logout: every refresh token revoked plus the access-token cutoff. */
    @Transactional
    public void revokeSessions(UUID targetId, String reason, UUID actorId, User.Role actorRole, String ip) {
        AdminText.rejectNul(reason, "reason");
        requireNonSelfIds(targetId, actorId);
        revocationFence.holdWriteUntilTransactionCompletion(targetId);
        // SUPPORT may force-logout plain USER accounts only; staff targets stay ADMIN-only.
        ActionContext ctx = requireActionableTarget(targetId, actorId, true);
        User target = ctx.target();
        tokenService.revokeAllForUser(targetId);
        accessTokenRevocationService.revoke(targetId);
        auditService.record(actorId, ctx.actor().getRole(), "USER_REVOKE_SESSIONS", "user", targetId.toString(),
                reason == null ? null : reason.trim(), Map.of("phone", maskPhone(target)), ip);
    }

    /**
     * Cheap non-locking pre-validation used by the controller before redeeming
     * a {@code ROLE_CHANGE} step-up token: a missing/deleted target (404) or a
     * demotion of the last active admin (409, audited {@code last-admin}) is
     * refused before the single-use token is spent. {@link #changeRole}
     * re-validates every rule under the canonical user locks.
     */
    public void precheckRoleChange(UUID targetId, User.Role newRole, String reason,
                                   UUID actorId, User.Role actorRole, String ip) {
        if (targetId == null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (actorId != null && targetId.equals(actorId)) {
            denyAudit(actorId, actorRole, "USER_CHANGE_ROLE", targetId, reason, ip, "self-role-change");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "You cannot change your own role");
        }
        List<TargetRole> rows = jdbcTemplate.query("""
                SELECT role, suspended_at IS NOT NULL AS suspended, deleted_at IS NOT NULL AS deleted
                FROM users WHERE id = ?
                """, (rs, rowNum) -> new TargetRole(
                User.Role.valueOf(rs.getString(1)), rs.getBoolean(2), rs.getBoolean(3)), targetId);
        if (rows.isEmpty() || rows.getFirst().deleted()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        // Mirror changeRoleLocked: an already-suspended admin no longer holds an
        // active-admin slot, so demoting them does not hit the last-admin guard.
        if (newRole != null && newRole != User.Role.ADMIN
                && rows.getFirst().role() == User.Role.ADMIN && !rows.getFirst().suspended()) {
            Long activeAdmins = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM users
                    WHERE role = 'ADMIN' AND suspended_at IS NULL AND deleted_at IS NULL
                    """, Long.class);
            if (activeAdmins == null || activeAdmins <= 1) {
                denyAudit(actorId, actorRole, "USER_CHANGE_ROLE", targetId, reason, ip, "last-admin");
                throw ApiException.of(ApiErrorCode.LAST_ADMIN, "Cannot demote the last admin");
            }
        }
    }

    /**
     * Role change — ADMIN-only, never self, never the last remaining ADMIN.
     * The privilege change revokes sessions so a demoted or promoted account
     * re-authenticates under its new role.
     */
    public void changeRole(UUID targetId, User.Role newRole, String reason,
                           UUID actorId, User.Role actorRole, String ip) {
        if (actorRole != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        requireReason(reason);
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (targetId == null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (newRole == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown role");
        }
        if (targetId.equals(actorId)) {
            denyAudit(actorId, actorRole, "USER_CHANGE_ROLE", targetId, reason, ip,
                    "self-role-change");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "You cannot change your own role");
        }
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        Runnable work = () -> changeRoleLocked(targetId, newRole, reason, actorId, ip);
        if (txManager != null) {
            new TransactionTemplate(txManager).executeWithoutResult(status -> work.run());
        } else {
            work.run();
        }
    }

    private void changeRoleLocked(UUID targetId, User.Role newRole, String reason,
                                  UUID actorId, String ip) {
        revocationFence.holdWriteUntilTransactionCompletion(targetId);
        // Only a demotion can hit the last-admin invariant, and only an ADMIN
        // target needs the set locked first — the same unlocked pre-read and
        // under-lock re-validation as suspend. Including actorId and targetId
        // in lockedAdminCount keeps every lock acquisition in canonical id order.
        int activeAdmins = newRole != User.Role.ADMIN && isAdminTarget(targetId)
                ? lockedAdminCount(actorId, targetId) : -1;
        ActionContext ctx = lockActorAndTarget(actorId, targetId);
        User actor = ctx.actor();
        if (actor == null) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        if (actor.isSuspended()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Account is suspended");
        }
        if (actor.getRole() != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        User target = ctx.target();
        if (target == null || target.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (target.getRole() == User.Role.ADMIN && newRole != User.Role.ADMIN
                && (activeAdmins < 0 || (!target.isSuspended() && activeAdmins <= 1))) {
            denyAudit(actorId, actor.getRole(), "USER_CHANGE_ROLE", targetId, reason, ip, "last-admin");
            throw ApiException.of(ApiErrorCode.LAST_ADMIN, "Cannot demote the last admin");
        }
        target.changeRole(newRole);
        userRepository.save(target);
        tokenService.revokeAllForUser(targetId);
        accessTokenRevocationService.revoke(targetId);
        auditService.record(actorId, actor.getRole(), "USER_CHANGE_ROLE", "user", targetId.toString(),
                reason.trim(), Map.of("newRole", newRole.name(), "phone", maskPhone(target)), ip);
    }

    /** Non-locking peek at the target's role — only sizes the lock set. */
    private boolean isAdminTarget(UUID targetId) {
        return userRepository.findRoleById(targetId)
                .map(role -> role == User.Role.ADMIN)
                .orElse(false);
    }

    /**
     * Counts active (non-suspended) admins while holding a row lock on all
     * non-deleted admin rows (plus {@code actorId} and {@code targetId}) in
     * canonical {@code id} order, so concurrent suspend/demote/delete actions
     * serialize without AB-BA deadlocks and the last-active-admin invariant
     * cannot be bypassed.
     */
    private int lockedAdminCount(UUID actorId, UUID targetId) {
        List<Boolean> activeAdminFlags = jdbcTemplate.query("""
                        SELECT (role = 'ADMIN' AND suspended_at IS NULL) AS active_admin
                        FROM users
                        WHERE deleted_at IS NULL AND (role = 'ADMIN' OR id IN (?, ?))
                        ORDER BY id
                        FOR UPDATE
                        """,
                (rs, rowNum) -> rs.getBoolean("active_admin"),
                actorId, targetId);
        int active = 0;
        for (Boolean activeAdmin : activeAdminFlags) {
            if (Boolean.TRUE.equals(activeAdmin)) {
                active++;
            }
        }
        return active;
    }

    /** Staff warning notice shown to the user; optionally bound to an alert. */
    @Transactional
    public NoticeResult warnUser(UUID targetId, UUID alertId, String reason,
                                 UUID actorId, User.Role actorRole, String ip) {
        return warnUser(targetId, alertId, reason, null, null, actorId, actorRole, ip);
    }

    /**
     * Issues a warning notice in the explicit context ({@code ACCOUNT} or
     * {@code MESSAGE}; defaults from {@code alertId}) with an optional
     * operator-authored user-facing {@code message}. The internal audit reason
     * is recorded only in the audit log, never embedded in the default body.
     */
    @Transactional
    public NoticeResult warnUser(UUID targetId, UUID alertId, String reason,
                                 String rawCategory, String rawMessage,
                                 UUID actorId, User.Role actorRole, String ip) {
        requireReason(reason);
        String userMessage = AdminUserNoticeText.optionalMessage(rawMessage);
        String category = AdminUserNoticeText.resolveCategory(rawCategory, alertId);
        ActionContext ctx = requireActionableTarget(targetId, actorId, false);
        // The cited alert must be the target's own: a warning notice bound to
        // an alert raised on someone else's message would mislink evidence.
        if (alertId != null && !Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM message_alerts WHERE id = ? AND sender_id = ?)",
                Boolean.class, alertId, targetId))) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown alert");
        }
        String storedBody = AdminUserNoticeText.canonicalBody(category, userMessage);
        UUID noticeId = jdbcTemplate.queryForObject("""
                INSERT INTO user_notices
                    (user_id, alert_id, kind, body, created_by, category, user_message)
                VALUES (?, ?, 'WARNING', ?, ?, ?, ?) RETURNING id
                """, UUID.class, targetId, alertId, storedBody, actorId, category, userMessage);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("noticeId", String.valueOf(noticeId));
        detail.put("alertId", alertId == null ? "" : alertId.toString());
        detail.put("category", category);
        auditService.record(actorId, ctx.actor().getRole(), "USER_WARN", "user", targetId.toString(),
                reason.trim(), detail, ip);
        String language = AdminUserNoticeText.resolveLanguage(null, null,
                ctx.target().getTranslateTargetLang());
        String userBody = AdminUserNoticeText.render(storedBody, category, userMessage, language);
        return new NoticeResult(noticeId, "WARNING", userBody, Instant.now(), category,
                userMessage != null);
    }

    private record ActionContext(User actor, User target) {
    }

    private record TargetRole(User.Role role, boolean suspended, boolean deleted) {
    }

    private static void requireNonSelfIds(UUID targetId, UUID actorId) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (targetId == null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (targetId.equals(actorId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "You cannot perform this action on yourself");
        }
    }

    private ActionContext requireActionableTarget(UUID targetId, UUID actorId, boolean allowSupport) {
        requireNonSelfIds(targetId, actorId);
        ActionContext ctx = lockActorAndTarget(actorId, targetId);
        User actor = ctx.actor();
        if (actor == null) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        if (actor.isSuspended()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Account is suspended");
        }
        User.Role liveRole = actor.getRole();
        boolean allowed = liveRole == User.Role.ADMIN || liveRole == User.Role.MODERATOR
                || (allowSupport && liveRole == User.Role.SUPPORT);
        if (!allowed) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        User target = ctx.target();
        if (target == null || target.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        // Non-admin staff reach stops at plain accounts: any staff target
        // (ADMIN, MODERATOR, AUDITOR, SUPPORT) requires an ADMIN actor, so a
        // moderator/support operator can never silence a colleague.
        if (liveRole != User.Role.ADMIN && target.getRole() != User.Role.USER) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required for staff accounts");
        }
        return ctx;
    }

    private ActionContext lockActorAndTarget(UUID actorId, UUID targetId) {
        List<UUID> ids = actorId.compareTo(targetId) < 0
                ? List.of(actorId, targetId)
                : (actorId.equals(targetId) ? List.of(actorId) : List.of(targetId, actorId));
        List<User> locked = userRepository.findActiveUsersByIdsForUpdate(ids);
        User actor = null;
        User target = null;
        for (User user : locked) {
            if (user.getId().equals(actorId)) {
                actor = user;
            }
            if (user.getId().equals(targetId)) {
                target = user;
            }
        }
        return new ActionContext(actor, target);
    }

    private void denyAudit(UUID actorId, User.Role actorRole, String action, UUID targetId,
                           String reason, String ip, String denial) {
        auditService.recordAttempt(actorId, actorRole, action, "user", targetId.toString(),
                reason, Map.of("denied", denial), ip);
    }

    private long count(String sql, Object arg) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, arg);
        return value == null ? 0 : value;
    }

    private UserSummary mapSummary(ResultSet rs, int rowNum) throws SQLException {
        return new UserSummary(
                rs.getObject("id", UUID.class),
                rs.getString("phone"),
                rs.getString("display_name"),
                rs.getString("avatar_url"),
                rs.getString("email"),
                rs.getString("role"),
                instant(rs, "suspended_at"),
                rs.getString("suspended_reason"),
                instant(rs, "created_at"),
                instant(rs, "last_seen_at"),
                instant(rs, "deleted_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.trim().length() > 500
                || reason.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
    }

    private static User.Role parseRole(String raw) {
        try {
            return User.Role.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown role");
        }
    }

    private static String escapeLike(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c == '\\' || c == '%' || c == '_') {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    /** Audit rows carry a masked phone: the actor id is already the correlation key. */
    private static String maskPhone(User user) {
        String phone = user.getPhone();
        if (phone == null || phone.length() < 5) {
            return "";
        }
        return phone.substring(0, 4) + "***" + phone.substring(phone.length() - 2);
    }
}
