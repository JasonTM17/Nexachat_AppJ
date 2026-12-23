package com.nexachat.social;

import com.nexachat.mail.AnnouncementEmail;
import com.nexachat.mail.AnnouncementEmailCategory;
import com.nexachat.mail.EmailRecipient;
import com.nexachat.mail.MailSender;
import com.nexachat.mail.OtpEmail;
import com.nexachat.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AnnouncementEmailListenerTest {

    private static final Instant PUBLISHED_AT = Instant.parse("2026-12-23T10:00:00Z");

    @Test
    void broadcastsToAllVerifiedRecipientsWithRevisionScopedIdempotencyKeysAndContinuesOnFailure() {
        UserRepository userRepository = mock(UserRepository.class);
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        UUID u3 = UUID.randomUUID();
        when(userRepository.findActiveVerifiedEmailRecipients()).thenReturn(List.of(
                new EmailRecipient(u1, "one@example.com", "One"),
                new EmailRecipient(u2, "bad@example.com", "Two"),
                new EmailRecipient(u3, "three@example.com", "Three")));

        AppUpdateProperties appUpdate = new AppUpdateProperties(
                true, 130, "1.3.0", 120, "2026-12-23", 15,
                "https://nexachat.io.vn/app.apk", "abc", "Bug fixes");
        RecordingMailSender sender = new RecordingMailSender(true, "bad@example.com");
        AnnouncementEmailListener listener = new AnnouncementEmailListener(
                sender, userRepository, Runnable::run, appUpdate, Duration.ZERO);

        AnnouncementPublishedEvent event = new AnnouncementPublishedEvent(
                7L,
                AnnouncementEmailCategory.APP_UPDATE,
                new SocialSettingsService.Announcement("Cập nhật mới", "Nội dung", "New update", "Body"),
                PUBLISHED_AT);

        listener.onAnnouncementPublished(event);

        assertThat(sender.sent).hasSize(2);
        assertThat(sender.sent.get(0).idempotencyKey()).isEqualTo("announce-rev-7-" + u1);
        assertThat(sender.sent.get(0).appVersionName()).isEqualTo("1.3.0");
        assertThat(sender.sent.get(0).downloadUrl()).isEqualTo("https://nexachat.io.vn/app.apk");
        assertThat(sender.sent.get(0).category()).isEqualTo(AnnouncementEmailCategory.APP_UPDATE);
        assertThat(sender.sent.get(1).idempotencyKey()).isEqualTo("announce-rev-7-" + u3);
    }

    @Test
    void skipsWhenMailUnavailableAndSwallowsQueueRejection() {
        UserRepository userRepository = mock(UserRepository.class);
        AnnouncementPublishedEvent event = new AnnouncementPublishedEvent(
                2L,
                AnnouncementEmailCategory.IMPORTANT,
                new SocialSettingsService.Announcement("Tiêu đề", "Nội dung", "Title", "Body"),
                PUBLISHED_AT);

        RecordingMailSender unavailable = new RecordingMailSender(false, null);
        new AnnouncementEmailListener(unavailable, userRepository, Runnable::run, null, Duration.ZERO)
                .onAnnouncementPublished(event);
        verifyNoInteractions(userRepository);
        assertThat(unavailable.sent).isEmpty();

        TaskExecutor rejecting = task -> {
            throw new RejectedExecutionException("full");
        };
        RecordingMailSender available = new RecordingMailSender(true, null);
        assertThatCode(() -> new AnnouncementEmailListener(available, userRepository, rejecting, null, Duration.ZERO)
                .onAnnouncementPublished(event)).doesNotThrowAnyException();
        assertThat(available.sent).isEmpty();
    }

    @Test
    void eventToStringOmitsAnnouncementBody() {
        AnnouncementPublishedEvent event = new AnnouncementPublishedEvent(
                5L,
                AnnouncementEmailCategory.SECURITY,
                new SocialSettingsService.Announcement("Secret VI", "Private body", "Secret EN", "Private EN"),
                PUBLISHED_AT);

        assertThat(event.toString()).doesNotContain("Secret VI", "Private body", "Secret EN");
    }

    private static final class RecordingMailSender implements MailSender {
        private final boolean available;
        private final String failRecipient;
        private final List<AnnouncementEmail> sent = new ArrayList<>();

        private RecordingMailSender(boolean available, String failRecipient) {
            this.available = available;
            this.failRecipient = failRecipient;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public void sendOtp(OtpEmail email) {
            throw new AssertionError("Unexpected OTP send");
        }

        @Override
        public void sendAnnouncement(AnnouncementEmail email) {
            if (failRecipient != null && failRecipient.equals(email.recipient())) {
                throw new IllegalStateException("bounced");
            }
            sent.add(email);
        }
    }
}
