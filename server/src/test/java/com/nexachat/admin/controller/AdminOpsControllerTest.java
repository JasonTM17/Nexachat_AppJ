package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.service.AdminOpsStatusService;
class AdminOpsControllerTest {

    private final AdminOpsStatusService statusService = mock(AdminOpsStatusService.class);
    private final AdminOpsSettingsService settingsService = mock(AdminOpsSettingsService.class);
    private final ClientIpResolver clientIpResolver = mock(ClientIpResolver.class);
    private final AdminOpsController controller =
            new AdminOpsController(statusService, settingsService, clientIpResolver);

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void statusIsReadableByStaffAndNoStore() {
        signIn(User.Role.MODERATOR);
        AdminOpsStatusService.OpsStatus status = mock(AdminOpsStatusService.OpsStatus.class);
        when(statusService.status()).thenReturn(status);

        ResponseEntity<AdminOpsStatusService.OpsStatus> response = controller.status();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isSameAs(status);
        verify(statusService).status();
    }

    @Test
    void alertPipelineReadAndUpdateRequireAdmin() {
        signIn(User.Role.MODERATOR);
        assertThatThrownBy(controller::alertPipeline)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);

        AdminOpsSettingsService.AlertPipelineSettings updated =
                new AdminOpsSettingsService.AlertPipelineSettings(
                        false, false, true, 2L, "runtime",
                        new AdminOpsSettingsService.AlertPipelineOverrides(false, false, true),
                        new AdminOpsSettingsService.AlertPipelineDefaults(true, false, true),
                        UUID.randomUUID(), Instant.now());
        UUID adminId = signIn(User.Role.ADMIN);
        when(clientIpResolver.rateLimitClientIp(any())).thenReturn("203.0.113.9");
        when(settingsService.updateAlertPipeline(eq(2L), eq(false), eq(false), eq(true),
                eq("pause scanning"), eq(adminId), eq(User.Role.ADMIN), eq("203.0.113.9")))
                .thenReturn(updated);
        HttpServletRequest request = mock(HttpServletRequest.class);

        ResponseEntity<AdminOpsSettingsService.AlertPipelineSettings> response =
                controller.updateAlertPipeline(
                        new AdminOpsController.AlertPipelineRequest(
                                false, false, true, 2L, "pause scanning"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isSameAs(updated);
    }

    @Test
    void releaseExpectationReadIsStaffAndWriteIsAdminAuditedPath() {
        signIn(User.Role.MODERATOR);
        AdminOpsSettingsService.ReleaseExpectationView view =
                new AdminOpsSettingsService.ReleaseExpectationView(
                        "3d1273be4", "v1.2.102", null, 0L, "own_instance", null, null);
        when(settingsService.effectiveReleaseExpectation()).thenReturn(view);
        assertThat(controller.releaseExpectation().getBody()).isSameAs(view);
        assertThatThrownBy(() -> controller.updateReleaseExpectation(
                new AdminOpsController.ReleaseExpectationRequest("abcdef1", null, null, 0L, "x"),
                mock(HttpServletRequest.class)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);

        UUID adminId = signIn(User.Role.ADMIN);
        AdminOpsSettingsService.ReleaseExpectationView updated =
                new AdminOpsSettingsService.ReleaseExpectationView(
                        "abcdef1", "v1.2.103", "v1.2.103", 1L, "runtime", adminId, Instant.now());
        when(clientIpResolver.rateLimitClientIp(any())).thenReturn("198.51.100.7");
        when(settingsService.updateReleaseExpectation(eq("abcdef1"), eq("v1.2.103"),
                eq("v1.2.103"), eq(0L), eq("release train"), eq(adminId),
                eq(User.Role.ADMIN), eq("198.51.100.7")))
                .thenReturn(updated);

        ResponseEntity<AdminOpsSettingsService.ReleaseExpectationView> response =
                controller.updateReleaseExpectation(new AdminOpsController.ReleaseExpectationRequest(
                        "abcdef1", "v1.2.103", "v1.2.103", 0L, "release train"),
                        mock(HttpServletRequest.class));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isSameAs(updated);
    }

    @Test
    void resetEndpointsRequireAdminAndReturnNoStore() {
        signIn(User.Role.MODERATOR);
        assertThatThrownBy(() -> controller.resetAlertPipeline(
                new AdminOpsController.ResetSettingsRequest(1L, "restore defaults"),
                mock(HttpServletRequest.class)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThatThrownBy(() -> controller.resetReleaseExpectation(
                new AdminOpsController.ResetSettingsRequest(1L, "restore defaults"),
                mock(HttpServletRequest.class)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);

        UUID adminId = signIn(User.Role.ADMIN);
        when(clientIpResolver.rateLimitClientIp(any())).thenReturn("203.0.113.9");
        AdminOpsSettingsService.AlertPipelineSettings defaults =
                new AdminOpsSettingsService.AlertPipelineSettings(
                        true, false, true, 0L, "defaults",
                        new AdminOpsSettingsService.AlertPipelineOverrides(null, null, null),
                        new AdminOpsSettingsService.AlertPipelineDefaults(true, false, true),
                        null, null);
        when(settingsService.resetAlertPipeline(eq(1L), eq("restore defaults"), eq(adminId),
                eq(User.Role.ADMIN), eq("203.0.113.9"))).thenReturn(defaults);
        ResponseEntity<AdminOpsSettingsService.AlertPipelineSettings> alertResponse =
                controller.resetAlertPipeline(
                        new AdminOpsController.ResetSettingsRequest(1L, "restore defaults"),
                        mock(HttpServletRequest.class));
        assertThat(alertResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(alertResponse.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(alertResponse.getBody()).isSameAs(defaults);

        AdminOpsSettingsService.ReleaseExpectationView own =
                new AdminOpsSettingsService.ReleaseExpectationView(
                        "3d1273be4", "v1.2.102", null, 0L, "own_instance", null, null);
        when(settingsService.resetReleaseExpectation(eq(1L), eq("restore defaults"), eq(adminId),
                eq(User.Role.ADMIN), eq("203.0.113.9"))).thenReturn(own);
        ResponseEntity<AdminOpsSettingsService.ReleaseExpectationView> releaseResponse =
                controller.resetReleaseExpectation(
                        new AdminOpsController.ResetSettingsRequest(1L, "restore defaults"),
                        mock(HttpServletRequest.class));
        assertThat(releaseResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(releaseResponse.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(releaseResponse.getBody()).isSameAs(own);
    }

    @Test
    void anonymousCallerFailsClosed() {
        assertThatThrownBy(controller::status)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.UNAUTHORIZED);
    }

    private UUID signIn(User.Role role) {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(id), null,
                        List.of(() -> "ROLE_" + role.name())));
        return id;
    }
}
