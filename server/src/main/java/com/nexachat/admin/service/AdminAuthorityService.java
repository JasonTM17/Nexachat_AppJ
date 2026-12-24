package com.nexachat.admin.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.UUID;
/**
 * Live-database actor re-check for admin mutations.
 *
 * <p>The JWT filter reads the role fresh on admin routes, but the controller
 * decision and the mutation transaction are separate moments: an actor can be
 * demoted, suspended or deleted in between (or on another node). Every admin
 * mutation path therefore locks the actor's row {@code FOR SHARE} inside its
 * transaction and validates the live role before writing anything.
 *
 * <p>Lock ordering: when a mutation touches more than one user row (actor +
 * target or actor + assignee), callers use the canonical UUID order provided
 * here (the same order PostgreSQL uses for {@code ORDER BY id}) so concurrent
 * suspend/demote/account-deletion transactions cannot form an AB-BA deadlock.
 */
@Service
public class AdminAuthorityService {

    private final JdbcTemplate jdbcTemplate;

    public AdminAuthorityService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Locks the actor row {@code FOR SHARE} and returns the live role.
     *
     * @throws ApiException UNAUTHORIZED when actorId is null, FORBIDDEN when the
     *                      account is missing/suspended/deleted and NOT_ADMIN when
     *                      the live role is not one of {@code allowed}
     */
    public User.Role lockActiveStaff(UUID actorId, User.Role... allowed) {
        return lockActor(actorId, allowed);
    }

    /**
     * Locks the actor and one other user row in canonical UUID order. The actor
     * row is always {@code FOR SHARE}; the other row is {@code FOR SHARE} (for
     * assignees) or {@code FOR UPDATE} (when the caller is about to update the
     * target account). The other user does not need to be staff: callers that
     * require an active staff assignee validate that separately after the lock.
     */
    public User.Role lockActiveStaffWithUser(UUID actorId, UUID otherUserId,
                                             boolean otherForUpdate, User.Role... allowed) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (otherUserId == null || otherUserId.equals(actorId)) {
            return lockActor(actorId, allowed);
        }
        // Canonical PostgreSQL uuid ordering is the lowercase hex string order.
        boolean actorFirst = actorId.toString().compareTo(otherUserId.toString()) < 0;
        if (actorFirst) {
            User.Role role = lockActor(actorId, allowed);
            lockOther(otherUserId, otherForUpdate);
            return role;
        }
        lockOther(otherUserId, otherForUpdate);
        return lockActor(actorId, allowed);
    }

    private void lockOther(UUID userId, boolean forUpdate) {
        String lock = forUpdate ? " FOR UPDATE" : " FOR SHARE";
        jdbcTemplate.queryForList(
                "SELECT id FROM users WHERE id = ?" + lock, UUID.class, userId);
    }

    private User.Role lockActor(UUID actorId, User.Role... allowed) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (allowed == null || allowed.length == 0) {
            throw new IllegalArgumentException("At least one allowed role is required");
        }
        List<User.Role> roles = jdbcTemplate.query("""
                SELECT role FROM users
                WHERE id = ? AND suspended_at IS NULL AND deleted_at IS NULL
                FOR SHARE
                """, (rs, rowNum) -> User.Role.valueOf(rs.getString(1)), actorId);
        if (roles.isEmpty()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        User.Role live = roles.getFirst();
        for (User.Role candidate : allowed) {
            if (candidate == live) {
                return live;
            }
        }
        throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Insufficient staff role");
    }
}
