package com.nexachat.admin.service;


import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.service.AdminBotService;
import com.nexachat.bot.service.BotTokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminBotServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuthorityService authority = mock(AdminAuthorityService.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final BotTokenService tokens = mock(BotTokenService.class);
    private final AdminBotService service = new AdminBotService(jdbc, authority, audit, tokens);
    private final UUID actor = UUID.randomUUID();
    private final UUID botId = UUID.randomUUID();

    @Test
    void webhookEndpointKeepsOnlySchemeHostPortAndPath() {
        assertThat(AdminBotService.sanitizeWebhookEndpoint(
                "https://user:pass@hooks.example.test:8443/nexa/bot?token=secret#frag"))
                .isEqualTo("https://hooks.example.test:8443/nexa/bot");
        assertThat(AdminBotService.sanitizeWebhookEndpoint("https://hooks.example.test"))
                .isEqualTo("https://hooks.example.test");
        assertThat(AdminBotService.sanitizeWebhookEndpoint("https://hooks.example.test/"))
                .isEqualTo("https://hooks.example.test/");
        assertThat(AdminBotService.sanitizeWebhookEndpoint(null)).isNull();
        assertThat(AdminBotService.sanitizeWebhookEndpoint("   ")).isNull();
        assertThat(AdminBotService.sanitizeWebhookEndpoint("not a url")).isNull();
        assertThat(AdminBotService.sanitizeWebhookEndpoint("file:///etc/passwd")).isNull();
        String longUrl = "https://hooks.example.test/" + "a".repeat(300) + "?secret=x";
        String sanitized = AdminBotService.sanitizeWebhookEndpoint(longUrl);
        assertThat(sanitized).hasSize(200).endsWith("…").doesNotContain("secret");
    }

    @Test
    void mutationsRejectMissingOrOversizeReasonBeforeAnyDatabaseWork() {
        for (String invalid : new String[]{null, "", "   ", "a".repeat(501), "bad\u0000reason"}) {
            ApiException disable = catchThrowableOfType(ApiException.class,
                    () -> service.disable(actor, botId, invalid, "127.0.0.1"));
            assertThat(disable.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            ApiException enable = catchThrowableOfType(ApiException.class,
                    () -> service.enable(actor, botId, invalid, "127.0.0.1"));
            assertThat(enable.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            ApiException revoke = catchThrowableOfType(ApiException.class,
                    () -> service.revokeCredentials(actor, botId, invalid, "127.0.0.1"));
            assertThat(revoke.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        verifyNoInteractions(authority, jdbc, audit, tokens);
    }

    @Test
    void readsRequireLiveAdminBeforeParsingFiltersOrQuerying() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class)))
                .thenThrow(ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required"));

        ApiException list = catchThrowableOfType(ApiException.class,
                () -> service.list(actor, "x".repeat(200), "BOGUS", "BOGUS", "BOGUS", 0, 25));
        assertThat(list.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        ApiException detail = catchThrowableOfType(ApiException.class,
                () -> service.detail(actor, botId));
        assertThat(detail.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(jdbc, audit, tokens);
    }

    @Test
    void listRejectsOversizeQueryAndUnknownFiltersForLiveAdmin() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class))).thenReturn(User.Role.ADMIN);
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.list(actor, "x".repeat(65), null, null, null, 0, 25)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.list(actor, null, "OTHER", null, null, 0, 25)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.list(actor, null, null, "OPEN", null, 0, 25)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.list(actor, null, null, null, "EMAIL", 0, 25)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, audit, tokens);
    }
}
