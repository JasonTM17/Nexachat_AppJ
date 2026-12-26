package com.nexachat.admin.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
class AdminUserNoticeTextTest {

    @Test
    void optionalMessageTrimsAndRejectsBlankNulAndOversizedText() {
        assertThat(AdminUserNoticeText.optionalMessage(null)).isNull();
        assertThat(AdminUserNoticeText.optionalMessage("  hello  ")).isEqualTo("hello");

        ApiException blank = catchThrowableOfType(
                () -> AdminUserNoticeText.optionalMessage("   "), ApiException.class);
        ApiException nul = catchThrowableOfType(
                () -> AdminUserNoticeText.optionalMessage("bad\0text"), ApiException.class);
        ApiException oversized = catchThrowableOfType(
                () -> AdminUserNoticeText.optionalMessage("x".repeat(501)), ApiException.class);

        assertThat(blank.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(nul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(oversized.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void categoryDefaultsFromAlertBindingAndAcceptsExplicitOverride() {
        UUID alertId = UUID.randomUUID();
        assertThat(AdminUserNoticeText.resolveCategory(null, null))
                .isEqualTo(AdminUserNoticeText.CATEGORY_ACCOUNT);
        assertThat(AdminUserNoticeText.resolveCategory("  ", alertId))
                .isEqualTo(AdminUserNoticeText.CATEGORY_MESSAGE);
        assertThat(AdminUserNoticeText.resolveCategory("account", alertId))
                .isEqualTo(AdminUserNoticeText.CATEGORY_ACCOUNT);
        assertThat(AdminUserNoticeText.resolveCategory("MESSAGE", null))
                .isEqualTo(AdminUserNoticeText.CATEGORY_MESSAGE);

        ApiException invalid = catchThrowableOfType(
                () -> AdminUserNoticeText.resolveCategory("CUSTOM", null), ApiException.class);
        assertThat(invalid.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void rendersNeutralBilingualTemplatesCustomMessagesAndLegacyVerbatim() {
        assertThat(AdminUserNoticeText.canonicalBody("ACCOUNT", null))
                .isEqualTo(AdminUserNoticeText.EN_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.canonicalBody("MESSAGE", null))
                .isEqualTo(AdminUserNoticeText.EN_MESSAGE_BODY);
        assertThat(AdminUserNoticeText.canonicalBody("ACCOUNT", "  custom text  "))
                .isEqualTo("  custom text  ");

        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "vi"))
                .isEqualTo(AdminUserNoticeText.VI_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "en"))
                .isEqualTo(AdminUserNoticeText.EN_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "ja"))
                .isEqualTo(AdminUserNoticeText.JA_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "ko"))
                .isEqualTo(AdminUserNoticeText.KO_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "zh-CN"))
                .isEqualTo(AdminUserNoticeText.ZH_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "es"))
                .isEqualTo(AdminUserNoticeText.ES_ACCOUNT_BODY);
        assertThat(AdminUserNoticeText.render(null, "MESSAGE", null, "vi"))
                .isEqualTo(AdminUserNoticeText.VI_MESSAGE_BODY);
        assertThat(AdminUserNoticeText.render(null, "MESSAGE", null, "ja"))
                .isEqualTo(AdminUserNoticeText.JA_MESSAGE_BODY);
        assertThat(AdminUserNoticeText.render(null, "MESSAGE", null, "ko"))
                .isEqualTo(AdminUserNoticeText.KO_MESSAGE_BODY);
        assertThat(AdminUserNoticeText.render(null, "MESSAGE", null, "zh"))
                .isEqualTo(AdminUserNoticeText.ZH_MESSAGE_BODY);
        assertThat(AdminUserNoticeText.render(null, "MESSAGE", null, "es"))
                .isEqualTo(AdminUserNoticeText.ES_MESSAGE_BODY);
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", "custom text", "vi"))
                .isEqualTo("custom text");
        assertThat(AdminUserNoticeText.render("legacy body", "LEGACY", null, "vi"))
                .isEqualTo("legacy body");
        assertThat(AdminUserNoticeText.render(null, "ACCOUNT", null, "fr"))
                .isEqualTo(AdminUserNoticeText.EN_ACCOUNT_BODY);
    }

    @Test
    void resolveLanguagePrefersExplicitThenAcceptLanguageThenPreferenceThenEnglish() {
        assertThat(AdminUserNoticeText.resolveLanguage("EN", "vi-VN,vi;q=0.9", "vi"))
                .isEqualTo("en");
        assertThat(AdminUserNoticeText.resolveLanguage(null, "fr-FR,vi;q=0.9,en;q=0.8", "en"))
                .isEqualTo("vi");
        assertThat(AdminUserNoticeText.resolveLanguage(null, "en;q=0.5,fr", "vi"))
                .isEqualTo("en");
        assertThat(AdminUserNoticeText.resolveLanguage(null, null, "vi-VN"))
                .isEqualTo("vi");
        assertThat(AdminUserNoticeText.resolveLanguage(null, "fr-FR", "fr"))
                .isEqualTo("en");
        assertThat(AdminUserNoticeText.resolveLanguage(null, "vi;q=0", "en"))
                .isEqualTo("en");

        ApiException invalid = catchThrowableOfType(
                () -> AdminUserNoticeText.resolveLanguage("fr", null, null), ApiException.class);
        assertThat(invalid.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }
}
