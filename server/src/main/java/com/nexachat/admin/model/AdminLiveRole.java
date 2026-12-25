package com.nexachat.admin.model;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.UUID;
/**
 * Live database role checks for sensitive admin surfaces. The JWT filter can
 * cache a prior role snapshot, so guarded reads/writes re-validate the actor's
 * current role and account state inside the request transaction.
 *
 * <p>Mutating transactions must use the {@code *Locked} variants: they take
 * {@code FOR SHARE} on the actor row (the same row-lock semantics as
 * {@code AdminAuthorityService}) so a concurrent demotion, suspension or
 * deletion cannot commit between this check and the mutation's write.
 * Read-only paths keep the non-locking checks because PostgreSQL rejects row
 * locks inside read-only transactions.</p>
 */
public final class AdminLiveRole {

    private AdminLiveRole() {
    }

    public static UUID requireActiveAdmin(JdbcTemplate jdbc, UUID actorId) {
        return requireAdmin(jdbc, actorId, false);
    }

    /**
     * Locking variant for mutating transactions: holds the actor row
     * {@code FOR SHARE} until the surrounding transaction commits.
     */
    public static UUID requireActiveAdminLocked(JdbcTemplate jdbc, UUID actorId) {
        return requireAdmin(jdbc, actorId, true);
    }

    public static UUID requireActiveStaff(JdbcTemplate jdbc, UUID actorId) {
        return requireStaff(jdbc, actorId, false);
    }

    /**
     * Locking variant for mutating transactions: holds the actor row
     * {@code FOR SHARE} until the surrounding transaction commits.
     */
    public static UUID requireActiveStaffLocked(JdbcTemplate jdbc, UUID actorId) {
        return requireStaff(jdbc, actorId, true);
    }

    private static UUID requireAdmin(JdbcTemplate jdbc, UUID actorId, boolean forShare) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        List<UUID> active = jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role = 'ADMIN'
                    AND suspended_at IS NULL AND deleted_at IS NULL
                """ + (forShare ? " FOR SHARE" : ""), UUID.class, actorId);
        if (active.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        return actorId;
    }

    private static UUID requireStaff(JdbcTemplate jdbc, UUID actorId, boolean forShare) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        List<UUID> active = jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role IN ('ADMIN', 'MODERATOR', 'AUDITOR', 'SUPPORT')
                    AND suspended_at IS NULL AND deleted_at IS NULL
                """ + (forShare ? " FOR SHARE" : ""), UUID.class, actorId);
        if (active.isEmpty()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Staff role required");
        }
        return actorId;
    }
}
