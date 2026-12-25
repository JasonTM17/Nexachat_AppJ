package com.nexachat.admin.service;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Non-locking pre-validation that protects the ROLE_CHANGE step-up token from obvious refusals. */
class AdminUserServicePrecheckTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);

    private final UUID actorId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();
    private AdminUserService service;

    @BeforeEach
    void setUp() {
        service = new AdminUserService(jdbc, mock(UserRepository.class), mock(TokenService.class),
                mock(AccessTokenRevocationService.class), mock(StompRevocationFence.class), audit,
                mock(ApplicationEventPublisher.class));
    }

    private void targetRow(String role, boolean suspended, boolean deleted) {
        when(jdbc.query(contains("SELECT role, suspended_at IS NOT NULL AS suspended"),
                org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), eq(targetId)))
                .thenAnswer(invocation -> {
                    RowMapper<Object> mapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getString(1)).thenReturn(role);
                    when(rs.getBoolean(2)).thenReturn(suspended);
                    when(rs.getBoolean(3)).thenReturn(deleted);
                    return List.of(mapper.mapRow(rs, 0));
                });
    }

    @Test
    void missingOrDeletedTargetIsRefusedWithNotFound() {
        when(jdbc.query(contains("SELECT role, suspended_at IS NOT NULL AS suspended"),
                org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), eq(targetId)))
                .thenReturn(List.of());

        ApiException missing = catchThrowableOfType(ApiException.class,
                () -> service.precheckRoleChange(targetId, User.Role.AUDITOR, "reason",
                        actorId, User.Role.ADMIN, "127.0.0.1"));
        assertThat(missing.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);

        targetRow("ADMIN", false, true);
        ApiException deleted = catchThrowableOfType(ApiException.class,
                () -> service.precheckRoleChange(targetId, User.Role.AUDITOR, "reason",
                        actorId, User.Role.ADMIN, "127.0.0.1"));
        assertThat(deleted.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
    }

    @Test
    void demotingTheLastActiveAdminIsRefusedAndAuditedWithoutBurningTheToken() {
        targetRow("ADMIN", false, false);
        when(jdbc.queryForObject(contains("SELECT count(*) FROM users"), eq(Long.class)))
                .thenReturn(1L);

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> service.precheckRoleChange(targetId, User.Role.MODERATOR, "reason",
                        actorId, User.Role.ADMIN, "127.0.0.1"));

        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.LAST_ADMIN);
        verify(audit).recordAttempt(actorId, User.Role.ADMIN, "USER_CHANGE_ROLE", "user",
                targetId.toString(), "reason", Map.of("denied", "last-admin"), "127.0.0.1");
    }

    @Test
    void demotionPassesWhenAnotherActiveAdminExistsOrTargetIsAlreadySuspended() {
        targetRow("ADMIN", false, false);
        when(jdbc.queryForObject(contains("SELECT count(*) FROM users"), eq(Long.class)))
                .thenReturn(2L);
        assertThatCode(() -> service.precheckRoleChange(targetId, User.Role.MODERATOR, "reason",
                actorId, User.Role.ADMIN, "127.0.0.1")).doesNotThrowAnyException();

        targetRow("ADMIN", true, false);
        assertThatCode(() -> service.precheckRoleChange(targetId, User.Role.MODERATOR, "reason",
                actorId, User.Role.ADMIN, "127.0.0.1")).doesNotThrowAnyException();
        verify(audit, never()).recordAttempt(any(), any(), eq("USER_CHANGE_ROLE"), any(), any(),
                any(), any(), any());
    }

    @Test
    void selfTargetIsRefusedAndAudited() {
        ApiException self = catchThrowableOfType(ApiException.class,
                () -> service.precheckRoleChange(actorId, User.Role.AUDITOR, "reason",
                        actorId, User.Role.ADMIN, "127.0.0.1"));

        assertThat(self.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        verify(audit).recordAttempt(actorId, User.Role.ADMIN, "USER_CHANGE_ROLE", "user",
                actorId.toString(), "reason", Map.of("denied", "self-role-change"), "127.0.0.1");
    }
}
