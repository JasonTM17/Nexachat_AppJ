package com.nexachat.report.admin;

import com.nexachat.admin.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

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
}
