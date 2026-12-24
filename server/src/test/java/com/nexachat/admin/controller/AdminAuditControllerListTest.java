package com.nexachat.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.model.AdminAuditCursor;
import com.nexachat.admin.service.AdminAuditService;
/** Purpose/rate-limit/cursor contract for the audit list endpoint. */
@ExtendWith(MockitoExtension.class)
class AdminAuditControllerListTest {

    @Mock
    private AdminAuditService auditService;
    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private QuotaStore limits;
    @Mock
    private ClientIpResolver resolver;

    private final UUID actor = UUID.randomUUID();

    private AdminAuditController controller() {
        return new AdminAuditController(auditService, jdbc, limits, resolver, new ObjectMapper());
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String authority) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(actor), null,
                        List.of(() -> authority)));
    }

    @Test
    void missingOrBlankPurposeIsRejectedBeforeRateLimitOrQuery() {
        authenticate("ROLE_ADMIN");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/audit");
        ApiException missing = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        null, null, null, request), ApiException.class);
        ApiException blank = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        null, null, "   ", request), ApiException.class);
        ApiException tooLong = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        null, null, "x".repeat(201), request), ApiException.class);
        ApiException nul = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        null, null, "bad\0purpose", request), ApiException.class);
        for (ApiException ex : List.of(missing, blank, tooLong, nul)) {
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        verifyNoInteractions(limits, auditService);
    }

    @Test
    void cursorAndAfterIdConflictAndMalformedCursorsAreRejectedBeforeDbWork() {
        authenticate("ROLE_MODERATOR");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/audit");
        ApiException conflict = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        AdminAuditCursor.encode(10L), 10L, "compliance", request), ApiException.class);
        ApiException invalid = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        "bogus", null, "compliance", request), ApiException.class);
        ApiException nonPositive = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        null, 0L, "compliance", request), ApiException.class);
        for (ApiException ex : List.of(conflict, invalid, nonPositive)) {
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        verifyNoInteractions(limits, auditService);
    }

    @Test
    void rateLimitedAuditReadIsRejectedBeforeQuery() {
        authenticate("ROLE_ADMIN");
        when(limits.tryConsume(eq("audit-read:" + actor), eq(60L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(false, 17));
        ApiException ex = catchThrowableOfType(
                () -> controller().list(null, null, null, null, null, null, null, 0, 25,
                        null, null, "compliance", new MockHttpServletRequest()), ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(ex.getDetails()).containsEntry("retryAfterSeconds", 17L);
        verifyNoInteractions(auditService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void throttledReadRecordsOneAuditReadRowWithPurposeFiltersAndIp() {
        authenticate("ROLE_MODERATOR");
        when(limits.tryConsume(eq("audit-read:" + actor), eq(60L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        UUID targetActor = UUID.randomUUID();
        AdminAuditService.AuditPage page = new AdminAuditService.AuditPage(
                List.of(), 0, 25, 0, false, null, null);
        when(auditService.searchCursor(eq(targetActor), eq("USER_SUSPEND"), eq("USER"), isNull(),
                isNull(), isNull(), isNull(), eq(0), eq(25), eq(77L))).thenReturn(page);
        when(auditService.claimReadAudit(anyString())).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/audit");
        when(resolver.rateLimitClientIp(request)).thenReturn("203.0.113.9");

        AdminAuditService.AuditPage result = controller().list(targetActor, "USER_SUSPEND", "USER",
                null, null, null, null, 0, 25, null, 77L, " compliance review ", request);

        assertThat(result).isSameAs(page);
        ArgumentCaptor<String> throttleKey = ArgumentCaptor.forClass(String.class);
        verify(auditService).claimReadAudit(throttleKey.capture());
        assertThat(throttleKey.getValue())
                .contains(actor.toString())
                .contains("compliance review")
                .contains("USER_SUSPEND");
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(auditService).record(eq(actor), eq(User.Role.MODERATOR), eq("AUDIT_READ"),
                eq("AUDIT"), isNull(), eq("compliance review"), detail.capture(),
                eq("203.0.113.9"));
        assertThat(detail.getValue())
                .containsEntry("mode", "CURSOR")
                .containsEntry("beforeId", 77L)
                .containsEntry("rowCount", 0)
                .containsEntry("hasMore", false);
    }

    @Test
    void throttledReadSkipsAuditRowWhenWindowAlreadyRecorded() {
        authenticate("ROLE_ADMIN");
        when(limits.tryConsume(anyString(), eq(60L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(auditService.searchCursor(isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), eq(0), eq(25), isNull()))
                .thenReturn(new AdminAuditService.AuditPage(List.of(), 0, 25, 0, false, null, null));
        when(auditService.claimReadAudit(anyString())).thenReturn(false);
        controller().list(null, null, null, null, null, null, null, 0, 25, null, null,
                "compliance", new MockHttpServletRequest());
        verify(auditService, never()).record(any(), any(), any(), any(), any(), any(), anyMap(), any());
    }
}
