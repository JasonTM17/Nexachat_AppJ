package com.nexachat.admin;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.feed.admin.service.AdminFeedService;
import com.nexachat.report.entity.Report;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.service.AlertService;
import com.nexachat.admin.support.AdminUserNoticeText;
/** Pass-1 server regression guards for R-5 (lock ordering) and R-7 (warn body parity). */
public class Pass1ServerRegressionTest {

    @Test
    public void adminUserWarnReturnsPersistedBodyMatchingDatabaseInsert() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UserRepository userRepository = mock(UserRepository.class);
        AdminAuditService auditService = mock(AdminAuditService.class);
        AdminUserService service = new AdminUserService(
                jdbc, userRepository, mock(TokenService.class),
                mock(AccessTokenRevocationService.class), mock(StompRevocationFence.class),
                auditService, mock(ApplicationEventPublisher.class));

        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        User actor = User.create("+84900000001", "hash", "Admin");
        ReflectionTestUtils.setField(actor, "id", actorId);
        actor.changeRole(User.Role.ADMIN);
        User target = User.create("+84900000002", "hash", "Target");
        ReflectionTestUtils.setField(target, "id", targetId);

        when(userRepository.findActiveUsersByIdsForUpdate(any())).thenReturn(List.of(actor, target));
        UUID noticeId = UUID.randomUUID();
        when(jdbc.queryForObject(contains("INSERT INTO user_notices"), eq(UUID.class),
                any(), any(), any(), any(), any(), any()))
                .thenReturn(noticeId);

        String reason = "x".repeat(498) + " y";
        AdminUserService.NoticeResult result = service.warnUser(
                targetId, null, reason, actorId, User.Role.ADMIN, "127.0.0.1");
        assertThat(result.id()).isEqualTo(noticeId);
        assertThat(result.body()).hasSizeLessThanOrEqualTo(1000)
                .isEqualTo(AdminUserNoticeText.EN_ACCOUNT_BODY)
                .doesNotContain(reason);
        assertThat(result.category()).isEqualTo("ACCOUNT");
        assertThat(result.custom()).isFalse();
        verify(jdbc).queryForObject(
                contains("INSERT INTO user_notices"),
                eq(UUID.class),
                eq(targetId),
                eq(null),
                eq(AdminUserNoticeText.EN_ACCOUNT_BODY),
                eq(actorId),
                eq("ACCOUNT"),
                eq(null));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void adminFeedAssignLocksUsersBeforeReportsAndPreservesNotFoundPrecedence() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuthorityService authority = mock(AdminAuthorityService.class);
        AdminFeedService feedService = new AdminFeedService(
                jdbc, mock(AdminAuditService.class), mock(QuotaStore.class), authority,
                mock(ApplicationEventPublisher.class));

        UUID actorId = UUID.randomUUID();
        UUID missingReportId = UUID.randomUUID();
        UUID invalidAssigneeId = UUID.randomUUID();
        when(authority.lockActiveStaffWithUser(eq(actorId), eq(invalidAssigneeId), eq(false),
                any(User.Role[].class))).thenReturn(User.Role.ADMIN);

        // Even with an invalid assignee, NOT_FOUND on missing report still wins,
        // and the users lookup always runs before locking reports.
        when(jdbc.queryForList(contains("role IN ('ADMIN', 'MODERATOR')"), eq(UUID.class), eq(invalidAssigneeId)))
                .thenReturn(List.of());
        when(jdbc.query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(missingReportId)))
                .thenReturn(List.of());

        ApiException notFound = catchThrowableOfType(
                () -> feedService.assign(actorId, User.Role.ADMIN, missingReportId, invalidAssigneeId, 0L, "127.0.0.1"),
                ApiException.class);
        assertThat(notFound).isNotNull();
        assertThat(notFound.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);

        InOrder order = inOrder(jdbc);
        order.verify(jdbc).queryForList(contains("role IN ('ADMIN', 'MODERATOR')"), eq(UUID.class), eq(invalidAssigneeId));
        order.verify(jdbc).query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(missingReportId));

        // Next verify valid assignee still checks users before locking reports and updating it.
        UUID existingReportId = UUID.randomUUID();
        UUID validStaffId = UUID.randomUUID();
        when(authority.lockActiveStaffWithUser(eq(actorId), eq(validStaffId), eq(false),
                any(User.Role[].class))).thenReturn(User.Role.ADMIN);
        Class<?> lockedReportClass = Class.forName("com.nexachat.feed.admin.service.AdminFeedService$LockedReport");
        var ctor = lockedReportClass.getDeclaredConstructor(
                UUID.class, Report.TargetType.class, Report.Status.class, Integer.class, UUID.class, long.class);
        ctor.setAccessible(true);
        Object lockedReport = ctor.newInstance(
                UUID.randomUUID(), Report.TargetType.POST, Report.Status.OPEN, null, null, 0L);

        when(jdbc.queryForList(contains("role IN ('ADMIN', 'MODERATOR')"), eq(UUID.class), eq(validStaffId)))
                .thenReturn(List.of(validStaffId));
        when(jdbc.query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(existingReportId)))
                .thenReturn((List) List.of(lockedReport));

        feedService.assign(actorId, User.Role.ADMIN, existingReportId, validStaffId, 0L, "127.0.0.1");

        InOrder assignOrder = inOrder(jdbc);
        assignOrder.verify(jdbc).queryForList(contains("role IN ('ADMIN', 'MODERATOR')"), eq(UUID.class), eq(validStaffId));
        assignOrder.verify(jdbc).query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(existingReportId));
        assignOrder.verify(jdbc).update(contains("UPDATE reports SET assignee_id"), eq(validStaffId), eq(existingReportId));
    }

    @Test
    void alertRevealRejectsModeratorBeforeLoadingTheAlertAndAuditsTheDenial() {
        AlertRepository alertRepository = mock(AlertRepository.class);
        AdminAuditService auditService = mock(AdminAuditService.class);
        AlertService alertService = new AlertService(
                alertRepository,
                mock(AlertRuleRepository.class),
                auditService,
                mock(AdminUserService.class),
                mock(ConversationRepository.class),
                mock(JdbcTemplate.class),
                mock(AdminProperties.class),
                mock(AdminAuthorityService.class),
                mock(QuotaStore.class));
        UUID alertId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> alertService.reveal(alertId, "case", actorId, User.Role.MODERATOR, "127.0.0.1"));

        assertThat(failure).isNotNull();
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(alertRepository);
        verify(auditService).recordAttempt(actorId, User.Role.MODERATOR, "ALERT_REVEAL", "alert",
                alertId.toString(), "case", Map.of("denied", "not-admin"), "127.0.0.1");
    }

    @Test
    void alertRevealOfMissingAlertAuditsTheNotFoundDenialForAnAdmin() {
        AlertRepository alertRepository = mock(AlertRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService auditService = mock(AdminAuditService.class);
        AdminAuthorityService authority = mock(AdminAuthorityService.class);
        AlertService alertService = new AlertService(
                alertRepository,
                mock(AlertRuleRepository.class),
                auditService,
                mock(AdminUserService.class),
                mock(ConversationRepository.class),
                jdbc,
                mock(AdminProperties.class),
                authority,
                mock(QuotaStore.class));
        UUID alertId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        when(authority.lockActiveStaff(eq(actorId), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        when(alertRepository.findById(alertId)).thenReturn(Optional.empty());

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> alertService.reveal(alertId, "case", actorId, User.Role.ADMIN, "127.0.0.1"));

        assertThat(failure).isNotNull();
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.ALERT_NOT_FOUND);
        verify(auditService).recordAttempt(actorId, User.Role.ADMIN, "ALERT_REVEAL", "alert",
                alertId.toString(), "case", Map.of("denied", "not-found"), "127.0.0.1");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void alertServiceUpdateLocksUsersForShareBeforeAssigningAlert() {
        AlertRepository alertRepository = mock(AlertRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuthorityService authority = mock(AdminAuthorityService.class);
        AlertService alertService = new AlertService(
                alertRepository,
                mock(AlertRuleRepository.class),
                mock(AdminAuditService.class),
                mock(AdminUserService.class),
                mock(ConversationRepository.class),
                jdbc,
                mock(AdminProperties.class),
                authority,
                mock(QuotaStore.class));

        UUID alertId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID staffAssigneeId = UUID.randomUUID();
        Instant now = Instant.now();
        AlertRepository.AlertRow alertRow = new AlertRepository.AlertRow(
                alertId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                1L, "SPAM", "MEDIUM", List.of(), "snippet", false,
                "OPEN", null, null, null, null, false, false, now, now);

        when(alertRepository.findById(alertId)).thenReturn(Optional.of(alertRow));
        when(authority.lockActiveStaffWithUser(eq(actorId), eq(staffAssigneeId), eq(false),
                any(User.Role[].class))).thenReturn(User.Role.ADMIN);
        when(jdbc.query(contains("SELECT role FROM users"), any(RowMapper.class), eq(staffAssigneeId)))
                .thenReturn(List.of(User.Role.ADMIN));
        when(jdbc.query(contains("SELECT display_name FROM users"), any(RowMapper.class), any()))
                .thenReturn(List.of("Sender"));
        when(alertRepository.notes(alertId)).thenReturn(List.of());

        alertService.update(alertId, null, staffAssigneeId, "triage", actorId, User.Role.ADMIN, "127.0.0.1");

        InOrder order = inOrder(authority, jdbc, alertRepository);
        order.verify(authority).lockActiveStaffWithUser(eq(actorId), eq(staffAssigneeId), eq(false),
                any(User.Role[].class));
        order.verify(jdbc).query(contains("SELECT role FROM users"), any(RowMapper.class), eq(staffAssigneeId));
        order.verify(alertRepository).assign(alertId, staffAssigneeId);
    }
}
