package com.nexachat.admin;

import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.TokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.controller.AdminUserController;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.service.AlertService;
import com.nexachat.admin.support.AdminText;
/** Malformed admin input must fail with 400 before locks, tokens or DB writes. */
class AdminInputValidationTest {

    @Test
    void nulBytesAreRejectedAsValidationFailed() {
        ApiException ex = catchThrowableOfType(
                () -> AdminText.rejectNul("bad\0reason", "reason"), ApiException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(ex.getHttpStatus()).isEqualTo(400);
    }

    @Test
    void optionalReasonRequestAcceptsEmptyJsonBody() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        assertThat(validator.validate(new AdminUserController.ReasonRequest(null))).isEmpty();
        assertThat(validator.validate(new com.nexachat.feed.admin.controller.AdminFeedController.ReasonRequest(null))).isEmpty();
    }

    @Test
    void alertNoteWithNulByteFailsBeforeRepositoryAccess() {
        AlertRepository alerts = mock(AlertRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AlertService service = new AlertService(
                alerts, mock(AlertRuleRepository.class), mock(AdminAuditService.class),
                mock(AdminUserService.class), mock(ConversationRepository.class), jdbc,
                mock(AdminProperties.class), mock(AdminAuthorityService.class), mock(QuotaStore.class));
        ApiException ex = catchThrowableOfType(
                () -> service.addNote(UUID.randomUUID(), "bad\0note", UUID.randomUUID(),
                        User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(alerts, jdbc);
    }

    @Test
    void alertReasonWithNulByteFailsBeforeAlertLookup() {
        AlertRepository alerts = mock(AlertRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AlertService service = new AlertService(
                alerts, mock(AlertRuleRepository.class), mock(AdminAuditService.class),
                mock(AdminUserService.class), mock(ConversationRepository.class), jdbc,
                mock(AdminProperties.class), mock(AdminAuthorityService.class), mock(QuotaStore.class));
        UUID alertId = UUID.randomUUID();
        ApiException update = catchThrowableOfType(
                () -> service.update(alertId, "RESOLVED", null, "bad\0reason",
                        UUID.randomUUID(), User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        ApiException dismiss = catchThrowableOfType(
                () -> service.bulkDismiss(List.of(alertId), "bad\0reason",
                        UUID.randomUUID(), User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        ApiException action = catchThrowableOfType(
                () -> service.action(alertId, "ESCALATE", "bad\0reason",
                        UUID.randomUUID(), User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        assertThat(update.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(dismiss.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(action.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(alerts, jdbc);
    }

    @Test
    void optionalUserActionReasonsRejectNulBeforeTargetLookup() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminUserService service = new AdminUserService(
                jdbc, mock(UserRepository.class), mock(TokenService.class),
                mock(AccessTokenRevocationService.class), mock(StompRevocationFence.class),
                mock(AdminAuditService.class), mock(ApplicationEventPublisher.class));
        UUID target = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        ApiException unsuspend = catchThrowableOfType(
                () -> service.unsuspend(target, "bad\0reason", actor, User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        ApiException revoke = catchThrowableOfType(
                () -> service.revokeSessions(target, "bad\0reason", actor, User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        assertThat(unsuspend.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(revoke.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc);
    }

    @Test
    void userListRejectsNulSearchAndReversedCreatedRangeBeforeQuerying() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UserRepository users = mock(UserRepository.class);
        AdminUserService service = new AdminUserService(
                jdbc, users, mock(TokenService.class),
                mock(AccessTokenRevocationService.class), mock(StompRevocationFence.class),
                mock(AdminAuditService.class), mock(ApplicationEventPublisher.class));
        ApiException nul = catchThrowableOfType(
                () -> service.list("bad\0search", null, null, null, null, 0, 25),
                ApiException.class);
        ApiException reversed = catchThrowableOfType(
                () -> service.list(null, null, null,
                        Instant.parse("2026-12-31T00:00:00Z"),
                        Instant.parse("2026-12-01T00:00:00Z"), 0, 25),
                ApiException.class);
        assertThat(nul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(reversed.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(jdbc, users);
    }
}
