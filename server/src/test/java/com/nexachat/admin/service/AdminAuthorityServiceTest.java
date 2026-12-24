package com.nexachat.admin.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
class AdminAuthorityServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuthorityService service = new AdminAuthorityService(jdbc);

    @Test
    @SuppressWarnings("unchecked")
    void lockActiveStaffReadsLiveRoleForShareAndRejectsUnlistedRole() {
        UUID actor = UUID.randomUUID();
        when(jdbc.query(contains("SELECT role FROM users"), any(RowMapper.class), eq(actor)))
                .thenReturn(List.of(User.Role.SUPPORT), List.of(User.Role.AUDITOR), List.of());

        assertThat(service.lockActiveStaff(actor, User.Role.SUPPORT, User.Role.ADMIN))
                .isEqualTo(User.Role.SUPPORT);
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbc).query(sql.capture(), any(RowMapper.class), eq(actor));
        assertThat(sql.getValue())
                .contains("suspended_at IS NULL")
                .contains("deleted_at IS NULL")
                .contains("FOR SHARE");

        ApiException notAllowed = catchThrowableOfType(ApiException.class,
                () -> service.lockActiveStaff(actor, User.Role.ADMIN));
        assertThat(notAllowed.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException inactive = catchThrowableOfType(ApiException.class,
                () -> service.lockActiveStaff(actor, User.Role.ADMIN));
        assertThat(inactive.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }

    @Test
    @SuppressWarnings("unchecked")
    void locksActorAndOtherUserInCanonicalUuidOrder() {
        UUID low = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID high = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        when(jdbc.query(contains("SELECT role FROM users"), any(RowMapper.class), eq(low)))
                .thenReturn(List.of(User.Role.ADMIN));
        when(jdbc.query(contains("SELECT role FROM users"), any(RowMapper.class), eq(high)))
                .thenReturn(List.of(User.Role.ADMIN));
        when(jdbc.queryForList(contains("SELECT id FROM users"), eq(UUID.class), eq(high)))
                .thenReturn(List.of(high));
        when(jdbc.queryForList(contains("SELECT id FROM users"), eq(UUID.class), eq(low)))
                .thenReturn(List.of(low));

        // Actor is the larger id: the other user's row is locked first.
        assertThat(service.lockActiveStaffWithUser(high, low, true, User.Role.ADMIN))
                .isEqualTo(User.Role.ADMIN);
        InOrder highFirst = inOrder(jdbc);
        highFirst.verify(jdbc).queryForList(
                org.mockito.ArgumentMatchers.argThat((String sql) -> sql.contains("FOR UPDATE")),
                eq(UUID.class), eq(low));
        highFirst.verify(jdbc).query(contains("SELECT role FROM users"), any(RowMapper.class), eq(high));

        // Actor is the smaller id: the actor row is locked first.
        assertThat(service.lockActiveStaffWithUser(low, high, false, User.Role.ADMIN))
                .isEqualTo(User.Role.ADMIN);
        InOrder lowFirst = inOrder(jdbc);
        lowFirst.verify(jdbc).query(contains("SELECT role FROM users"), any(RowMapper.class), eq(low));
        lowFirst.verify(jdbc).queryForList(
                org.mockito.ArgumentMatchers.argThat((String sql) -> sql.contains("FOR SHARE")),
                eq(UUID.class), eq(high));
    }
}
