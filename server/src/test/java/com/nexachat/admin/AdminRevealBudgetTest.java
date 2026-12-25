package com.nexachat.admin;

import com.nexachat.auth.config.HardeningP2Properties;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.controller.AdminMessageMonitorController;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.service.AlertService;
/** Durable, shared per-actor reveal budget wiring for both disclosure surfaces. */
class AdminRevealBudgetTest {

    private static final String REVEAL_KEY_PREFIX = "admin:content-reveal:";

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static AdminProperties props(int revealPerMinute) {
        var alerts = new AdminProperties.Alerts(true, false, 1_000, 32, 500, 120, 3, 10,
                null, false);
        return new AdminProperties(null, alerts, new AdminProperties.Reveal(revealPerMinute), null);
    }

    @Test
    void alertRevealUsesTheDurableSharedPerActorBudget() {
        UUID alertId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        AlertRepository alerts = mock(AlertRepository.class);
        ConversationRepository conversations = mock(ConversationRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuthorityService authority = mock(AdminAuthorityService.class);
        QuotaStore quotaStore = mock(QuotaStore.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        Instant now = Instant.now();

        when(authority.lockActiveStaff(eq(actorId), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        when(alerts.findById(alertId)).thenReturn(Optional.of(new AlertRepository.AlertRow(
                alertId, UUID.randomUUID(), conversationId, senderId, 1L, "SCAM_PHISHING", "HIGH",
                List.of(), "redacted", false, "OPEN", null, null, null, null, false, false,
                now, now)));
        Conversation conversation = mock(Conversation.class);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(jdbc.queryForObject(contains("conversation_ai_opt_outs"), eq(Boolean.class),
                eq(conversationId), eq(senderId))).thenReturn(false);
        when(quotaStore.tryConsume(REVEAL_KEY_PREFIX + actorId, 3, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0));

        AlertService service = new AlertService(alerts, mock(AlertRuleRepository.class), audit,
                mock(AdminUserService.class), conversations, jdbc, props(3), authority, quotaStore);

        AlertService.RevealResult result = service.reveal(
                alertId, "case probe", actorId, User.Role.ADMIN, "127.0.0.1");

        assertThat(result.alertId()).isEqualTo(alertId);
        assertThat(result.messages()).isEmpty();
        verify(quotaStore).tryConsume(REVEAL_KEY_PREFIX + actorId, 3, Duration.ofMinutes(1));
        verify(audit).recordAttempt(eq(actorId), eq(User.Role.ADMIN), eq("ALERT_REVEAL"),
                eq("alert"), eq(alertId.toString()), eq("case probe"), any(), eq("127.0.0.1"));
    }

    @Test
    void alertRevealDeniedByTheDurableBudgetAuditsAndDoesNotReadPlaintext() {
        UUID alertId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        AlertRepository alerts = mock(AlertRepository.class);
        ConversationRepository conversations = mock(ConversationRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuthorityService authority = mock(AdminAuthorityService.class);
        QuotaStore quotaStore = mock(QuotaStore.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        Instant now = Instant.now();

        when(authority.lockActiveStaff(eq(actorId), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        when(alerts.findById(alertId)).thenReturn(Optional.of(new AlertRepository.AlertRow(
                alertId, UUID.randomUUID(), conversationId, senderId, 1L, "SCAM_PHISHING", "HIGH",
                List.of(), "redacted", false, "OPEN", null, null, null, null, false, false,
                now, now)));
        Conversation conversation = mock(Conversation.class);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(jdbc.queryForObject(contains("conversation_ai_opt_outs"), eq(Boolean.class),
                eq(conversationId), eq(senderId))).thenReturn(false);
        when(quotaStore.tryConsume(REVEAL_KEY_PREFIX + actorId, 3, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(false, 42));

        AlertService service = new AlertService(alerts, mock(AlertRuleRepository.class), audit,
                mock(AdminUserService.class), conversations, jdbc, props(3), authority, quotaStore);

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> service.reveal(alertId, "case probe", actorId, User.Role.ADMIN, "127.0.0.1"));

        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(denied.getDetails()).containsEntry("retryAfterSeconds", 42L);
        verify(audit).recordAttempt(actorId, User.Role.ADMIN, "ALERT_REVEAL", "alert",
                alertId.toString(), "case probe", java.util.Map.of("denied", "rate-limited"),
                "127.0.0.1");
        verify(jdbc, never()).query(contains("window_msgs"), any(RowMapper.class),
                any(Object[].class));
    }

    @Test
    void messageMonitorRevealUsesTheSameDurableSharedBudgetKeyAndCapacity() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ClientIpResolver resolver = mock(ClientIpResolver.class);
        QuotaStore quotaStore = mock(QuotaStore.class);
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        Instant now = Instant.now();
        JwtPrincipal principal = new JwtPrincipal(actorId, now.minusSeconds(2), now.plusSeconds(600), 0L);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(() -> "ROLE_ADMIN")));

        when(jdbc.query(contains("SELECT tokens_valid_after"), any(RowMapper.class), eq(actorId)))
                .thenReturn(List.of(true));
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/v1/admin/users/" + senderId + "/messages/" + messageId + "/reveal");
        when(resolver.loginClientIp(request)).thenReturn("127.0.0.1");
        when(quotaStore.tryConsume(REVEAL_KEY_PREFIX + actorId, 3, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(false, 17));

        AdminMessageMonitorController controller = new AdminMessageMonitorController(
                jdbc, audit, resolver, quotaStore, stepUp, props(3));

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> controller.reveal(senderId, messageId,
                        new AdminMessageMonitorController.Reveal("FRAUD", "Review case"), request));

        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(denied.getDetails()).containsEntry("retryAfterSeconds", 17L);
        verify(stepUp).require(eq(request), any(JwtPrincipal.class),
                eq(AdminStepUpService.PURPOSE_CONTENT_REVEAL));
        verify(quotaStore).tryConsume(REVEAL_KEY_PREFIX + actorId, 3, Duration.ofMinutes(1));
        verify(audit).recordAttempt(actorId, User.Role.ADMIN, "MESSAGE_REVEAL", "MESSAGE",
                messageId.toString(), "Review case",
                java.util.Map.of("userId", senderId, "purpose", "FRAUD", "denied", "rate-limited"),
                "127.0.0.1");
    }

    @Test
    void messageMonitorRevealRejectsNulReasonBeforeRedeemingTheStepUpToken() {
        UUID actorId = UUID.randomUUID();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        Instant now = Instant.now();
        JwtPrincipal principal = new JwtPrincipal(actorId, now.minusSeconds(2), now.plusSeconds(600), 0L);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(() -> "ROLE_ADMIN")));
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/api/v1/admin/users/" + UUID.randomUUID() + "/messages/" + UUID.randomUUID() + "/reveal");
        AdminMessageMonitorController controller = new AdminMessageMonitorController(
                jdbc, mock(AdminAuditService.class), mock(ClientIpResolver.class), mock(QuotaStore.class),
                stepUp, props(3));

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> controller.reveal(UUID.randomUUID(), UUID.randomUUID(),
                        new AdminMessageMonitorController.Reveal("FRAUD", "bad\0reason"), request));

        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(stepUp, never()).require(any(), any(), any());
    }

    @Test
    void messageMonitorRevealRejectsNonLiveAdminBeforeRedeemingTheStepUpToken() {
        UUID actorId = UUID.randomUUID();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminStepUpService stepUp = mock(AdminStepUpService.class);
        Instant now = Instant.now();
        JwtPrincipal principal = new JwtPrincipal(actorId, now.minusSeconds(2), now.plusSeconds(600), 0L);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(() -> "ROLE_ADMIN")));
        when(jdbc.query(contains("SELECT tokens_valid_after"), any(RowMapper.class), eq(actorId)))
                .thenReturn(List.of(false));
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/api/v1/admin/users/" + UUID.randomUUID() + "/messages/" + UUID.randomUUID() + "/reveal");
        AdminMessageMonitorController controller = new AdminMessageMonitorController(
                jdbc, mock(AdminAuditService.class), mock(ClientIpResolver.class), mock(QuotaStore.class),
                stepUp, props(3));

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> controller.reveal(UUID.randomUUID(), UUID.randomUUID(),
                        new AdminMessageMonitorController.Reveal("FRAUD", "Review case"), request));

        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verify(stepUp, never()).require(any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void durableQuotaStoreHonorsPersistedCounterAfterRestartWithinTheSameWindow() {
        HardeningP2Properties properties = new HardeningP2Properties();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:05Z"), ZoneOffset.UTC);
        when(jdbc.query(contains("SELECT used_count FROM rate_quota_counters"),
                any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(List.of(3L));

        // Fresh QuotaStore instance = simulated JVM restart; the persisted count
        // must exhaust the 3/min budget instead of resetting to zero.
        QuotaStore store = new QuotaStore(new RateLimitService(), jdbc, properties, clock);
        RateLimitService.Consumption consumption = store.tryConsume(
                REVEAL_KEY_PREFIX + UUID.randomUUID(), 3, Duration.ofMinutes(1));

        assertThat(consumption.allowed()).isFalse();
        assertThat(consumption.retryAfterSeconds()).isBetween(1L, 60L);
    }
}
