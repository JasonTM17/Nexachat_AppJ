package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminBulkUserService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AdminUserService;
/** Controller-level step-up and warning delegation contracts for account moderation. */
class AdminUserControllerTest {

    private final AdminUserService userService = mock(AdminUserService.class);
    private final AdminBulkUserService bulkService = mock(AdminBulkUserService.class);
    private final AdminStepUpService stepUpService = mock(AdminStepUpService.class);
    private final ClientIpResolver clientIpResolver = mock(ClientIpResolver.class);
    private final AdminUserController controller = new AdminUserController(
            userService, bulkService, stepUpService, clientIpResolver);

    private final UUID actorId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private JwtPrincipal principal;

    @BeforeEach
    void setUp() {
        when(clientIpResolver.rateLimitClientIp(request)).thenReturn("127.0.0.1");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void bulkSuspendOfStaffAccountRequiresStepUpForAdmin() {
        signIn(User.Role.ADMIN);
        AdminBulkUserService.BulkResult result = new AdminBulkUserService.BulkResult(
                "bulk-1", "SUSPEND", 1, 1, 0, List.of());
        when(bulkService.requiresSuspendStepUp(List.of(targetId), actorId)).thenReturn(true);
        when(bulkService.bulk("SUSPEND", List.of(targetId), "reason", null, null,
                actorId, User.Role.ADMIN, "127.0.0.1")).thenReturn(result);

        AdminBulkUserService.BulkResult actual = controller.bulk(
                new AdminUserController.BulkRequest("SUSPEND", List.of(targetId), "reason",
                        null, null),
                request);

        verify(stepUpService).require(request, principal, AdminStepUpService.PURPOSE_USER_SUSPEND);
        verify(bulkService).bulk("SUSPEND", List.of(targetId), "reason", null, null,
                actorId, User.Role.ADMIN, "127.0.0.1");
        assertThat(actual).isSameAs(result);
    }

    @Test
    void bulkSuspendOfPlainAccountsSkipsStepUpAndPassesWarnFields() {
        signIn(User.Role.ADMIN);
        when(bulkService.requiresSuspendStepUp(List.of(targetId), actorId)).thenReturn(false);
        when(bulkService.bulk("SUSPEND", List.of(targetId), "reason", "ACCOUNT", null,
                actorId, User.Role.ADMIN, "127.0.0.1"))
                .thenReturn(new AdminBulkUserService.BulkResult(
                        "bulk-2", "SUSPEND", 1, 1, 0, List.of()));
        controller.bulk(new AdminUserController.BulkRequest("SUSPEND", List.of(targetId),
                "reason", "ACCOUNT", null), request);
        verifyNoInteractions(stepUpService);

        when(bulkService.bulk("WARN", List.of(targetId), "warning", "MESSAGE", "Be nice",
                actorId, User.Role.ADMIN, "127.0.0.1"))
                .thenReturn(new AdminBulkUserService.BulkResult(
                        "bulk-3", "WARN", 1, 1, 0, List.of()));
        controller.bulk(new AdminUserController.BulkRequest("WARN", List.of(targetId),
                "warning", "MESSAGE", "Be nice"), request);
        verify(bulkService).bulk("WARN", List.of(targetId), "warning", "MESSAGE", "Be nice",
                actorId, User.Role.ADMIN, "127.0.0.1");
    }

    @Test
    void moderatorBulkSuspendSkipsStepUpAndServiceEnforcesRoleRules() {
        signIn(User.Role.MODERATOR);
        when(bulkService.bulk("SUSPEND", List.of(targetId), "reason", null, null,
                actorId, User.Role.MODERATOR, "127.0.0.1"))
                .thenReturn(new AdminBulkUserService.BulkResult(
                        "bulk-4", "SUSPEND", 1, 0, 1, List.of()));
        controller.bulk(new AdminUserController.BulkRequest("SUSPEND", List.of(targetId),
                "reason", null, null), request);
        verifyNoInteractions(stepUpService);
        verify(bulkService).bulk("SUSPEND", List.of(targetId), "reason", null, null,
                actorId, User.Role.MODERATOR, "127.0.0.1");
    }

    @Test
    void warnDelegatesStructuredFieldsAndReturnsServiceResult() {
        signIn(User.Role.ADMIN);
        UUID alertId = UUID.randomUUID();
        AdminUserService.NoticeResult result = new AdminUserService.NoticeResult(
                UUID.randomUUID(), "WARNING", "Custom body", Instant.now(), "MESSAGE", true);
        when(userService.warnUser(targetId, alertId, "reason", "MESSAGE", "Custom body",
                actorId, User.Role.ADMIN, "127.0.0.1")).thenReturn(result);

        AdminUserService.NoticeResult actual = controller.warnUser(targetId,
                new AdminUserController.WarnRequest("reason", alertId, "MESSAGE", "Custom body"),
                request);

        assertThat(actual).isSameAs(result);
        verify(userService).warnUser(targetId, alertId, "reason", "MESSAGE", "Custom body",
                actorId, User.Role.ADMIN, "127.0.0.1");
    }

    @Test
    void syntacticAndEnumErrorsDoNotBurnStepUpToken() {
        signIn(User.Role.ADMIN);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.changeRole(
                targetId, new AdminUserController.RoleRequest("SUPERADMIN", "valid reason"), request))
                .isInstanceOf(com.nexachat.common.error.ApiException.class)
                .extracting(e -> ((com.nexachat.common.error.ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.VALIDATION_FAILED);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.suspend(
                targetId, new AdminUserController.ReasonRequest("bad\0reason"), request))
                .isInstanceOf(com.nexachat.common.error.ApiException.class)
                .extracting(e -> ((com.nexachat.common.error.ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.VALIDATION_FAILED);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.bulk(
                new AdminUserController.BulkRequest("UNKNOWN", List.of(targetId), "reason", null, null), request))
                .isInstanceOf(com.nexachat.common.error.ApiException.class)
                .extracting(e -> ((com.nexachat.common.error.ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(stepUpService, userService, bulkService);
    }

    @Test
    void changeRolePrechecksTargetBeforeRedeemingStepUpAndKeepsTokenOnNotFound() {
        signIn(User.Role.ADMIN);
        doThrow(com.nexachat.common.error.ApiException.of(
                        com.nexachat.common.error.ApiErrorCode.USER_NOT_FOUND, "User not found"))
                .when(userService).precheckRoleChange(eq(targetId), eq(User.Role.AUDITOR),
                        eq("valid reason"), eq(actorId), eq(User.Role.ADMIN), eq("127.0.0.1"));

        assertThatThrownBy(() -> controller.changeRole(targetId,
                new AdminUserController.RoleRequest("AUDITOR", "valid reason"), request))
                .isInstanceOf(com.nexachat.common.error.ApiException.class)
                .extracting(e -> ((com.nexachat.common.error.ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.USER_NOT_FOUND);
        verifyNoInteractions(stepUpService);
        verify(userService, never()).changeRole(any(), any(), any(), any(), any(), any());
    }

    @Test
    void changeRoleRunsTargetPrecheckBeforeStepUpThenMutates() {
        signIn(User.Role.ADMIN);

        controller.changeRole(targetId,
                new AdminUserController.RoleRequest("AUDITOR", "valid reason"), request);

        var order = inOrder(userService, stepUpService);
        order.verify(userService).precheckRoleChange(targetId, User.Role.AUDITOR, "valid reason",
                actorId, User.Role.ADMIN, "127.0.0.1");
        order.verify(stepUpService).require(request, principal, AdminStepUpService.PURPOSE_ROLE_CHANGE);
        order.verify(userService).changeRole(targetId, User.Role.AUDITOR, "valid reason",
                actorId, User.Role.ADMIN, "127.0.0.1");
    }

    @Test
    void blankSuspendReasonIsRejectedBeforeStepUp() {
        signIn(User.Role.ADMIN);

        assertThatThrownBy(() -> controller.suspend(targetId,
                new AdminUserController.ReasonRequest("   "), request))
                .isInstanceOf(com.nexachat.common.error.ApiException.class)
                .extracting(e -> ((com.nexachat.common.error.ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(stepUpService, userService);
    }

    private void signIn(User.Role role) {
        principal = new JwtPrincipal(actorId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
    }
}
