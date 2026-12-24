package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.time.Duration;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
class AdminUserDeviceServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final QuotaStore limits = mock(QuotaStore.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AdminAuthorityService authority = mock(AdminAuthorityService.class);
    private final AdminUserDeviceService service = new AdminUserDeviceService(
            jdbc, audit, limits, users, authority);

    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @BeforeEach
    void allowRateLimit() {
        when(limits.tryConsume(any(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new RateLimitService.Consumption(true, 0));
    }

    @Test
    void listRejectsNonAdminBeforeLimitOrQuery() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class)))
                .thenThrow(ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required"));

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> service.list(actor, target, "SECURITY", "127.0.0.1"));

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(jdbc, audit, limits, users);
    }

    @Test
    void listValidatesPurposeThenAuditsAndNeverSelectsRegistrationTokens() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        ApiException invalid = catchThrowableOfType(ApiException.class,
                () -> service.list(actor, target, "BOGUS", "127.0.0.1"));
        assertThat(invalid.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, audit, limits);

        when(jdbc.queryForObject(contains("SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)"),
                eq(Boolean.class), eq(target))).thenReturn(true);
        AdminUserDeviceService.DeviceItem item = new AdminUserDeviceService.DeviceItem(
                UUID.randomUUID(), "ANDROID", "Pixel", Instant.now(), Instant.now(), null);
        when(jdbc.query(contains("FROM user_device_tokens"), any(RowMapper.class),
                eq(target), eq(100))).thenReturn(List.of(item));

        List<AdminUserDeviceService.DeviceItem> result =
                service.list(actor, target, "FRAUD", "127.0.0.1");

        assertThat(result).containsExactly(item);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), eq(target), eq(100));
        assertThat(sql.getValue())
                .contains("SELECT id, platform, device_label, created_at, updated_at, last_used_at")
                .doesNotContain("SELECT token")
                .doesNotContain("t.token");
        verify(audit).record(actor, User.Role.ADMIN, "USER_DEVICES_VIEW", "USER",
                target.toString(), "FRAUD", Map.of(), "127.0.0.1");
    }

    @Test
    void listRateLimitStopsBeforeExistenceQueryOrAudit() {
        when(authority.lockActiveStaff(eq(actor), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        when(limits.tryConsume(eq("user-devices:" + actor), eq(30L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(false, 17));

        ApiException limited = catchThrowableOfType(ApiException.class,
                () -> service.list(actor, target, "SECURITY", "127.0.0.1"));

        assertThat(limited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(limited.getDetails()).containsEntry("retryAfterSeconds", 17L);
        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void revokeRejectsNonAdminAndInvalidReasonBeforeLocksOrLimits() {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(false);
        ApiException notAdmin = catchThrowableOfType(ApiException.class,
                () -> service.revoke(actor, target, UUID.randomUUID(), "SECURITY", "lost phone", "ip"));
        assertThat(notAdmin.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(limits, users, audit);

        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);
        ApiException blankReason = catchThrowableOfType(ApiException.class,
                () -> service.revoke(actor, target, UUID.randomUUID(), "SECURITY", "   ", "ip"));
        ApiException badPurpose = catchThrowableOfType(ApiException.class,
                () -> service.revoke(actor, target, UUID.randomUUID(), "OTHER", "lost phone", "ip"));
        assertThat(blankReason.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(badPurpose.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(limits, users, audit);
    }

    @Test
    @SuppressWarnings("unchecked")
    void revokeDeletesOnlyTargetDeviceAndAuditsMetadata() {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);
        when(authority.lockActiveStaffWithUser(eq(actor), eq(target), eq(true),
                any(User.Role[].class))).thenReturn(User.Role.ADMIN);
        User user = User.create("+84900000123", "hash", "Target");
        org.springframework.test.util.ReflectionTestUtils.setField(user, "id", target);
        when(users.findByIdForUpdate(target)).thenReturn(Optional.of(user));
        UUID deviceId = UUID.randomUUID();
        when(jdbc.query(contains("SELECT id, platform FROM user_device_tokens"),
                any(RowMapper.class), eq(deviceId), eq(target))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject("id", UUID.class)).thenReturn(deviceId);
            when(rs.getString("platform")).thenReturn("ANDROID");
            return List.of(mapper.mapRow(rs, 0));
        });
        when(jdbc.update(contains("DELETE FROM user_device_tokens"), eq(deviceId), eq(target)))
                .thenReturn(1);

        service.revoke(actor, target, deviceId, "SECURITY", "  lost phone  ", "127.0.0.1");

        verify(authority).lockActiveStaffWithUser(eq(actor), eq(target), eq(true),
                any(User.Role[].class));
        verify(users).findByIdForUpdate(target);
        verify(jdbc).update(contains("DELETE FROM user_device_tokens"), eq(deviceId), eq(target));
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("USER_DEVICE_REVOKE"), eq("USER"),
                eq(target.toString()), eq("lost phone"),
                eq(Map.of("deviceId", deviceId.toString(), "platform", "ANDROID",
                        "purpose", "SECURITY")),
                eq("127.0.0.1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void revokeUnknownDeviceIsNotFoundAndAuditFree() {
        when(jdbc.queryForObject(contains("role = 'ADMIN'"), eq(Boolean.class), eq(actor)))
                .thenReturn(true);
        when(authority.lockActiveStaffWithUser(eq(actor), eq(target), eq(true),
                any(User.Role[].class))).thenReturn(User.Role.ADMIN);
        User user = User.create("+84900000124", "hash", "Target");
        org.springframework.test.util.ReflectionTestUtils.setField(user, "id", target);
        when(users.findByIdForUpdate(target)).thenReturn(Optional.of(user));
        UUID deviceId = UUID.randomUUID();
        when(jdbc.query(contains("SELECT id, platform FROM user_device_tokens"),
                any(RowMapper.class), eq(deviceId), eq(target))).thenReturn(List.of());

        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> service.revoke(actor, target, deviceId, "SECURITY", "lost phone", "ip"));

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
        verify(jdbc, never()).update(contains("DELETE FROM user_device_tokens"),
                eq(deviceId), eq(target));
        verifyNoInteractions(audit);
    }
}
