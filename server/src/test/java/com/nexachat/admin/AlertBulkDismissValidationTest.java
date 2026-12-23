package com.nexachat.admin;

import com.nexachat.auth.QuotaStore;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.user.User;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class AlertBulkDismissValidationTest {

    @Test
    void rejectsNullElementInBulkDismissIdsWithoutThrowingNpe() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        AlertController.BulkDismissRequest dto = new AlertController.BulkDismissRequest(
                Arrays.asList((UUID) null), "cleanup");
        assertThat(validator.validate(dto)).isNotEmpty();

        AlertRepository repo = mock(AlertRepository.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        AlertService service = new AlertService(
                repo,
                mock(AlertRuleRepository.class),
                audit,
                mock(AdminUserService.class),
                mock(ConversationRepository.class),
                mock(JdbcTemplate.class),
                mock(AdminProperties.class),
                mock(AdminAuthorityService.class),
                mock(QuotaStore.class));

        assertThatThrownBy(() -> service.bulkDismiss(
                Arrays.asList((UUID) null), "cleanup", UUID.randomUUID(), User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));
        verifyNoInteractions(repo, audit);
    }
}
