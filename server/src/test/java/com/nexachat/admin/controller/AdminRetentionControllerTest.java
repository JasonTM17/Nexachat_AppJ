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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminRetentionService;
/** Role guard, no-store and client-IP contract for the retention status endpoint. */
class AdminRetentionControllerTest {

    private final AdminRetentionService service = mock(AdminRetentionService.class);
    private final ClientIpResolver clientIpResolver = mock(ClientIpResolver.class);
    private final AdminRetentionController controller =
            new AdminRetentionController(service, clientIpResolver);

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void statusRequiresAdminAndForwardsPurposeAndRateLimitIp() {
        signIn(User.Role.MODERATOR);
        assertThatThrownBy(() -> controller.status("ops review", mock(HttpServletRequest.class)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);

        UUID adminId = signIn(User.Role.ADMIN);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(clientIpResolver.rateLimitClientIp(request)).thenReturn("203.0.113.9");
        AdminRetentionService.RetentionStatus status =
                new AdminRetentionService.RetentionStatus(Instant.now(), true, false, 100,
                        3_600_000L, 2_000, 15, 20, 4, "process_start", List.of());
        when(service.status(adminId, "ops review", "203.0.113.9")).thenReturn(status);

        ResponseEntity<AdminRetentionService.RetentionStatus> response =
                controller.status("ops review", request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isSameAs(status);
        verify(service).status(adminId, "ops review", "203.0.113.9");
    }

    private UUID signIn(User.Role role) {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(id), null,
                        List.of(() -> "ROLE_" + role.name())));
        return id;
    }
}
