package com.nexachat.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminAuditService;
/** Regression coverage for audit export IP attribution. */
@ExtendWith(MockitoExtension.class)
class AdminAuditControllerExportTest {

    @Mock
    private AdminAuditService auditService;
    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private QuotaStore limits;
    @Mock
    private ClientIpResolver resolver;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void exportRecordsTheRateLimitClientIpInsteadOfDroppingSharedProxyAttribution() {
        UUID actor = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(actor), null,
                        List.of(() -> "ROLE_ADMIN")));
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        when(limits.tryConsume(eq("audit-export:" + actor), eq(10L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0)); // QuotaStore returns the same record
        when(auditService.newest(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), eq(AdminAuditService.EXPORT_MAX_ROWS))).thenReturn(List.of());
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/v1/admin/audit/export");
        // The audit action row must still carry the IP recorded by the other
        // admin writers instead of using loginClientIp, which can be null for
        // a shared trusted proxy without a per-user forwarded address.
        when(resolver.rateLimitClientIp(request)).thenReturn("203.0.113.5");

        AdminAuditController controller = new AdminAuditController(
                auditService, jdbc, limits, resolver, new ObjectMapper());
        ResponseEntity<byte[]> response = controller.export(
                null, null, null, null, null, null, null, "compliance review", request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(resolver).rateLimitClientIp(request);
        verify(resolver, never()).loginClientIp(request);
        verify(auditService).record(eq(actor), eq(User.Role.ADMIN), eq("AUDIT_EXPORT"),
                eq("AUDIT"), isNull(), eq("compliance review"), anyMap(), eq("203.0.113.5"));
    }

    @Test
    void exportRejectsMalformedFiltersBeforeConsumingQuotaOrQuerying() {
        UUID actor = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(actor), null,
                        List.of(() -> "ROLE_ADMIN")));
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/v1/admin/audit/export");
        AdminAuditController controller = new AdminAuditController(
                auditService, jdbc, limits, resolver, new ObjectMapper());

        ApiException nulAction = catchThrowableOfType(ApiException.class,
                () -> controller.export(null, "bad\0action", null, null, null, null, null,
                        "compliance review", request));
        ApiException reversedRange = catchThrowableOfType(ApiException.class,
                () -> controller.export(null, null, null, null, null,
                        Instant.parse("2026-12-31T00:00:00Z"),
                        Instant.parse("2026-12-01T00:00:00Z"),
                        "compliance review", request));

        assertThat(nulAction.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(reversedRange.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(limits, auditService);
    }
}
