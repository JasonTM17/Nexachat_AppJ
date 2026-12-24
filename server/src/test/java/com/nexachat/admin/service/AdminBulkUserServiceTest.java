package com.nexachat.admin.service;

import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
/** Request-shape and pre-lock validation for bulk account moderation. */
class AdminBulkUserServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final TokenService tokens = mock(TokenService.class);
    private final AccessTokenRevocationService revocation = mock(AccessTokenRevocationService.class);
    private final StompRevocationFence fence = mock(StompRevocationFence.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final QuotaStore limits = mock(QuotaStore.class);
    private final AdminBulkUserService service = new AdminBulkUserService(
            jdbc, users, tokens, revocation, fence, audit, events, limits);
    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @Test
    void unknownActionIsRejectedBeforeAnyLockLimitOrAuditWork() {
        ApiException ex = catchThrowableOfType(
                () -> service.bulk("DEMOTE", List.of(target), "reason", actor, User.Role.ADMIN,
                        "127.0.0.1"), ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events, limits);
    }

    @Test
    void emptyAndOversizedTargetListsAreRejected() {
        ApiException empty = catchThrowableOfType(
                () -> service.bulk("UNSUSPEND", List.of(), null, actor, User.Role.ADMIN, "ip"),
                ApiException.class);
        List<UUID> tooMany = new ArrayList<>();
        for (int i = 0; i < AdminBulkUserService.MAX_TARGETS + 1; i++) {
            tooMany.add(UUID.randomUUID());
        }
        ApiException oversized = catchThrowableOfType(
                () -> service.bulk("UNSUSPEND", tooMany, null, actor, User.Role.ADMIN, "ip"),
                ApiException.class);
        assertThat(empty.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(oversized.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events, limits);
    }

    @Test
    void duplicateAndNullTargetsAreRejected() {
        ApiException duplicate = catchThrowableOfType(
                () -> service.bulk("REVOKE_SESSIONS", List.of(target, target), null,
                        actor, User.Role.ADMIN, "ip"), ApiException.class);
        ApiException withNull = catchThrowableOfType(
                () -> service.bulk("REVOKE_SESSIONS", Arrays.asList(target, null), null,
                        actor, User.Role.ADMIN, "ip"), ApiException.class);
        assertThat(duplicate.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(withNull.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events, limits);
    }

    @Test
    void reasonRulesFollowSingleTargetActionsAndRejectNul() {
        ApiException suspendMissing = catchThrowableOfType(
                () -> service.bulk("SUSPEND", List.of(target), "   ", actor, User.Role.ADMIN, "ip"),
                ApiException.class);
        ApiException warnMissing = catchThrowableOfType(
                () -> service.bulk("WARN", List.of(target), null, actor, User.Role.ADMIN, "ip"),
                ApiException.class);
        ApiException nulOptional = catchThrowableOfType(
                () -> service.bulk("UNSUSPEND", List.of(target), "bad\0reason",
                        actor, User.Role.ADMIN, "ip"), ApiException.class);
        ApiException tooLong = catchThrowableOfType(
                () -> service.bulk("REVOKE_SESSIONS", List.of(target), "x".repeat(501),
                        actor, User.Role.ADMIN, "ip"), ApiException.class);
        assertThat(suspendMissing.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(warnMissing.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(nulOptional.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(tooLong.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events, limits);
    }

    @Test
    void nonStaffActorIsRejectedBeforeRateLimitOrLocks() {
        ApiException ex = catchThrowableOfType(
                () -> service.bulk("UNSUSPEND", List.of(target), null, actor, User.Role.USER, "ip"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events, limits);
    }

    @Test
    void warnPresentationFieldsAreValidatedBeforeAnyLimitLockOrAuditWork() {
        ApiException badCategory = catchThrowableOfType(
                () -> service.bulk("WARN", List.of(target), "reason", "BOGUS", null,
                        actor, User.Role.ADMIN, "ip"), ApiException.class);
        ApiException blankMessage = catchThrowableOfType(
                () -> service.bulk("WARN", List.of(target), "reason", null, "   ",
                        actor, User.Role.ADMIN, "ip"), ApiException.class);
        ApiException nonWarnMessage = catchThrowableOfType(
                () -> service.bulk("UNSUSPEND", List.of(target), "reason", "ACCOUNT", "hello",
                        actor, User.Role.ADMIN, "ip"), ApiException.class);

        assertThat(badCategory.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(blankMessage.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(nonWarnMessage.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events, limits);
    }

    @Test
    void requiresSuspendStepUpChecksNonSelfStaffTargetsOnly() {
        UUID staff = UUID.randomUUID();
        UUID plain = UUID.randomUUID();
        when(jdbc.queryForObject(contains("role <> 'USER'"), eq(Boolean.class), eq(staff)))
                .thenReturn(true);
        when(jdbc.queryForObject(contains("role <> 'USER'"), eq(Boolean.class), eq(plain)))
                .thenReturn(false);

        assertThat(service.requiresSuspendStepUp(List.of(actor, staff), actor)).isTrue();
        assertThat(service.requiresSuspendStepUp(List.of(plain), actor)).isFalse();
        assertThat(service.requiresSuspendStepUp(List.of(actor), actor)).isFalse();
        assertThat(service.requiresSuspendStepUp(List.of(), actor)).isFalse();
        assertThat(service.requiresSuspendStepUp(null, actor)).isFalse();
        verify(jdbc, never()).queryForObject(contains("role <> 'USER'"), eq(Boolean.class), eq(actor));
    }

    @Test
    void resuspendingAnAlreadySuspendedAdminDoesNotConsumeTheActiveAdminBudget() {
        UUID suspendedAdminId = UUID.randomUUID();
        UUID activeAdminId = UUID.randomUUID();
        User actorUser = mock(User.class);
        when(actorUser.getId()).thenReturn(actor);
        when(actorUser.getRole()).thenReturn(User.Role.ADMIN);
        when(actorUser.isSuspended()).thenReturn(false);
        User suspendedAdmin = mock(User.class);
        when(suspendedAdmin.getId()).thenReturn(suspendedAdminId);
        when(suspendedAdmin.getRole()).thenReturn(User.Role.ADMIN);
        when(suspendedAdmin.isSuspended()).thenReturn(true);
        when(suspendedAdmin.getSuspendedAt()).thenReturn(Instant.now().minusSeconds(60));
        User activeAdmin = mock(User.class);
        when(activeAdmin.getId()).thenReturn(activeAdminId);
        when(activeAdmin.getRole()).thenReturn(User.Role.ADMIN);
        when(activeAdmin.isSuspended()).thenReturn(false);

        when(limits.tryConsume(eq("user-bulk:" + actor), eq(AdminBulkUserService.BULK_PER_MINUTE),
                any(Duration.class))).thenReturn(new RateLimitService.Consumption(true, 0));
        when(jdbc.queryForList(contains("role = 'ADMIN' AND deleted_at IS NULL"),
                eq(UUID.class), any(Object[].class)))
                .thenReturn(List.of(suspendedAdminId, activeAdminId));
        when(jdbc.query(contains("active_admin"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(true, true));
        when(users.findActiveUsersByIdsForUpdate(any()))
                .thenReturn(List.of(actorUser, suspendedAdmin, activeAdmin));

        AdminBulkUserService.BulkResult result = service.bulk("SUSPEND",
                List.of(suspendedAdminId, activeAdminId), "bulk suspend", actor,
                User.Role.ADMIN, "127.0.0.1");

        assertThat(result.succeeded()).isEqualTo(2);
        assertThat(result.failed()).isZero();
        assertThat(result.results()).allMatch(AdminBulkUserService.BulkItemResult::success);
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("USER_SUSPEND"), eq("user"),
                eq(activeAdminId.toString()), eq("bulk suspend"), any(), eq("127.0.0.1"));
    }

    @Test
    void rateLimitedBulkCallStopsBeforeLocksAuditAndMutations() {
        when(limits.tryConsume(eq("user-bulk:" + actor), eq(AdminBulkUserService.BULK_PER_MINUTE),
                any(Duration.class))).thenReturn(new RateLimitService.Consumption(false, 42));
        ApiException ex = catchThrowableOfType(
                () -> service.bulk("UNSUSPEND", List.of(target), null, actor, User.Role.MODERATOR, "ip"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(ex.getDetails()).containsEntry("retryAfterSeconds", 42L);
        verifyNoInteractions(jdbc, users, tokens, revocation, fence, audit, events);
    }
}
