package com.nexachat.mail;

import com.nexachat.recovery.model.OtpPurpose;
import jakarta.mail.Session;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import com.nexachat.mail.config.MailProperties;
import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.AnnouncementEmailCategory;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.mail.model.WelcomeEmail;
import com.nexachat.mail.service.ResendMailSender;
import com.nexachat.mail.service.SmtpMailSender;
public class MailSendersTest {

    private static final String ENDPOINT = "https://api.resend.com/emails";
    private static final String FROM = "NexaChat <no-reply@example.com>";
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");

    @Test
    public void resendSendsOneMessageInTheRequestLanguageWithTheCodeAndNoLinks() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);

        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(header("Idempotency-Key", "otp-abc"))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("\"to\":[\"owner@example.com\"]"),
                        org.hamcrest.Matchers.containsString("123456"),
                        org.hamcrest.Matchers.containsString("10 phút"),
                        org.hamcrest.Matchers.containsString("\"Auto-Submitted\":\"auto-generated\""),
                        org.hamcrest.Matchers.containsString("\"value\":\"reset_password\""),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("10 minutes")),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("http")))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sender.sendOtp(new OtpEmail("owner@example.com", OtpPurpose.RESET_PASSWORD, "123456", VIETNAMESE, "otp-abc"));
        server.verify();
    }

    @Test
    public void resendRetriesOnceAfterAServerErrorWithTheSameIdempotencyKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);
        server.expect(requestTo(ENDPOINT)).andExpect(header("Idempotency-Key", "otp-1"))
                .andRespond(withServerError());
        server.expect(requestTo(ENDPOINT)).andExpect(header("Idempotency-Key", "otp-1"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sender.sendOtp(new OtpEmail("owner@example.com", OtpPurpose.REGISTER_EMAIL, "654321",
                Locale.ENGLISH, "otp-1"));
        server.verify();
    }

    @Test
    public void resendRetriesARateLimitOnceThenGivesUp() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);
        server.expect(requestTo(ENDPOINT)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(ENDPOINT)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> sender.sendOtp(new OtpEmail("owner@example.com", OtpPurpose.DELETE_ACCOUNT,
                "654321", Locale.ENGLISH, "otp-2")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Resend delivery failed with status 429");
        server.verify();
    }

    @Test
    public void resendDoesNotRetryARejectedMessageAndNeverLeaksTheCodeOrRecipient() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);
        server.expect(requestTo(ENDPOINT)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"name\":\"validation_error\",\"message\":\"owner@example.com 654321\"}"));

        assertThatThrownBy(() -> sender.sendOtp(new OtpEmail("owner@example.com", OtpPurpose.VERIFY_EMAIL,
                "654321", Locale.ENGLISH, "otp-3")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Resend delivery failed with status 422")
                .satisfies(thrown -> assertThat(String.valueOf(thrown)).doesNotContain("654321", "owner@example.com"));
        server.verify();
    }

    @Test
    public void otpEmailKeepsTheCodeOutOfItsStringForm() {
        OtpEmail email = new OtpEmail("owner@example.com", OtpPurpose.RESET_PASSWORD, "123456",
                Locale.ENGLISH, "otp-4");

        assertThat(email.toString()).doesNotContain("123456", "owner@example.com");
    }

    @Test
    public void smtpCreatesUtf8PlainAndHtmlBodiesInTheRequestLanguage() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(javaMailSender.createMimeMessage()).thenReturn(message);
        MailProperties properties = new MailProperties("smtp", "",
                new MailProperties.Smtp("smtp.gmail.com", 587, "account", "app-password",
                        "NexaChat <mail@example.com>"),
                new MailProperties.Resend(""));
        SmtpMailSender sender = new SmtpMailSender(javaMailSender, properties);

        assertThat(sender.isAvailable()).isTrue();
        sender.sendOtp(new OtpEmail("owner@example.com", OtpPurpose.VERIFY_EMAIL, "123456", VIETNAMESE, null));
        verify(javaMailSender).send(message);

        message.saveChanges();
        List<String> bodies = new ArrayList<>();
        collectTextParts(message, bodies);
        assertThat(bodies).hasSize(2);
        for (String body : bodies) {
            assertThat(body).contains("123456", "Xác minh email khôi phục", "10 phút");
            assertThat(body).doesNotContain("http", "10 minutes");
        }
        assertThat(message.getHeader("Auto-Submitted")).containsExactly("auto-generated");

        MailProperties unconfigured = new MailProperties("smtp", "", null, null);
        assertThat(new SmtpMailSender(javaMailSender, unconfigured).isAvailable()).isFalse();
        assertThat(new ResendMailSender(RestClient.builder().build(), "", "").isAvailable()).isFalse();
    }

    @Test
    void resendSendsWelcomeEmailWithGoogleTagsAndIdempotencyKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);

        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(header("Idempotency-Key", "welcome-google-u1"))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("\"to\":[\"new@example.com\"]"),
                        org.hamcrest.Matchers.containsString("Chào mừng bạn đến với NexaChat"),
                        org.hamcrest.Matchers.containsString("\"value\":\"welcome\""),
                        org.hamcrest.Matchers.containsString("\"value\":\"google\""),
                        org.hamcrest.Matchers.containsString("https://nexachat.io.vn"))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sender.sendWelcome(new WelcomeEmail(
                "new@example.com", "Minh Anh", Instant.parse("2026-12-23T09:00:00Z"),
                VIETNAMESE, "welcome-google-u1"));
        server.verify();
    }

    @Test
    void resendSendsAnnouncementEmailWithCategoryTagAndIdempotencyKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);

        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(header("Idempotency-Key", "announce-rev-9-u1"))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("\"to\":[\"member@example.com\"]"),
                        org.hamcrest.Matchers.containsString("v1.3.0"),
                        org.hamcrest.Matchers.containsString("\"Auto-Submitted\":\"auto-generated\""),
                        org.hamcrest.Matchers.containsString("\"value\":\"announcement\""),
                        org.hamcrest.Matchers.containsString("\"value\":\"app_update\""),
                        org.hamcrest.Matchers.containsString("https://nexachat.io.vn/app.apk"))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sender.sendAnnouncement(new AnnouncementEmail(
                "member@example.com", "Minh Anh", AnnouncementEmailCategory.APP_UPDATE,
                "Cập nhật lớn", "Nội dung VI", "Big update", "Body EN",
                "1.3.0", "Notes", "https://nexachat.io.vn/app.apk",
                Instant.parse("2026-12-23T10:00:00Z"), "announce-rev-9-u1"));
        server.verify();
    }

    @Test
    void smtpSendsWelcomeAndAnnouncementMultipartBodies() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        MimeMessage welcomeMessage = new MimeMessage(Session.getInstance(new Properties()));
        MimeMessage announcementMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(javaMailSender.createMimeMessage()).thenReturn(welcomeMessage, announcementMessage);
        MailProperties properties = new MailProperties("smtp", "",
                new MailProperties.Smtp("smtp.gmail.com", 587, "account", "app-password",
                        "NexaChat <mail@example.com>"),
                new MailProperties.Resend(""));
        SmtpMailSender sender = new SmtpMailSender(javaMailSender, properties);

        sender.sendWelcome(new WelcomeEmail(
                "new@example.com", "Alex", Instant.parse("2026-12-23T09:00:00Z"),
                Locale.ENGLISH, "welcome-google-u2"));
        sender.sendAnnouncement(new AnnouncementEmail(
                "member@example.com", "Alex", AnnouncementEmailCategory.IMPORTANT,
                "Thông báo bảo trì", "Nội dung VI", "Maintenance", "Body EN",
                null, null, null, Instant.parse("2026-12-23T10:00:00Z"), "announce-rev-1-u2"));

        verify(javaMailSender).send(welcomeMessage);
        verify(javaMailSender).send(announcementMessage);

        welcomeMessage.saveChanges();
        List<String> welcomeBodies = new ArrayList<>();
        collectTextParts(welcomeMessage, welcomeBodies);
        assertThat(welcomeBodies).hasSize(2);
        assertThat(welcomeBodies).allSatisfy(b -> assertThat(b).contains("Welcome to NexaChat, Alex!"));

        announcementMessage.saveChanges();
        List<String> announcementBodies = new ArrayList<>();
        collectTextParts(announcementMessage, announcementBodies);
        assertThat(announcementBodies).hasSize(2);
        assertThat(announcementBodies).allSatisfy(b -> assertThat(b).contains("Thông báo bảo trì", "Maintenance"));
    }

    @Test
    void resendAttachesRfc8058HeadersOnlyWhenUnsubscribeUrlPresent() {
        String unsub = "https://api.nexachat.io.vn/api/v1/mail/unsubscribe?token=v1.tok";
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSender sender = new ResendMailSender(builder.build(), "test-api-key", FROM, Duration.ZERO);

        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("\"List-Unsubscribe\":\"<" + unsub + ">\""),
                        org.hamcrest.Matchers.containsString("\"List-Unsubscribe-Post\":\"List-Unsubscribe=One-Click\""))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sender.sendAnnouncement(new AnnouncementEmail(
                "member@example.com", "Alex", AnnouncementEmailCategory.APP_UPDATE,
                "Cập nhật", "VI", "Update", "EN",
                "1.2.126", "Notes", "https://nexachat.io.vn/app.apk",
                Instant.parse("2026-12-26T10:00:00Z"), "announce-unsub-1",
                null, 0, 0, "en", unsub));
        server.verify();

        server.reset();
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("List-Unsubscribe"))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        sender.sendOtp(new OtpEmail(
                "member@example.com", OtpPurpose.RESET_PASSWORD, "123456",
                Locale.ENGLISH, "otp-1"));
        server.verify();
    }

    private static void collectTextParts(Part part, List<String> output) throws Exception {
        if (part.isMimeType("text/plain") || part.isMimeType("text/html")) {
            output.add(part.getContent().toString());
            return;
        }
        Object content = part.getContent();
        if (content instanceof jakarta.mail.Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                collectTextParts(multipart.getBodyPart(index), output);
            }
        }
    }
}
