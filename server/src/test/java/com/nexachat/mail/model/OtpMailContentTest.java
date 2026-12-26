package com.nexachat.mail.model;

import com.nexachat.recovery.model.OtpPurpose;
import org.junit.jupiter.api.Test;
import java.util.Locale;
import static org.assertj.core.api.Assertions.assertThat;
public class OtpMailContentTest {

    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi");

    @Test
    public void everyPurposeCarriesTheCodeInSubjectFreeTextAndHtmlInAllSupportedLanguages() {
        Locale[] locales = {
                Locale.ENGLISH,
                VIETNAMESE,
                Locale.JAPANESE,
                Locale.KOREAN,
                Locale.SIMPLIFIED_CHINESE,
                Locale.forLanguageTag("es")
        };
        for (OtpPurpose purpose : OtpPurpose.values()) {
            for (Locale locale : locales) {
                OtpMailContent content = OtpMailContent.forCode(purpose, "482916", locale);

                assertThat(content.subject()).isNotBlank().doesNotContain("482916");
                assertThat(content.text()).contains("482916");
                assertThat(content.html()).contains(">482916<").startsWith("<!doctype html>");
                assertThat(content.text()).doesNotContain("http");
                assertThat(content.html()).doesNotContain("http", "<a ", "<img");
            }
        }
    }

    @Test
    public void newLocalesRenderDistinctLocalizedCopyAndHtmlLang() {
        OtpMailContent ja = OtpMailContent.forCode(OtpPurpose.RESET_PASSWORD, "482916", Locale.JAPANESE);
        OtpMailContent ko = OtpMailContent.forCode(OtpPurpose.RESET_PASSWORD, "482916", Locale.KOREAN);
        OtpMailContent zh = OtpMailContent.forCode(OtpPurpose.RESET_PASSWORD, "482916", Locale.forLanguageTag("zh-CN"));
        OtpMailContent es = OtpMailContent.forCode(OtpPurpose.RESET_PASSWORD, "482916", Locale.forLanguageTag("es-ES"));

        assertThat(ja.html()).contains("lang=\"ja\"");
        assertThat(ja.subject()).contains("パスワード");
        assertThat(ko.html()).contains("lang=\"ko\"");
        assertThat(ko.subject()).contains("비밀번호");
        assertThat(zh.html()).contains("lang=\"zh-CN\"");
        assertThat(zh.subject()).contains("密码");
        assertThat(es.html()).contains("lang=\"es\"");
        assertThat(es.subject()).contains("contraseña");
    }

    @Test
    public void aMessageIsWrittenInOneLanguageOnly() {
        OtpMailContent english = OtpMailContent.forCode(OtpPurpose.RESET_PASSWORD, "482916", Locale.ENGLISH);
        OtpMailContent vietnamese = OtpMailContent.forCode(OtpPurpose.RESET_PASSWORD, "482916", VIETNAMESE);

        assertThat(english.subject()).isEqualTo("Your NexaChat password reset code");
        assertThat(english.text()).contains("10 minutes").doesNotContain("phút", "Mã");
        assertThat(english.html()).contains("lang=\"en\"").doesNotContain("phút");
        assertThat(vietnamese.subject()).isEqualTo("Mã đặt lại mật khẩu NexaChat");
        assertThat(vietnamese.text()).contains("10 phút").doesNotContain("minutes", "Never share");
        assertThat(vietnamese.html()).contains("lang=\"vi\"").doesNotContain("minutes");
    }

    @Test
    public void anUnknownOrMissingLanguageFallsBackToEnglish() {
        assertThat(OtpMailContent.forCode(OtpPurpose.REGISTER_EMAIL, "111222", null).subject())
                .isEqualTo("Your NexaChat sign-up code");
        assertThat(OtpMailContent.forCode(OtpPurpose.REGISTER_EMAIL, "111222", Locale.FRENCH).subject())
                .isEqualTo("Your NexaChat sign-up code");
    }

    @Test
    public void deletionMessageWarnsNotToShareTheCode() {
        OtpMailContent english = OtpMailContent.forCode(OtpPurpose.DELETE_ACCOUNT, "482916", Locale.ENGLISH);

        assertThat(english.text()).contains("permanently delete", "Never share this code");
    }

    @Test
    public void htmlEscapesWhateverItIsGiven() {
        OtpMailContent content = OtpMailContent.forCode(OtpPurpose.REGISTER_EMAIL, "<b>&", Locale.ENGLISH);

        assertThat(content.html()).contains("&lt;b&gt;&amp;").doesNotContain("<b>&<");
    }
}
