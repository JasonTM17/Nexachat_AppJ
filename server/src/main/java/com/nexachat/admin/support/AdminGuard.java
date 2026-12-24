package com.nexachat.admin.support;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.UUID;
/**
 * Role checks for the admin console, read from the SecurityContext's
 * authorities (which {@code JwtAuthFilter} loads fresh from {@code users.role}
 * on every request). The HTTP filter chain admits all four staff roles for
 * GETs and only ADMIN/MODERATOR (plus the explicit SUPPORT self-service and
 * low-risk mutation routes) for writes; this guard layers the finer split:
 *
 * <ul>
 *   <li>{@code ADMIN} — full console, including dangerous actions that also
 *       require step-up re-authentication.</li>
 *   <li>{@code MODERATOR} — existing moderation capabilities (alerts, feed,
 *       safety reports, suspending plain users); no role changes, E2EE policy,
 *       social settings, audit export or content reveals.</li>
 *   <li>{@code AUDITOR} — read-only GETs across the console (audit list
 *       included); no mutations, exports, reveals or step-up-protected work.</li>
 *   <li>{@code SUPPORT} — read-only plus alert notes and session revocation
 *       for plain USER accounts (never staff accounts).</li>
 * </ul>
 *
 * <p>The guard fails closed when the context is missing or carries an
 * unexpected principal. Services additionally re-check the live database row
 * under lock via {@link AdminAuthorityService} so a stale/cached authority can
 * never authorize a mutation.
 */
public final class AdminGuard {

    private AdminGuard() {
    }

    /** Any active staff role (ADMIN, MODERATOR, AUDITOR, SUPPORT); UNAUTHORIZED when absent. */
    public static JwtPrincipal requireStaff() {
        JwtPrincipal principal = principal();
        if (!isStaff(role())) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Staff role required");
        }
        return principal;
    }

    /** Operator role (ADMIN or MODERATOR); AUDITOR, SUPPORT and USER get 403 NOT_ADMIN. */
    public static JwtPrincipal requireOperator() {
        JwtPrincipal principal = requireStaff();
        User.Role caller = role();
        if (caller != User.Role.ADMIN && caller != User.Role.MODERATOR) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin or moderator role required");
        }
        return principal;
    }

    /** Staff member holding the ADMIN role; everyone else gets 403 NOT_ADMIN. */
    public static JwtPrincipal requireAdmin() {
        JwtPrincipal principal = requireStaff();
        if (role() != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        return principal;
    }

    /** True only for the four console roles; USER and unknown roles are not staff. */
    public static boolean isStaff(User.Role role) {
        return role == User.Role.ADMIN || role == User.Role.MODERATOR
                || role == User.Role.AUDITOR || role == User.Role.SUPPORT;
    }

    /** True for roles allowed to mutate moderation queues (ADMIN or MODERATOR). */
    public static boolean isOperator(User.Role role) {
        return role == User.Role.ADMIN || role == User.Role.MODERATOR;
    }

    /** The caller's effective role, mapped from the {@code ROLE_*} authorities. */
    public static User.Role role() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return User.Role.USER;
        }
        boolean moderator = false;
        boolean auditor = false;
        boolean support = false;
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String name = authority.getAuthority();
            if ("ROLE_ADMIN".equals(name)) {
                return User.Role.ADMIN;
            }
            if ("ROLE_MODERATOR".equals(name)) {
                moderator = true;
            } else if ("ROLE_AUDITOR".equals(name)) {
                auditor = true;
            } else if ("ROLE_SUPPORT".equals(name)) {
                support = true;
            }
        }
        if (moderator) {
            return User.Role.MODERATOR;
        }
        if (auditor) {
            return User.Role.AUDITOR;
        }
        return support ? User.Role.SUPPORT : User.Role.USER;
    }

    /** Convenience for audit rows: actor id after {@link #requireStaff()}. */
    public static UUID actorId() {
        return requireStaff().userId();
    }

    private static JwtPrincipal principal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !(authentication.getPrincipal() instanceof JwtPrincipal principal)) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal;
    }
}
