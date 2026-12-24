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
 */
public final class AdminLiveRole {

    private AdminLiveRole() {
    }

    public static UUID requireActiveAdmin(JdbcTemplate jdbc, UUID actorId) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        List<UUID> active = jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role = 'ADMIN'
                    AND suspended_at IS NULL AND deleted_at IS NULL
                """, UUID.class, actorId);
        if (active.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        return actorId;
    }

    public static UUID requireActiveStaff(JdbcTemplate jdbc, UUID actorId) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        List<UUID> active = jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role IN ('ADMIN', 'MODERATOR', 'AUDITOR', 'SUPPORT')
                    AND suspended_at IS NULL AND deleted_at IS NULL
                """, UUID.class, actorId);
        if (active.isEmpty()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Staff role required");
        }
        return actorId;
    }
}
