package com.nexachat.admin.service;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
class AdminUserSessionServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final QuotaStore limits = mock(QuotaStore.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AccessTokenRevocationService accessRevocation = mock(AccessTokenRevocationService.class);
    private final StompRevocationFence revocationFence = mock(StompRevocationFence.class);
    private final AdminAuthorityService authority = mock(AdminAuthorityService.class);
    private final AdminUserSessionService service =
            new AdminUserSessionService(jdbc, audit, limits, users, accessRevocation, revocationFence, authority);

    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @BeforeEach
    void allowRateLimit() {
        when(limits.tryConsume(any(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new RateLimitService.Consumption(true, 0));
    }

    @Test
    void rejectsNonAdminBeforeAnyAuditLimitOrSessionQuery() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class)))
                .thenThrow(ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required"));

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> service.list(actor, target, "FRAUD", "127.0.0.1"));

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(audit, limits, accessRevocation);
    }

    @Test
    void listValidatesPurposeAndAuditsThePurposeBoundRead() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        ApiException invalid = catchThrowableOfType(ApiException.class,
                () -> service.list(actor, target, "BOGUS", "127.0.0.1"));
        assertThat(invalid.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        when(jdbc.queryForObject(contains("SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)"),
                eq(Boolean.class), eq(target))).thenReturn(true);
        AdminUserSessionService.SessionItem item = new AdminUserSessionService.SessionItem(
                UUID.randomUUID(), "Chrome", Instant.now(), Instant.now().plusSeconds(3600));
        when(jdbc.query(contains("FROM refresh_tokens"), any(RowMapper.class), eq(target), eq(100)))
                .thenReturn(List.of(item));

        List<AdminUserSessionService.SessionItem> result =
                service.list(actor, target, "FRAUD", "127.0.0.1");

        assertThat(result).containsExactly(item);
        verify(audit).record(actor, User.Role.ADMIN, "USER_SESSIONS_VIEW", "USER",
                target.toString(), "FRAUD", java.util.Map.of("activeOnly", true), "127.0.0.1");
    }

    @Test
    void revokeMarksTheRefreshRowDeadAndInvalidatesAccessTokens() throws Exception {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);
        when(authority.lockActiveStaffWithUser(eq(actor), eq(target), eq(true), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        User user = User.create("+84900000123", "hash", "Target");
        ReflectionTestUtils.setField(user, "id", target);
        when(users.findByIdForUpdate(target)).thenReturn(Optional.of(user));

        UUID sessionId = UUID.randomUUID();
        Class<?> rowClass = Class.forName("com.nexachat.admin.service.AdminUserSessionService$SessionRow");
        var ctor = rowClass.getDeclaredConstructor(
                UUID.class, Instant.class, Instant.class, UUID.class, boolean.class);
        ctor.setAccessible(true);
        Object activeRow = ctor.newInstance(sessionId, null, Instant.now().plusSeconds(3600), null, true);
        when(jdbc.query(contains("FROM refresh_tokens"), any(RowMapper.class), eq(sessionId), eq(target)))
                .thenReturn(List.of(activeRow));

        service.revoke(actor, target, sessionId, "SECURITY", "  lost phone  ", "127.0.0.1");

        org.mockito.InOrder lockOrder = org.mockito.Mockito.inOrder(revocationFence, users);
        lockOrder.verify(revocationFence).holdWriteUntilTransactionCompletion(target);
        lockOrder.verify(users).findByIdForUpdate(target);
        verify(jdbc).update(contains("UPDATE refresh_tokens SET revoked_at = now()"), eq(sessionId), eq(target));
        verify(accessRevocation).revoke(target);
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("USER_SESSION_REVOKE"), eq("USER"),
                eq(target.toString()), eq("lost phone"),
                eq(java.util.Map.of("sessionId", sessionId.toString(), "wasActive", true,
                        "accessTokensInvalidated", true, "purpose", "SECURITY")),
                eq("127.0.0.1"));
    }

    @Test
    void revokeRejectsBlankReasonBeforeLockingRows() {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> service.revoke(actor, target, UUID.randomUUID(), "SECURITY", "   ", "127.0.0.1"));

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(users, never()).findByIdForUpdate(any());
        verifyNoInteractions(accessRevocation, audit);
    }

    @Test
    void revokeUnknownSessionIsNotFoundAndAuditFree() throws Exception {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);
        when(authority.lockActiveStaffWithUser(eq(actor), eq(target), eq(true), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        User user = User.create("+84900000124", "hash", "Target");
        ReflectionTestUtils.setField(user, "id", target);
        when(users.findByIdForUpdate(target)).thenReturn(Optional.of(user));
        UUID sessionId = UUID.randomUUID();
        when(jdbc.query(contains("FROM refresh_tokens"), any(RowMapper.class), eq(sessionId), eq(target)))
                .thenReturn(List.of());

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> service.revoke(actor, target, sessionId, "SECURITY", "lost phone", "127.0.0.1"));

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
        verifyNoInteractions(accessRevocation, audit);
    }

    @Test
    void revokeFollowsARotatedPredecessorToTheLiveSuccessor() throws Exception {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);
        when(authority.lockActiveStaffWithUser(eq(actor), eq(target), eq(true), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        User user = User.create("+84900000125", "hash", "Target");
        ReflectionTestUtils.setField(user, "id", target);
        when(users.findByIdForUpdate(target)).thenReturn(Optional.of(user));

        UUID oldId = UUID.randomUUID();
        UUID liveId = UUID.randomUUID();
        Class<?> rowClass = Class.forName("com.nexachat.admin.service.AdminUserSessionService$SessionRow");
        var ctor = rowClass.getDeclaredConstructor(
                UUID.class, Instant.class, Instant.class, UUID.class, boolean.class);
        ctor.setAccessible(true);
        Object predecessor = ctor.newInstance(oldId, Instant.now(), Instant.now().plusSeconds(60), liveId, false);
        Object successor = ctor.newInstance(liveId, null, Instant.now().plusSeconds(3600), null, true);
        when(jdbc.query(contains("FROM refresh_tokens"), any(RowMapper.class), eq(oldId), eq(target)))
                .thenReturn(List.of(predecessor));
        when(jdbc.query(contains("FROM refresh_tokens"), any(RowMapper.class), eq(liveId), eq(target)))
                .thenReturn(List.of(successor));

        service.revoke(actor, target, oldId, "SECURITY", "stale list", "127.0.0.1");

        verify(jdbc).update(contains("UPDATE refresh_tokens SET revoked_at = now()"), eq(liveId), eq(target));
        verify(accessRevocation).revoke(target);
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("USER_SESSION_REVOKE"), eq("USER"),
                eq(target.toString()), eq("stale list"),
                eq(java.util.Map.of("sessionId", liveId.toString(), "requestedSessionId", oldId.toString(),
                        "wasActive", true, "accessTokensInvalidated", true, "purpose", "SECURITY")),
                eq("127.0.0.1"));
    }
}
