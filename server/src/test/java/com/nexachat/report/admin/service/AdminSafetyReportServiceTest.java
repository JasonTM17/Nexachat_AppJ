package com.nexachat.report.admin.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.report.entity.Report;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
class AdminSafetyReportServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final AdminSafetyReportService service = new AdminSafetyReportService(jdbc, audit);

    @Test
    void rejectsUnknownStatusAndFeedTargetTypeBeforeQuerying() {
        ApiException badStatus = catchThrowableOfType(ApiException.class,
                () -> service.reports("BOGUS", null, 0, 25));
        assertThat(badStatus.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException feedTarget = catchThrowableOfType(ApiException.class,
                () -> service.reports(null, "POST", 0, 25));
        assertThat(feedTarget.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(feedTarget.getMessage()).contains("/api/v1/admin/feed/reports");

        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void dismissingRequiresAReasonBeforeLockingTheRow() {
        ApiException missingReason = catchThrowableOfType(ApiException.class,
                () -> service.resolve(UUID.randomUUID(), User.Role.ADMIN, UUID.randomUUID(),
                        "DISMISSED", "   ", "127.0.0.1"));
        assertThat(missingReason.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException badResolution = catchThrowableOfType(ApiException.class,
                () -> service.resolve(UUID.randomUUID(), User.Role.ADMIN, UUID.randomUUID(),
                        "OPEN", null, "127.0.0.1"));
        assertThat(badResolution.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void resolveRejectsNulBytesInReason() {
        ApiException nul = catchThrowableOfType(ApiException.class,
                () -> service.resolve(UUID.randomUUID(), User.Role.MODERATOR, UUID.randomUUID(),
                        "REVIEWED", "ok\0bad", "127.0.0.1"));
        assertThat(nul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void assignLocksStaffBeforeTheSafetyReportAndAuditsTheRevisionBump() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID reportId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        when(jdbc.queryForList(contains("SELECT id, role FROM users"), any(Object.class), any(Object.class)))
                .thenReturn(List.of(
                        Map.<String, Object>of("id", actorId, "role", "ADMIN"),
                        Map.<String, Object>of("id", staffId, "role", "MODERATOR")));
        Class<?> lockedClass = Class.forName("com.nexachat.report.admin.service.AdminSafetyReportService$LockedReport");
        var ctor = lockedClass.getDeclaredConstructor(
                Report.TargetType.class, Report.Status.class, UUID.class, long.class);
        ctor.setAccessible(true);
        Object locked = ctor.newInstance(Report.TargetType.MESSAGE, Report.Status.OPEN, null, 0L);
        when(jdbc.query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(reportId)))
                .thenReturn((List) List.of(locked));

        service.assign(actorId, User.Role.ADMIN, reportId, staffId, 0L, "127.0.0.1");

        InOrder order = inOrder(jdbc, audit);
        order.verify(jdbc).queryForList(contains("SELECT id, role FROM users"), any(Object.class), any(Object.class));
        order.verify(jdbc).query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(reportId));
        order.verify(jdbc).update(contains("UPDATE reports SET assignee_id"), eq(staffId), eq(reportId));
        verify(audit).record(actorId, User.Role.ADMIN, "SAFETY_REPORT_ASSIGN", "REPORT",
                reportId.toString(), null,
                Map.of("fromAssigneeId", "", "toAssigneeId", staffId.toString(), "assignmentRevision", 1L),
                "127.0.0.1");
    }

    @Test
    void moderatorCannotAssignSomeoneElseAndStaleRevisionConflicts() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID reportId = UUID.randomUUID();
        UUID otherStaff = UUID.randomUUID();
        when(jdbc.queryForList(contains("SELECT id, role FROM users"), any(Object.class), any(Object.class)))
                .thenReturn(List.of(
                        Map.<String, Object>of("id", actorId, "role", "MODERATOR"),
                        Map.<String, Object>of("id", otherStaff, "role", "MODERATOR")));
        Class<?> lockedClass = Class.forName("com.nexachat.report.admin.service.AdminSafetyReportService$LockedReport");
        var ctor = lockedClass.getDeclaredConstructor(
                Report.TargetType.class, Report.Status.class, UUID.class, long.class);
        ctor.setAccessible(true);
        // Revision 0: moderator trying to assign the report to another staff member.
        when(jdbc.query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(reportId)))
                .thenReturn((List) List.of(ctor.newInstance(
                        Report.TargetType.USER, Report.Status.OPEN, null, 0L)));

        ApiException forbidden = catchThrowableOfType(ApiException.class,
                () -> service.assign(actorId, User.Role.MODERATOR, reportId, otherStaff, 0L, "127.0.0.1"));
        assertThat(forbidden.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        verifyNoInteractions(audit);

        // Revision mismatch must fail even for a self-claim.
        ApiException conflict = catchThrowableOfType(ApiException.class,
                () -> service.assign(actorId, User.Role.MODERATOR, reportId, actorId, 3L, "127.0.0.1"));
        assertThat(conflict.getCode()).isEqualTo(ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT);
        verifyNoInteractions(audit);
    }

    @Test
    void assignLocksActorAndAssigneeInCanonicalUuidOrderWithForShare() throws Exception {
        UUID low = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID high = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        UUID reportId = UUID.randomUUID();
        when(jdbc.queryForList(
                argThat((String sql) -> sql.contains("ORDER BY id FOR SHARE")),
                eq(low), eq(high)))
                .thenReturn(List.of(
                        Map.<String, Object>of("id", low, "role", "MODERATOR"),
                        Map.<String, Object>of("id", high, "role", "ADMIN")));
        Class<?> lockedClass = Class.forName("com.nexachat.report.admin.service.AdminSafetyReportService$LockedReport");
        var ctor = lockedClass.getDeclaredConstructor(
                Report.TargetType.class, Report.Status.class, UUID.class, long.class);
        ctor.setAccessible(true);
        when(jdbc.query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(reportId)))
                .thenReturn((List) List.of(ctor.newInstance(
                        Report.TargetType.USER, Report.Status.OPEN, null, 0L)));

        // Actor is the lexicographically larger id; the lock query must bind
        // the assignee first and sort rows by id to avoid AB-BA deadlocks.
        service.assign(high, User.Role.ADMIN, reportId, low, 0L, "127.0.0.1");

        verify(jdbc).queryForList(
                argThat((String sql) -> sql.contains("WHERE id IN (?, ?)")
                        && sql.contains("ORDER BY id FOR SHARE")),
                eq(low), eq(high));
        verify(jdbc).update(contains("UPDATE reports SET assignee_id"), eq(low), eq(reportId));
    }

    @Test
    void assignRejectsAnActiveOrdinaryUserAsAssignee() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID reportId = UUID.randomUUID();
        UUID userAssignee = UUID.randomUUID();
        when(jdbc.queryForList(contains("SELECT id, role FROM users"), any(Object.class), any(Object.class)))
                .thenReturn(List.of(
                        Map.<String, Object>of("id", actorId, "role", "ADMIN"),
                        Map.<String, Object>of("id", userAssignee, "role", "USER")));
        Class<?> lockedClass = Class.forName("com.nexachat.report.admin.service.AdminSafetyReportService$LockedReport");
        var ctor = lockedClass.getDeclaredConstructor(
                Report.TargetType.class, Report.Status.class, UUID.class, long.class);
        ctor.setAccessible(true);
        when(jdbc.query(contains("FROM reports WHERE id = ?"), any(RowMapper.class), eq(reportId)))
                .thenReturn((List) List.of(ctor.newInstance(
                        Report.TargetType.USER, Report.Status.OPEN, null, 0L)));

        ApiException invalid = catchThrowableOfType(ApiException.class,
                () -> service.assign(actorId, User.Role.ADMIN, reportId, userAssignee, 0L, "127.0.0.1"));

        assertThat(invalid.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(audit);
    }

    @Test
    void demotedOrSuspendedActorIsRejectedBeforeAnyReportLock() {
        UUID actorId = UUID.randomUUID();
        UUID reportId = UUID.randomUUID();
        when(jdbc.queryForList(contains("SELECT id, role FROM users"), any(Object.class), any(Object.class)))
                .thenReturn(List.of(Map.<String, Object>of("id", actorId, "role", "MODERATOR")));

        ApiException demoted = catchThrowableOfType(ApiException.class,
                () -> service.assign(actorId, User.Role.ADMIN, reportId, actorId, 0L, "127.0.0.1"));
        assertThat(demoted.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        when(jdbc.query(contains("SELECT role FROM users"), any(RowMapper.class), eq(actorId)))
                .thenReturn(List.of());
        ApiException inactive = catchThrowableOfType(ApiException.class,
                () -> service.resolve(actorId, User.Role.ADMIN, reportId, "REVIEWED", null, "127.0.0.1"));
        assertThat(inactive.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        verifyNoInteractions(audit);
    }
}
