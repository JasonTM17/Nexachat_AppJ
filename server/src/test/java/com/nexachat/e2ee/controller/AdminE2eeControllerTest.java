package com.nexachat.e2ee.controller;

import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.e2ee.service.E2eeSettingsService;
class AdminE2eeControllerTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(UUID.randomUUID()), null, List.of(() -> "ROLE_" + role)));
    }

    @Test
    void moderatorAndUserAreForbiddenOnAllAdminE2eeRoutes() {
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        AdminE2eeController controller = new AdminE2eeController(settingsService, stepUp, ipResolver);
        HttpServletRequest req = mock(HttpServletRequest.class);
        UUID id = UUID.randomUUID();
        var update = new AdminE2eeController.UpdateSettingsRequest(1L, true, true, true, 10, "reason");
        var reason = new AdminE2eeController.ReasonRequest("reason");

        var expected = Map.of(
                "MODERATOR", ApiErrorCode.NOT_ADMIN,
                "USER", ApiErrorCode.FORBIDDEN);
        for (var entry : expected.entrySet()) {
            signIn(entry.getKey());
            ApiErrorCode code = entry.getValue();
            assertThatThrownBy(controller::snapshot)
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.updateSettings(update, req))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.conversations(0, 25, "ENABLED", null, null))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.devices(0, 25, "ACTIVE", null, null, null, null))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.conversationDetail(id))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.overCap(0, 25, null))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.policyHistory(0, 25))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.disableConversation(id, reason, req))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.userDevices(id))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.revokeAllDevices(id, reason, req))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
            assertThatThrownBy(() -> controller.revokeDevice(id, reason, req))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
        }
        verifyNoInteractions(settingsService);
    }

    @Test
    void adminConversationAndDeviceRosterDelegateFilters() {
        UUID actorId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(actorId), null, List.of(() -> "ROLE_ADMIN")));
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        AdminE2eeController controller = new AdminE2eeController(
                settingsService, mock(AdminStepUpService.class), ipResolver);
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();

        controller.conversations(1, 50, "DISABLED", 2, "an");
        verify(settingsService, org.mockito.Mockito.atLeastOnce()).requireLiveAdmin(actorId);
        verify(settingsService).listConversations(1, 50, "DISABLED", 2, "an");

        var response = controller.devices(2, 100, "ALL", Boolean.TRUE, userId, deviceId, "carol");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        verify(settingsService).listDevices(2, 100, "ALL", Boolean.TRUE, userId, deviceId, "carol");
    }

    @Test
    void adminFleetReadsRequireLiveAdminDelegateAndSetNoStore() {
        UUID actorId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(actorId), null, List.of(() -> "ROLE_ADMIN")));
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        AdminE2eeController controller = new AdminE2eeController(
                settingsService, mock(AdminStepUpService.class), ipResolver);
        UUID conversationId = UUID.randomUUID();
        var detail = new E2eeSettingsService.ConversationDetail(
                conversationId, "DIRECT", null, true, 2, 0, List.of(),
                new E2eeSettingsService.ConversationDeviceSummary(0, 0, 0, false, false),
                new E2eeSettingsService.ConversationRevocationSummary(0, 0, 0, null),
                0L, null, null);
        var overCap = new E2eeSettingsService.OverCapPage(1, List.of(), 0, 25, 0, false);
        var history = new com.nexachat.admin.service.AdminAuditService.Page<
                E2eeSettingsService.PolicyHistoryEntry>(List.of(), 0, 25, 0, false);
        when(settingsService.conversationDetail(conversationId)).thenReturn(detail);
        when(settingsService.listOverCap(0, 25, "carol")).thenReturn(overCap);
        when(settingsService.listPolicyHistory(1, 50)).thenReturn(history);

        var detailRes = controller.conversationDetail(conversationId);
        assertThat(detailRes.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(detailRes.getBody()).isSameAs(detail);

        var overCapRes = controller.overCap(0, 25, "carol");
        assertThat(overCapRes.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(overCapRes.getBody()).isSameAs(overCap);

        var historyRes = controller.policyHistory(1, 50);
        assertThat(historyRes.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(historyRes.getBody()).isSameAs(history);

        verify(settingsService, org.mockito.Mockito.times(3)).requireLiveAdmin(actorId);
    }

    @Test
    void adminDelegatesUpdateSettingsWithActorRoleAndResolvedIp() {
        UUID actorId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(actorId), null, List.of(() -> "ROLE_ADMIN")));
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(ipResolver.rateLimitClientIp(req)).thenReturn("203.0.113.5");
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        AdminE2eeController controller = new AdminE2eeController(settingsService, stepUp, ipResolver);

        var body = new AdminE2eeController.UpdateSettingsRequest(2L, Boolean.TRUE, true, Boolean.TRUE, 8, "pilot");
        controller.updateSettings(body, req);
        verify(stepUp).require(req, new JwtPrincipal(actorId), AdminStepUpService.PURPOSE_E2EE_ADMIN);

        verify(settingsService).updatePolicy(
                2L, Boolean.TRUE, true, Boolean.TRUE, 8, "pilot", actorId, User.Role.ADMIN, "203.0.113.5");
    }

    @Test
    void adminRevokeAllDelegatesWithActorRoleAndResolvedIp() {
        UUID actorId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(actorId), null, List.of(() -> "ROLE_ADMIN")));
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(ipResolver.rateLimitClientIp(req)).thenReturn("203.0.113.9");
        UUID targetId = UUID.randomUUID();
        var result = new E2eeSettingsService.RevokeAllResult(
                targetId, 2, List.of(UUID.randomUUID(), UUID.randomUUID()),
                java.time.Instant.parse("2026-12-22T08:00:00Z"));
        when(settingsService.adminRevokeAllDevices(
                any(), any(), any(), any(), any())).thenReturn(result);
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        AdminE2eeController controller = new AdminE2eeController(settingsService, stepUp, ipResolver);

        var response = controller.revokeAllDevices(
                targetId, new AdminE2eeController.ReasonRequest("lost laptop"), req);

        verify(stepUp).require(req, new JwtPrincipal(actorId), AdminStepUpService.PURPOSE_E2EE_ADMIN);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isSameAs(result);
        verify(settingsService).adminRevokeAllDevices(
                targetId, "lost laptop", actorId, User.Role.ADMIN, "203.0.113.9");
    }

    @Test
    void invalidReasonOrDeviceLimitDoesNotConsumeStepUp() {
        signIn("ADMIN");
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        AdminE2eeController controller = new AdminE2eeController(
                settingsService, stepUp, mock(ClientIpResolver.class));
        HttpServletRequest req = mock(HttpServletRequest.class);
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> controller.updateSettings(
                new AdminE2eeController.UpdateSettingsRequest(1L, true, true, true, 99, "ok"), req))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> controller.disableConversation(
                id, new AdminE2eeController.ReasonRequest("bad\0reason"), req))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> controller.revokeAllDevices(
                id, new AdminE2eeController.ReasonRequest("   "), req))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> controller.revokeDevice(
                id, new AdminE2eeController.ReasonRequest("x".repeat(501)), req))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        verifyNoInteractions(stepUp, settingsService);
    }
}
