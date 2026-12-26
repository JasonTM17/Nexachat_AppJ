package com.nexachat.mail.model;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
class AnnouncementMailContentTest {

    private static final Instant PUBLISHED_AT = Instant.parse("2026-12-23T10:30:00Z");
    private static final String FULL_SHA = "6b4092f32af8f3d3c90dcce823b740ac60583e14d9d7b07e9248b753438676af";

    @Test
    void buildsAppUpdateTemplateWithVersionBadgeBulletsFingerprintGraceAndDualCta() {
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
                "announce-rev-2-u1",
                FULL_SHA,
                1002050,
                15);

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
                .contains(">v1.3.0</span>")
                .contains("Sửa lỗi gọi video")
                .contains("Tăng tốc đồng bộ")
                .contains("6b4092f32af8f3d3…438676af")
                .contains("15 ngày")
                .contains("15 days")
                .contains("New release available")
                .contains("Line 1<br>Line 2")
                .contains("href=\"https://nexachat.io.vn/downloads/nexachat-1.3.0.apk\"")
                .contains("Tải bản cập nhật / Download Update")
                .contains("Hoặc mở NexaChat Web (nexachat.io.vn)")
                .doesNotContain("<img");
        assertThat(content.text())
                .contains("Phiên bản / Version: v1.3.0")
                .contains("- Sửa lỗi gọi video")
                .contains("- Tăng tốc đồng bộ")
                .contains("SHA-256: 6b4092f32af8f3d3…438676af")
                .contains("15 ngày")
                .contains("https://nexachat.io.vn/downloads/nexachat-1.3.0.apk")
                .contains("https://nexachat.io.vn")
                .contains("New release available");
    }

    @Test
    void splitsSemicolonReleaseNotesIntoCleanBulletsAndOmitsSecondaryLinkWhenUsingDefaultUrl() {
        AnnouncementEmail email = new AnnouncementEmail(
                "user@example.com",
                "Son",
                AnnouncementEmailCategory.APP_UPDATE,
                "Cập nhật v1.2.103",
                "Đã có phiên bản mới.",
                "Update v1.2.103",
                "A new release is ready.",
                "1.2.103",
                "Cải thiện giao diện chat; Tăng cường bảo mật; Sửa lỗi thông báo",
                "https://nexachat.io.vn",
                PUBLISHED_AT,
                "release-v1002103-u1",
                "not-a-hex-sha",
                0,
                0);

        AnnouncementMailContent content = AnnouncementMailContent.forAnnouncement(email);

        assertThat(AnnouncementMailContent.parseChangelogBullets(email.releaseNotes()))
                .containsExactly("Cải thiện giao diện chat", "Tăng cường bảo mật", "Sửa lỗi thông báo");
        assertThat(content.html())
                .contains("Cải thiện giao diện chat")
                .contains("Tăng cường bảo mật")
                .contains("Sửa lỗi thông báo")
                .doesNotContain("SHA-256:")
                .doesNotContain("Lưu ý nâng cấp")
                .doesNotContain("Hoặc mở NexaChat Web");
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

    @Test
    void rendersLocalizedSingleLanguageChromeAndUnsubscribeLinkForAllSixLocales() {
        String unsub = "https://api.nexachat.io.vn/api/v1/mail/unsubscribe?token=v1.abc";
        AnnouncementEmail ja = new AnnouncementEmail(
                "u@example.com", "Kenji", AnnouncementEmailCategory.APP_UPDATE,
                "Cập nhật mới", "Nội dung VI", "New Update", "English body",
                "1.2.126", "- Faster", "https://nexachat.io.vn/app.apk", PUBLISHED_AT,
                "k-ja", FULL_SHA, 1002050, 7, "ja", unsub);
        AnnouncementMailContent jaContent = AnnouncementMailContent.forAnnouncement(ja);
        assertThat(jaContent.html())
                .contains("lang=\"ja\"")
                .contains("Kenji さん、こんにちは。")
                .contains("リリースの詳細")
                .contains("メール通知をオフにする")
                .contains(unsub);
        assertThat(jaContent.text()).contains("メール通知をオフにする: " + unsub);

        AnnouncementEmail ko = new AnnouncementEmail(
                "u@example.com", "Minji", AnnouncementEmailCategory.SECURITY,
                "Bảo mật", "VI", "Security", "EN", null, null, null, PUBLISHED_AT,
                "k-ko", null, 0, 0, "ko", unsub);
        assertThat(AnnouncementMailContent.forAnnouncement(ko).html())
                .contains("lang=\"ko\"").contains("보안 알림").contains("이메일 알림 끄기");

        AnnouncementEmail zh = new AnnouncementEmail(
                "u@example.com", "Wei", AnnouncementEmailCategory.IMPORTANT,
                "VI", "VI", "Notice", "EN", null, null, null, PUBLISHED_AT,
                "k-zh", null, 0, 0, "zh-CN", unsub);
        assertThat(AnnouncementMailContent.forAnnouncement(zh).html())
                .contains("lang=\"zh-CN\"").contains("重要公告").contains("关闭邮件通知");

        AnnouncementEmail es = new AnnouncementEmail(
                "u@example.com", "Sofía", AnnouncementEmailCategory.IMPORTANT,
                "VI", "VI", "Aviso", "EN", null, null, null, PUBLISHED_AT,
                "k-es", null, 0, 0, "es", unsub);
        assertThat(AnnouncementMailContent.forAnnouncement(es).html())
                .contains("lang=\"es\"").contains("Aviso importante").contains("Desactivar notificaciones por correo");

        AnnouncementEmail vi = new AnnouncementEmail(
                "u@example.com", "An", AnnouncementEmailCategory.APP_UPDATE,
                "Cập nhật", "Chi tiết", "Update", "Details", "1.2.126", null, null, PUBLISHED_AT,
                "k-vi", null, 0, 0, "vi", unsub);
        assertThat(AnnouncementMailContent.forAnnouncement(vi).html())
                .contains("lang=\"vi\"").contains("Hủy nhận thông báo qua email")
                .doesNotContain(">English</div>");

        AnnouncementEmail en = new AnnouncementEmail(
                "u@example.com", "Alex", AnnouncementEmailCategory.APP_UPDATE,
                "Cập nhật", "Chi tiết", "Update", "Details", "1.2.126", null, null, PUBLISHED_AT,
                "k-en", null, 0, 0, "en", unsub);
        assertThat(AnnouncementMailContent.forAnnouncement(en).html())
                .contains("lang=\"en\"").contains("Unsubscribe from email notifications");
    }
}
