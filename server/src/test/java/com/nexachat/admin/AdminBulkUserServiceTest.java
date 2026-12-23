package com.nexachat.admin;

import com.nexachat.auth.AccessTokenRevocationService;
import com.nexachat.auth.QuotaStore;
import com.nexachat.auth.RateLimitService;
import com.nexachat.auth.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.User;
import com.nexachat.user.UserRepository;
import com.nexachat.ws.StompRevocationFence;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
