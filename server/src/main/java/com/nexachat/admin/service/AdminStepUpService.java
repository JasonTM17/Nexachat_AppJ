package com.nexachat.admin.service;


import com.nexachat.admin.support.AdminGuard;
import com.nexachat.auth.config.JwtAuthFilter;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.model.UserAuthValidity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Step-up re-authentication for dangerous admin console actions.
 *
 * <p>Two equivalent fresh-authentication paths issue the same opaque,
 * single-use token valid for five minutes:
 * <ul>
 *   <li>{@code POST /api/v1/admin/step-up} verifies the caller's current
 *       password and — when TOTP is confirmed — a current TOTP or recovery
 *       code.</li>
 *   <li>{@code POST /api/v1/admin/step-up/passkey/verify} verifies a WebAuthn
 *       assertion from an enrolled staff passkey ({@link AdminPasskeyService}).
 *       A passkey is an alternative second factor / fresh-auth proof: it needs
 *       no password because it combines the already-authenticated short-lived
 *       staff JWT session with possession of the authenticator and user
 *       verification (biometric/PIN). The password path is unchanged: if TOTP
 *       is confirmed it still requires a TOTP or recovery code, while a
 *       passkey-only staff member can use either the passkey or the
 *       password-only path.</li>
 * </ul>
 *
 * <p>Only the token's SHA-256 hash is persisted, bound to the actor, the
 * requested purpose, the live {@code users.access_token_version} and the
 * presenting access-token id ({@code jti}) or issue instant. Dangerous
 * endpoints require the token in {@code X-Admin-Step-Up} via
 * {@link #require(HttpServletRequest, JwtPrincipal, String)}. Account changes
 * (role change, suspension, deletion, logout, password change) invalidate
 * outstanding tokens because the live row no longer matches.
 */
@Service
public class AdminStepUpService {

    public static final String HEADER = "X-Admin-Step-Up";
    public static final String PURPOSE_ROLE_CHANGE = "ROLE_CHANGE";
    public static final String PURPOSE_USER_SUSPEND = "USER_SUSPEND";
    public static final String PURPOSE_E2EE_ADMIN = "E2EE_ADMIN";
    public static final String PURPOSE_SOCIAL_SETTINGS = "SOCIAL_SETTINGS";
    public static final String PURPOSE_CONTENT_REVEAL = "CONTENT_REVEAL";
    public static final String PURPOSE_BOT_GOVERNANCE = "BOT_GOVERNANCE";

    static final String METHOD_PASSWORD = "password";
    static final String METHOD_PASSKEY = "passkey";
    static final Duration TOKEN_TTL = Duration.ofMinutes(5);
    private static final long ISSUE_BUDGET_CAPACITY = 60;
    private static final Duration ISSUE_BUDGET_PERIOD = Duration.ofMinutes(5);
    private static final Set<String> PURPOSES = Set.of(
            PURPOSE_ROLE_CHANGE, PURPOSE_USER_SUSPEND, PURPOSE_E2EE_ADMIN,
            PURPOSE_SOCIAL_SETTINGS, PURPOSE_CONTENT_REVEAL, PURPOSE_BOT_GOVERNANCE);
    private static final User.Role[] STAFF_ROLES = {
            User.Role.ADMIN, User.Role.MODERATOR, User.Role.AUDITOR, User.Role.SUPPORT
    };
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final JdbcTemplate jdbcTemplate;
    private final AdminAuthorityService authority;
    private final AdminMfaService mfaService;
    private final PasswordEncoder passwordEncoder;
    private final AdminAuditService auditService;
    private final QuotaStore quotaStore;
    private final Clock clock;

    @Autowired
    public AdminStepUpService(JdbcTemplate jdbcTemplate,
                              AdminAuthorityService authority,
                              AdminMfaService mfaService,
                              PasswordEncoder passwordEncoder,
                              AdminAuditService auditService,
                              QuotaStore quotaStore,
                              ObjectProvider<Clock> clockProvider) {
        this(jdbcTemplate, authority, mfaService, passwordEncoder, auditService, quotaStore,
                clockProvider != null ? clockProvider.getIfAvailable(Clock::systemUTC) : Clock.systemUTC());
    }

    public AdminStepUpService(JdbcTemplate jdbcTemplate,
                              AdminAuthorityService authority,
                              AdminMfaService mfaService,
                              PasswordEncoder passwordEncoder,
                              AdminAuditService auditService,
                              QuotaStore quotaStore,
                              Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.authority = authority;
        this.mfaService = mfaService;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.quotaStore = quotaStore;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public record StepUpResponse(String token, Instant expiresAt, String purpose, boolean mfaRequired,
                                 String method) {
    }

    /** Live actor snapshot after the shared pre-checks of both step-up paths. */
    record PreparedStepUp(UUID actorId, User.Role role, String purpose, long accessTokenVersion,
                          String passwordHash, Instant now) {
    }

    private record LiveUser(String passwordHash, long accessTokenVersion, Instant tokensValidAfter) {
    }

    private record StepUpRow(UUID actorId, String purpose, long accessTokenVersion, String sessionBinding) {
    }

    private record LiveAccount(User.Role role, long accessTokenVersion, Instant tokensValidAfter,
                                boolean suspended, boolean deleted) {
    }

    @Transactional
    public StepUpResponse issue(JwtPrincipal principal, String purpose, String password,
                                String totpCode, String recoveryCode, String ip, HttpServletRequest request) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        String cleanPurpose = normalizePurpose(purpose);
        PreparedStepUp actor = prepareStepUp(principal, cleanPurpose, ip);
        consumeIssueBudget(actor.actorId(), actor.role(), cleanPurpose, ip);
        if (actor.passwordHash() == null || actor.passwordHash().isBlank()) {
            auditFailure(actor.actorId(), actor.role(), cleanPurpose, "password-missing", ip);
            throw ApiException.of(ApiErrorCode.PASSWORD_REQUIRED,
                    "This account does not have a password for step-up verification");
        }
        if (password == null || password.isBlank()
                || !passwordEncoder.matches(password, actor.passwordHash())) {
            auditFailure(actor.actorId(), actor.role(), cleanPurpose, "invalid-password", ip);
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        boolean mfaRequired = mfaService.isConfirmed(actor.actorId());
        if (mfaRequired) {
            boolean hasTotp = totpCode != null && !totpCode.isBlank();
            boolean hasRecovery = recoveryCode != null && !recoveryCode.isBlank();
            if (!hasTotp && !hasRecovery) {
                auditFailure(actor.actorId(), actor.role(), cleanPurpose, "mfa-required", ip);
                throw ApiException.of(ApiErrorCode.MFA_CODE_INVALID,
                        "A TOTP or recovery code is required for step-up");
            }
            AdminMfaService.SecondFactorResult result =
                    mfaService.consumeSecondFactor(actor.actorId(), totpCode, recoveryCode);
            if (result == AdminMfaService.SecondFactorResult.INVALID) {
                auditFailure(actor.actorId(), actor.role(), cleanPurpose, "invalid-mfa", ip);
                throw ApiException.of(ApiErrorCode.MFA_CODE_INVALID, "Invalid authentication code");
            }
            if (result == AdminMfaService.SecondFactorResult.NOT_ENROLLED) {
                mfaRequired = false;
            }
        }
        return issueTokenLocked(actor, principal, mfaRequired, METHOD_PASSWORD, ip, request);
    }

    /**
     * Shared live actor/principal checks for password and passkey step-up.
     * Must run inside a transaction so the {@code FOR SHARE} actor lock holds
     * until the step-up token is issued. Failures are audited before throwing,
     * matching the password path.
     */
    PreparedStepUp prepareStepUp(JwtPrincipal principal, String cleanPurpose, String ip) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        UUID actorId = principal.userId();
        User.Role liveRole;
        try {
            liveRole = authority.lockActiveStaff(actorId, STAFF_ROLES);
        } catch (ApiException denied) {
            auditFailure(actorId, AdminGuard.role(), cleanPurpose, "inactive-actor", ip);
            throw denied;
        }
        List<LiveUser> users = jdbcTemplate.query("""
                SELECT password_hash, access_token_version, tokens_valid_after
                FROM users WHERE id = ? AND suspended_at IS NULL AND deleted_at IS NULL
                """, (rs, rowNum) -> new LiveUser(
                rs.getString("password_hash"),
                rs.getLong("access_token_version"),
                rs.getTimestamp("tokens_valid_after") == null
                        ? null : rs.getTimestamp("tokens_valid_after").toInstant()), actorId);
        if (users.isEmpty()) {
            auditFailure(actorId, liveRole, cleanPurpose, "inactive-actor", ip);
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        LiveUser user = users.getFirst();
        Instant now = clock.instant();
        if (principal.expiresAt() != null && !principal.expiresAt().isAfter(now)) {
            auditFailure(actorId, liveRole, cleanPurpose, "expired-principal", ip);
            throw stepUpRequired();
        }
        if (principal.accessTokenVersion() != null
                && principal.accessTokenVersion() != user.accessTokenVersion()) {
            auditFailure(actorId, liveRole, cleanPurpose, "token-version-changed", ip);
            throw stepUpRequired();
        }
        if (principal.issuedAt() != null && !UserAuthValidity.matchesAccessToken(
                principal.issuedAt(),
                principal.accessTokenVersion() != null
                        ? principal.accessTokenVersion() : user.accessTokenVersion(),
                user.tokensValidAfter(), user.accessTokenVersion())) {
            auditFailure(actorId, liveRole, cleanPurpose, "token-revoked", ip);
            throw stepUpRequired();
        }
        return new PreparedStepUp(actorId, liveRole, cleanPurpose, user.accessTokenVersion(),
                user.passwordHash(), now);
    }

    /** Durable per-actor step-up attempt budget shared by both verification paths. */
    void consumeIssueBudget(UUID actorId, User.Role role, String cleanPurpose, String ip) {
        RateLimitService.Consumption consumption = quotaStore.tryConsume(
                "admin:step-up:" + actorId, ISSUE_BUDGET_CAPACITY, ISSUE_BUDGET_PERIOD);
        if (!consumption.allowed()) {
            auditFailure(actorId, role, cleanPurpose, "rate-limited", ip);
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many step-up attempts — try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    /**
     * Mints and persists the single-use step-up token for an already verified
     * actor/purpose. Callers must have run {@link #prepareStepUp} and the
     * attempt budget inside the same transaction.
     */
    StepUpResponse issueTokenLocked(PreparedStepUp actor, JwtPrincipal principal, boolean mfaRequired,
                                    String method, String ip, HttpServletRequest request) {
        UUID actorId = actor.actorId();
        String cleanPurpose = actor.purpose();
        Instant now = actor.now();
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = ENCODER.encodeToString(raw);
        String hash = sha256Hex(token);
        Instant expiresAt = now.plus(TOKEN_TTL);
        String binding = sessionBinding(request, principal);
        jdbcTemplate.update("""
                DELETE FROM admin_step_up_tokens
                WHERE actor_id = ? AND (expires_at <= ? OR consumed_at IS NOT NULL)
                """, actorId, utc(now));
        jdbcTemplate.update("""
                INSERT INTO admin_step_up_tokens
                    (token_hash, actor_id, purpose, access_token_version, session_binding,
                     issued_at, expires_at, ip)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, hash, actorId, cleanPurpose, actor.accessTokenVersion(), binding,
                utc(now), utc(expiresAt), ip);
        auditService.record(actorId, actor.role(), "STEP_UP_ISSUED", "staff", actorId.toString(),
                null, Map.of("purpose", cleanPurpose, "mfa", mfaRequired,
                        "method", method, "expiresAt", expiresAt.toString()), ip);
        return new StepUpResponse(token, expiresAt, cleanPurpose, mfaRequired, method);
    }

    /**
     * Enforces a valid single-use step-up token for the current actor and
     * purpose. The conditional UPDATE consumes the token atomically and denial
     * auditing runs in its own transaction without nesting a second connection
     * inside a caller transaction.
     *
     * <p><b>Consumption ordering:</b> controllers validate request syntax and
     * cheap, non-sensitive preconditions (missing target 404, stale revision
     * 409, missing draft/unsupported category 400, self and last-admin guards)
     * <em>before</em> calling this method, so obvious refusals never spend a
     * password + TOTP/passkey ceremony. Once redeemed, the token is burned and
     * cannot be rolled back: sensitive operation guards that run afterwards
     * (live-authority checks, content-eligibility refusals such as E2EE,
     * sender opt-out, reference-only mode, unavailable messages, rate budgets)
     * intentionally leave it consumed, so a refused disclosure probe cannot be
     * replayed against another target.</p>
     */
    public void require(HttpServletRequest request, JwtPrincipal actor, String purpose) {
        if (actor == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        String cleanPurpose = normalizePurpose(purpose);
        String token = request == null ? null : request.getHeader(HEADER);
        if (token == null || token.isBlank() || token.length() > 256) {
            deny(actor.userId(), AdminGuard.role(), cleanPurpose, "missing-token");
            throw stepUpRequired();
        }
        Instant now = clock.instant();
        String hash = sha256Hex(token);
        List<StepUpRow> rows = jdbcTemplate.query("""
                UPDATE admin_step_up_tokens SET consumed_at = ?
                WHERE token_hash = ? AND consumed_at IS NULL AND expires_at > ?
                RETURNING actor_id, purpose, access_token_version, session_binding
                """, (rs, rowNum) -> new StepUpRow(
                rs.getObject("actor_id", UUID.class),
                rs.getString("purpose"),
                rs.getLong("access_token_version"),
                rs.getString("session_binding")), utc(now), hash, utc(now));
        if (rows.isEmpty()) {
            deny(actor.userId(), AdminGuard.role(), cleanPurpose, "invalid-or-expired");
            throw stepUpRequired();
        }
        StepUpRow row = rows.getFirst();
        if (!actor.userId().equals(row.actorId())) {
            deny(actor.userId(), AdminGuard.role(), cleanPurpose, "actor-mismatch");
            throw stepUpRequired();
        }
        if (!cleanPurpose.equals(row.purpose())) {
            deny(actor.userId(), AdminGuard.role(), cleanPurpose, "purpose-mismatch");
            throw stepUpRequired();
        }
        if (!constantTimeEquals(row.sessionBinding(), sessionBinding(request, actor))) {
            deny(actor.userId(), AdminGuard.role(), cleanPurpose, "session-mismatch");
            throw stepUpRequired();
        }
        List<LiveAccount> live = jdbcTemplate.query("""
                SELECT role, access_token_version, tokens_valid_after,
                       suspended_at IS NOT NULL AS suspended, deleted_at IS NOT NULL AS deleted
                FROM users WHERE id = ? FOR SHARE
                """, (rs, rowNum) -> new LiveAccount(
                User.Role.valueOf(rs.getString("role")),
                rs.getLong("access_token_version"),
                rs.getTimestamp("tokens_valid_after") == null
                        ? null : rs.getTimestamp("tokens_valid_after").toInstant(),
                rs.getBoolean("suspended"),
                rs.getBoolean("deleted")), actor.userId());
        if (live.isEmpty() || live.getFirst().suspended() || live.getFirst().deleted()) {
            User.Role auditRole = live.isEmpty() ? AdminGuard.role() : live.getFirst().role();
            deny(actor.userId(), auditRole, cleanPurpose, "inactive-actor");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Account is not active");
        }
        LiveAccount account = live.getFirst();
        if (!AdminGuard.isStaff(account.role())) {
            deny(actor.userId(), account.role(), cleanPurpose, "not-staff");
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        if (row.accessTokenVersion() != account.accessTokenVersion()
                || (actor.accessTokenVersion() != null
                && actor.accessTokenVersion() != account.accessTokenVersion())) {
            deny(actor.userId(), account.role(), cleanPurpose, "token-version-changed");
            throw stepUpRequired();
        }
        if (actor.expiresAt() != null && !actor.expiresAt().isAfter(now)) {
            deny(actor.userId(), account.role(), cleanPurpose, "expired-principal");
            throw stepUpRequired();
        }
        if (actor.issuedAt() != null && account.tokensValidAfter() != null
                && !actor.issuedAt().isAfter(account.tokensValidAfter())) {
            deny(actor.userId(), account.role(), cleanPurpose, "token-revoked");
            throw stepUpRequired();
        }
    }

    /**
     * Requires step-up only when the target account is a staff member. Used by
     * suspension so moderators can keep suspending plain accounts while any
     * staff suspension needs a fresh re-authentication from the ADMIN actor.
     */
    public void requireIfTargetIsStaff(HttpServletRequest request, JwtPrincipal actor,
                                       UUID targetId, String purpose) {
        if (targetId == null) {
            return;
        }
        List<String> roles = jdbcTemplate.query(
                "SELECT role FROM users WHERE id = ? AND deleted_at IS NULL",
                (rs, rowNum) -> rs.getString(1), targetId);
        if (!roles.isEmpty() && !User.Role.USER.name().equals(roles.getFirst())) {
            require(request, actor, purpose);
        }
    }

    static String normalizePurpose(String purpose) {
        String clean = purpose == null ? "" : purpose.trim().toUpperCase(java.util.Locale.ROOT);
        if (!PURPOSES.contains(clean)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown step-up purpose");
        }
        return clean;
    }

    private static ApiException stepUpRequired() {
        return ApiException.of(ApiErrorCode.STEP_UP_REQUIRED,
                "Step-up authentication required or expired");
    }

    static String sessionBinding(HttpServletRequest request, JwtPrincipal principal) {
        Object tokenId = request == null ? null : request.getAttribute(JwtAuthFilter.ACCESS_TOKEN_ID_ATTRIBUTE);
        if (tokenId instanceof String value && !value.isBlank()) {
            return "jti:" + value;
        }
        if (principal != null && principal.issuedAt() != null) {
            return "iat:" + principal.issuedAt().getEpochSecond();
        }
        return "none";
    }

    private void deny(UUID actorId, User.Role actorRole, String purpose, String reason) {
        auditService.recordAttempt(actorId, actorRole, "STEP_UP_DENIED", "step_up",
                purpose, null, Map.of("reason", reason), null);
    }

    void auditFailure(UUID actorId, User.Role role, String purpose, String reason, String ip) {
        auditService.recordAttempt(actorId, role, "STEP_UP_FAILED", "step_up", purpose,
                null, Map.of("reason", reason), ip);
    }

    private static boolean constantTimeEquals(String expected, String presented) {
        if (expected == null || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String value) {
        return AdminMfaService.sha256Hex(value);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
