package com.nexachat.admin;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.support.AdminUserNoticeText;
/** Structured warning issuance and staff notice reads. */
class AdminUserNoticeServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final AdminUserService service = new AdminUserService(
            jdbc, users, mock(com.nexachat.auth.service.TokenService.class),
            mock(com.nexachat.auth.service.AccessTokenRevocationService.class),
            mock(com.nexachat.ws.support.StompRevocationFence.class), audit,
            mock(ApplicationEventPublisher.class));

    private final UUID actorId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();

    @Test
    void warnUserStoresCustomMessageAuditsReasonOnlyAndReturnsStructuredResult() {
        User actor = user(actorId, User.Role.ADMIN);
        User target = user(targetId, User.Role.USER);
        target.changeTranslateTargetLang("vi");
        when(users.findActiveUsersByIdsForUpdate(any())).thenReturn(List.of(actor, target));
        UUID noticeId = UUID.randomUUID();
        when(jdbc.queryForObject(contains("INSERT INTO user_notices"), eq(UUID.class),
                any(), any(), any(), any(), any(), any())).thenReturn(noticeId);

        AdminUserService.NoticeResult result = service.warnUser(targetId, null,
                "internal investigation note", "MESSAGE", "  Please follow the rules  ",
                actorId, User.Role.ADMIN, "127.0.0.1");

        assertThat(result.id()).isEqualTo(noticeId);
        assertThat(result.body()).isEqualTo("Please follow the rules");
        assertThat(result.category()).isEqualTo("MESSAGE");
        assertThat(result.custom()).isTrue();
        verify(jdbc).queryForObject(contains("INSERT INTO user_notices"), eq(UUID.class),
                eq(targetId), isNull(), eq("Please follow the rules"), eq(actorId),
                eq("MESSAGE"), eq("Please follow the rules"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(actorId), eq(User.Role.ADMIN), eq("USER_WARN"), eq("user"),
                eq(targetId.toString()), eq("internal investigation note"), detail.capture(),
                eq("127.0.0.1"));
        assertThat(detail.getValue())
                .containsEntry("noticeId", noticeId.toString())
                .containsEntry("category", "MESSAGE");
        assertThat(result.body()).doesNotContain("internal investigation note");
    }

    @Test
    void warnUserRejectsInvalidPresentationBeforeLockingAnyRows() {
        ApiException badCategory = catchThrowableOfType(
                () -> service.warnUser(targetId, null, "reason", "BOGUS", null,
                        actorId, User.Role.ADMIN, "ip"), ApiException.class);
        ApiException badMessage = catchThrowableOfType(
                () -> service.warnUser(targetId, null, "reason", null, "  ",
                        actorId, User.Role.ADMIN, "ip"), ApiException.class);

        assertThat(badCategory.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(badMessage.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users, audit);
    }

    @Test
    @SuppressWarnings("unchecked")
    void staffNoticeReadRendersInPreferredLanguageAndPreservesLegacyRows() throws Exception {
        when(jdbc.query(contains("COALESCE(translate_target_lang"), any(RowMapper.class), eq(targetId)))
                .thenReturn(List.of("vi"));
        when(jdbc.queryForObject(contains("SELECT count(*) FROM user_notices"), eq(Long.class), eq(targetId)))
                .thenReturn(2L);
        UUID structuredId = UUID.randomUUID();
        UUID legacyId = UUID.randomUUID();
        when(jdbc.query(contains("FROM user_notices n"), any(RowMapper.class), eq(targetId),
                eq(25), eq(0L))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(1);
            ResultSet structured = noticeRow(structuredId, "stored en", "ACCOUNT", null);
            ResultSet legacy = noticeRow(legacyId, "legacy stored body", "LEGACY", null);
            return List.of(mapper.mapRow(structured, 0), mapper.mapRow(legacy, 1));
        });

        AdminAuditService.Page<AdminUserService.Notice> page =
                service.notices(targetId, 0, 25, null);

        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).id()).isEqualTo(structuredId);
        assertThat(page.items().get(0).body())
                .isEqualTo(AdminUserNoticeText.VI_ACCOUNT_BODY);
        assertThat(page.items().get(0).category()).isEqualTo("ACCOUNT");
        assertThat(page.items().get(0).custom()).isFalse();
        assertThat(page.items().get(1).id()).isEqualTo(legacyId);
        assertThat(page.items().get(1).body()).isEqualTo("legacy stored body");
        assertThat(page.items().get(1).category()).isEqualTo("LEGACY");
    }

    @Test
    void staffNoticeReadRejectsUnsupportedLanguageAndUnknownUser() {
        ApiException badLang = catchThrowableOfType(
                () -> service.notices(targetId, 0, 25, "fr"), ApiException.class);
        assertThat(badLang.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc);

        when(jdbc.query(contains("COALESCE(translate_target_lang"), any(RowMapper.class), eq(targetId)))
                .thenReturn(List.of());
        ApiException missing = catchThrowableOfType(
                () -> service.notices(targetId, 0, 25, null), ApiException.class);
        assertThat(missing.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(jdbc, never()).queryForObject(contains("SELECT count(*) FROM user_notices"),
                eq(Long.class), eq(targetId));
    }

    private static User user(UUID id, User.Role role) {
        User user = User.create("+84900000123", "hash", "User");
        ReflectionTestUtils.setField(user, "id", id);
        user.changeRole(role);
        return user;
    }

    private static ResultSet noticeRow(UUID id, String body, String category, String userMessage)
            throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id", UUID.class)).thenReturn(id);
        when(rs.getString("kind")).thenReturn("WARNING");
        when(rs.getString("body")).thenReturn(body);
        when(rs.getObject("alert_id", UUID.class)).thenReturn(null);
        when(rs.getObject("created_by", UUID.class)).thenReturn(UUID.randomUUID());
        when(rs.getString("created_by_name")).thenReturn("Admin");
        Timestamp createdAt = Timestamp.from(Instant.now());
        when(rs.getTimestamp("created_at")).thenReturn(createdAt);
        when(rs.getTimestamp("read_at")).thenReturn(null);
        when(rs.getString("category")).thenReturn(category);
        when(rs.getString("user_message")).thenReturn(userMessage);
        return rs;
    }
}
