package com.nexachat.admin.support;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
class AdminGuardTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void signIn(String... authorities) {
        var grants = java.util.Arrays.stream(authorities)
                .map(name -> (org.springframework.security.core.GrantedAuthority) () -> name)
                .toList();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(UUID.randomUUID()), null, grants));
    }

    @Test
    void mapsAllFourStaffRolesAndUnknownRolesToUser() {
        signIn("ROLE_ADMIN");
        assertThat(AdminGuard.role()).isEqualTo(User.Role.ADMIN);
        signIn("ROLE_MODERATOR");
        assertThat(AdminGuard.role()).isEqualTo(User.Role.MODERATOR);
        signIn("ROLE_AUDITOR");
        assertThat(AdminGuard.role()).isEqualTo(User.Role.AUDITOR);
        signIn("ROLE_SUPPORT");
        assertThat(AdminGuard.role()).isEqualTo(User.Role.SUPPORT);
        signIn("ROLE_USER");
        assertThat(AdminGuard.role()).isEqualTo(User.Role.USER);
        signIn("ROLE_SOMETHING_ELSE");
        assertThat(AdminGuard.role()).isEqualTo(User.Role.USER);
        signIn();
        assertThat(AdminGuard.role()).isEqualTo(User.Role.USER);
    }

    @Test
    void requireStaffAdmitsAllFourStaffRolesAndDeniesUser() {
        for (String role : List.of("ADMIN", "MODERATOR", "AUDITOR", "SUPPORT")) {
            signIn("ROLE_" + role);
            assertThat(AdminGuard.requireStaff()).isNotNull();
        }
        signIn("ROLE_USER");
        assertThatThrownBy(AdminGuard::requireStaff)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.FORBIDDEN);
        SecurityContextHolder.clearContext();
        assertThatThrownBy(AdminGuard::requireStaff)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.UNAUTHORIZED);
    }

    @Test
    void requireOperatorAllowsOnlyAdminAndModerator() {
        for (String role : List.of("ADMIN", "MODERATOR")) {
            signIn("ROLE_" + role);
            assertThat(AdminGuard.requireOperator()).isNotNull();
        }
        for (String role : List.of("AUDITOR", "SUPPORT", "USER")) {
            signIn("ROLE_" + role);
            assertThatThrownBy(AdminGuard::requireOperator)
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(role.equals("USER") ? ApiErrorCode.FORBIDDEN : ApiErrorCode.NOT_ADMIN);
        }
    }

    @Test
    void requireAdminAllowsOnlyAdmin() {
        signIn("ROLE_ADMIN");
        assertThat(AdminGuard.requireAdmin()).isNotNull();
        for (String role : List.of("MODERATOR", "AUDITOR", "SUPPORT")) {
            signIn("ROLE_" + role);
            assertThatThrownBy(AdminGuard::requireAdmin)
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(ApiErrorCode.NOT_ADMIN);
        }
    }
}
