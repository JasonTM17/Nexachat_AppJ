package com.nexachat.e2ee;

import com.nexachat.admin.AdminStepUpService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.ClientIpResolver;
import com.nexachat.user.User;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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

        var expected = java.util.Map.of(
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
            assertThatThrownBy(() -> controller.devices(0, 25, "ACTIVE", null, null))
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
            assertThatThrownBy(() -> controller.revokeDevice(id, reason, req))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(code);
        }
        verifyNoInteractions(settingsService);
    }

    @Test
    void adminConversationAndDeviceRosterDelegateFilters() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(UUID.randomUUID()), null, List.of(() -> "ROLE_ADMIN")));
        E2eeSettingsService settingsService = mock(E2eeSettingsService.class);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        AdminE2eeController controller = new AdminE2eeController(
                settingsService, mock(AdminStepUpService.class), ipResolver);
        UUID userId = UUID.randomUUID();

        controller.conversations(1, 50, "DISABLED", 2, "an");
        verify(settingsService).listConversations(1, 50, "DISABLED", 2, "an");

        var response = controller.devices(2, 100, "ALL", Boolean.TRUE, userId);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        verify(settingsService).listDevices(2, 100, "ALL", Boolean.TRUE, userId);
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
}
