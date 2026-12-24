package com.nexachat.feed.admin.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Live-role checks for feed report bulk actions. */
class AdminFeedBulkAuthorityTest {

    @Test
    void bulkAssignRejectsStaleModeratorDemotedToAuditorBeforeLockingReports() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UUID actorId = UUID.randomUUID();
        when(jdbc.queryForList(contains("SELECT id, role FROM users"),
                any(Object.class), any(Object.class)))
                .thenReturn(List.<Map<String, Object>>of(
                        Map.of("id", actorId, "role", "AUDITOR")));
        AdminFeedService service = new AdminFeedService(jdbc, mock(AdminAuditService.class),
                mock(QuotaStore.class), mock(AdminAuthorityService.class),
                mock(ApplicationEventPublisher.class));

        // A stale MODERATOR authority trying to release reports must be denied
        // once the live row shows AUDITOR (read-only staff).
        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> service.bulkAssign(actorId, User.Role.MODERATOR,
                        List.of(UUID.randomUUID()), null, null, "127.0.0.1"));

        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verify(jdbc, never()).query(contains("FROM reports"), any(RowMapper.class),
                any(Object[].class));
    }
}
