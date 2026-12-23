package com.nexachat.mail;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnnouncementMailContentTest {

    private static final Instant PUBLISHED_AT = Instant.parse("2026-12-23T10:30:00Z");

    @Test
    void buildsAppUpdateTemplateWithVersionCardAndSafeHttpsCta() {
        AnnouncementEmail email = new AnnouncementEmail(
                "user@example.com",
                "Minh Anh",
                AnnouncementEmailCategory.APP_UPDATE,
                "Bản cập nhật mới",
                "Dòng 1\nDòng 2",
                "New release available",
                "Line 1\nLine 2",
                "1.3.0",
                "- Sửa lỗi gọi video\n- Tăng tốc đồng bộ",
                "https://nexachat.io.vn/downloads/nexachat-1.3.0.apk",
                PUBLISHED_AT,
                "announce-rev-2-u1");

        AnnouncementMailContent content = AnnouncementMailContent.forAnnouncement(email);

        assertThat(content.subject()).isEqualTo("[NexaChat] v1.3.0 · Bản cập nhật mới");
        assertThat(content.html())
                .startsWith("<!doctype html>")
                .contains("max-width:560px")
                .contains("#733D66")
                .contains("Cập nhật ứng dụng · App Update")
                .contains("Xin chào Minh Anh / Hello Minh Anh,")
                .contains("23/12/2026 10:30 UTC")
                .contains("Dòng 1<br>Dòng 2")
                .contains("Phiên bản / Version: 1.3.0")
                .contains("- Sửa lỗi gọi video<br>- Tăng tốc đồng bộ")
                .contains("New release available")
                .contains("Line 1<br>Line 2")
                .contains("href=\"https://nexachat.io.vn/downloads/nexachat-1.3.0.apk\"")
                .contains("Tải bản cập nhật / Download Update")
                .doesNotContain("<img");
        assertThat(content.text())
                .contains("Phiên bản / Version: 1.3.0")
                .contains("https://nexachat.io.vn/downloads/nexachat-1.3.0.apk")
                .contains("New release available");
    }

    @Test
    void buildsSecurityTemplateWithCrimsonAccentAndReminder() {
        AnnouncementEmail email = new AnnouncementEmail(
                "user@example.com",
                "Alex",
                AnnouncementEmailCategory.SECURITY,
                "Cảnh báo bảo mật",
                "Vui lòng cập nhật ứng dụng ngay.",
                "Security Alert",
                "Please update your app now.",
                null,
                null,
                "javascript:alert(1)",
                PUBLISHED_AT,
                "announce-rev-3-u1");

        AnnouncementMailContent content = AnnouncementMailContent.forAnnouncement(email);

        assertThat(content.subject()).isEqualTo("[NexaChat · Bảo mật] Cảnh báo bảo mật");
        assertThat(content.html())
                .contains("#8C1D40")
                .contains("Thông báo bảo mật · Security Alert")
                .contains("Lưu ý bảo mật / Security reminder:")
                .contains("href=\"https://nexachat.io.vn\"")
                .doesNotContain("javascript:");
    }

    @Test
    void escapesHtmlInAllDynamicAnnouncementFields() {
        AnnouncementEmail email = new AnnouncementEmail(
                "user@example.com",
                "<b>User</b>\r\n",
                AnnouncementEmailCategory.IMPORTANT,
                "<script>x</script>\r\nTitle",
                "<img src=x onerror=alert(1)>",
                "<i>En</i>",
                "\"Quoted\" & 'single'",
                null,
                null,
                "http://insecure.example.com",
                PUBLISHED_AT,
                "announce-rev-4-u1");

        AnnouncementMailContent content = AnnouncementMailContent.forAnnouncement(email);

        assertThat(content.subject()).doesNotContain("\r", "\n");
        assertThat(content.html())
                .contains("&lt;b&gt;User&lt;/b&gt;")
                .contains("&lt;script&gt;x&lt;/script&gt; Title")
                .contains("&lt;img src=x onerror=alert(1)&gt;")
                .contains("&lt;i&gt;En&lt;/i&gt;")
                .contains("&quot;Quoted&quot; &amp; &#39;single&#39;")
                .contains("href=\"https://nexachat.io.vn\"")
                .doesNotContain("<img")
                .doesNotContain("<script>");
    }

    @Test
    void categoryResolutionAndPiiFreeToStrings() {
        assertThat(AnnouncementEmailCategory.parseOrDefault(null)).isEqualTo(AnnouncementEmailCategory.IMPORTANT);
        assertThat(AnnouncementEmailCategory.parseOrDefault(" app_update ")).isEqualTo(AnnouncementEmailCategory.APP_UPDATE);
        assertThat(AnnouncementEmailCategory.resolve(null, "Cập nhật phiên bản mới", "Update", true))
                .isEqualTo(AnnouncementEmailCategory.APP_UPDATE);
        assertThat(AnnouncementEmailCategory.resolve(null, "Thông báo bảo mật", "Notice", false))
                .isEqualTo(AnnouncementEmailCategory.SECURITY);
        assertThat(AnnouncementEmailCategory.resolve(null, "Lịch bảo trì hệ thống", "Maintenance window", false))
                .isEqualTo(AnnouncementEmailCategory.IMPORTANT);
        assertThatThrownBy(() -> AnnouncementEmailCategory.parseOrDefault("promo"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        EmailRecipient recipient = new EmailRecipient(UUID.randomUUID(), "secret@example.com", "Private Name");
        assertThat(recipient.toString()).doesNotContain("secret@example.com", "Private Name");

        AnnouncementEmail announcement = new AnnouncementEmail(
                "secret@example.com", "Private Name", AnnouncementEmailCategory.IMPORTANT,
                "Title", "Secret Body", "En", "Secret En", null, null, null, PUBLISHED_AT, "k1");
        assertThat(announcement.toString()).doesNotContain("secret@example.com", "Private Name", "Secret Body");
    }
}
