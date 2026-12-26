package com.nexachat.mail.model;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Locale;
import static org.assertj.core.api.Assertions.assertThat;
class WelcomeMailContentTest {

    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final Instant CREATED_AT = Instant.parse("2026-12-23T09:15:00Z");

    @Test
    void buildsCleanSingleLanguageVietnameseWelcomeTemplate() {
        WelcomeMailContent content = WelcomeMailContent.forGoogleSignUp(
                "Minh Anh", "minh.anh@example.com", CREATED_AT, VIETNAMESE);

        assertThat(content.subject()).isEqualTo("Chào mừng bạn đến với NexaChat");
        assertThat(content.html())
                .startsWith("<!doctype html>")
                .contains("lang=\"vi\"")
                .contains("#733D66")
                .contains("Chào mừng Minh Anh đến với NexaChat!")
                .contains("minh.anh@example.com")
                .contains("Google OAuth (Đã xác minh)")
                .contains("23/12/2026 09:15 UTC")
                .contains("https://nexachat.io.vn")
                .contains("Mở NexaChat")
                .contains("Không phải bạn thực hiện?")
                .doesNotContain("<img")
                .doesNotContain("Welcome to NexaChat")
                .doesNotContain("Open NexaChat");
        assertThat(content.text())
                .contains("Chào mừng Minh Anh đến với NexaChat!")
                .contains("minh.anh@example.com")
                .contains("23/12/2026 09:15 UTC")
                .contains("https://nexachat.io.vn")
                .doesNotContain("Welcome to NexaChat");
    }

    @Test
    void buildsCleanSingleLanguageEnglishWelcomeTemplate() {
        WelcomeMailContent content = WelcomeMailContent.forGoogleSignUp(
                "Alex", "alex@example.com", CREATED_AT, Locale.ENGLISH);

        assertThat(content.subject()).isEqualTo("Welcome to NexaChat");
        assertThat(content.html())
                .startsWith("<!doctype html>")
                .contains("lang=\"en\"")
                .contains("Welcome to NexaChat, Alex!")
                .contains("alex@example.com")
                .contains("Google OAuth (Verified)")
                .contains("Dec 23, 2026 at 09:15 UTC")
                .contains("https://nexachat.io.vn")
                .contains("Open NexaChat")
                .doesNotContain("<img")
                .doesNotContain("Chào mừng");
        assertThat(content.text())
                .contains("Welcome to NexaChat, Alex!")
                .contains("alex@example.com")
                .contains("https://nexachat.io.vn")
                .doesNotContain("Chào mừng");
    }

    @Test
    void fallsBackToGenericGreetingAndEnglishWhenFieldsMissing() {
        WelcomeMailContent content = WelcomeMailContent.forGoogleSignUp(
                "   \r\n\t ", "user@example.com", CREATED_AT, null);

        assertThat(content.subject()).isEqualTo("Welcome to NexaChat");
        assertThat(content.html()).contains("Welcome to NexaChat!");
        assertThat(content.text()).contains("Welcome to NexaChat!");
    }

    @Test
    void escapesHtmlAndStripsControlCharactersInDynamicFields() {
        WelcomeMailContent content = WelcomeMailContent.forGoogleSignUp(
                "<script>alert(1)</script>\r\n\"&'",
                "a<b>&\"'@example.com",
                CREATED_AT,
                VIETNAMESE);

        assertThat(content.html())
                .contains("&lt;script&gt;alert(1)&lt;/script&gt; &quot;&amp;&#39;")
                .contains("a&lt;b&gt;&amp;&quot;&#39;@example.com")
                .doesNotContain("<script>");
    }

    @Test
    void buildsLocalizedWelcomeTemplatesForJapaneseKoreanChineseAndSpanish() {
        WelcomeMailContent ja = WelcomeMailContent.forGoogleSignUp("Kenji", "k@example.com", CREATED_AT, Locale.JAPANESE);
        WelcomeMailContent ko = WelcomeMailContent.forGoogleSignUp("Minji", "m@example.com", CREATED_AT, Locale.KOREAN);
        WelcomeMailContent zh = WelcomeMailContent.forGoogleSignUp("Wei", "w@example.com", CREATED_AT, Locale.forLanguageTag("zh-Hans-CN"));
        WelcomeMailContent es = WelcomeMailContent.forGoogleSignUp("Sofía", "s@example.com", CREATED_AT, Locale.forLanguageTag("es-ES"));

        assertThat(ja.html()).contains("lang=\"ja\"").contains("Kenji さん").contains("2026-12-23 09:15 UTC");
        assertThat(ko.html()).contains("lang=\"ko\"").contains("Minji님").contains("2026-12-23 09:15 UTC");
        assertThat(zh.html()).contains("lang=\"zh-CN\"").contains("欢迎您，Wei").contains("2026-12-23 09:15 UTC");
        assertThat(es.html()).contains("lang=\"es\"").contains("Sofía").contains("Dec 23, 2026 at 09:15 UTC");
    }

    @Test
    void welcomeEmailToStringOmitsRecipientAndDisplayName() {
        WelcomeEmail email = new WelcomeEmail(
                "private@example.com", "Secret Name", CREATED_AT, VIETNAMESE, "welcome-google-1");

        assertThat(email.toString()).doesNotContain("private@example.com", "Secret Name");
    }

    @Test
    void includesLocalizedUnsubscribeFooterWhenProvided() {
        String unsub = "https://api.nexachat.io.vn/api/v1/mail/unsubscribe?token=v1.xyz";
        WelcomeMailContent vi = WelcomeMailContent.forGoogleSignUp(
                "An", "an@example.com", CREATED_AT, VIETNAMESE, unsub);
        assertThat(vi.html()).contains("Hủy nhận thông báo qua email").contains(unsub);
        assertThat(vi.text()).contains("Hủy nhận thông báo qua email: " + unsub);

        WelcomeMailContent en = WelcomeMailContent.forGoogleSignUp(
                "Alex", "alex@example.com", CREATED_AT, Locale.ENGLISH, unsub);
        assertThat(en.html()).contains("Unsubscribe from email notifications").contains(unsub);
    }
}
