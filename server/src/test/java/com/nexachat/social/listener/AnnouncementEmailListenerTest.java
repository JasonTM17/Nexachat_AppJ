package com.nexachat.social.listener;

import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.AnnouncementEmailCategory;
import com.nexachat.mail.model.EmailRecipient;
import com.nexachat.mail.service.MailSender;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.recovery.config.OtpMailDispatchConfiguration;
import com.nexachat.recovery.model.OtpMail;
import com.nexachat.recovery.model.OtpPurpose;
import com.nexachat.recovery.support.OtpMailDispatcher;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.social.config.AnnouncementMailConfiguration;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.event.AnnouncementPublishedEvent;
import com.nexachat.social.service.SocialSettingsService;
import com.nexachat.social.support.MailBroadcastLog;
class AnnouncementEmailListenerTest {

    private static final Instant PUBLISHED_AT = Instant.parse("2026-12-23T10:00:00Z");
    private static final String SHA = "6b4092f32af8f3d3c90dcce823b740ac60583e14d9d7b07e9248b753438676af";

    @Test
    void broadcastsToAllVerifiedRecipientsWithTelemetryAndExtendedReleaseFields() {
        UserRepository userRepository = mock(UserRepository.class);
        MailBroadcastLog broadcastLog = mock(MailBroadcastLog.class);
        UUID logId = UUID.randomUUID();
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        UUID u3 = UUID.randomUUID();
        when(userRepository.findActiveVerifiedEmailRecipients()).thenReturn(List.of(
                new EmailRecipient(u1, "one@example.com", "One"),
                new EmailRecipient(u2, "bad@example.com", "Two"),
                new EmailRecipient(u3, "three@example.com", "Three")));
        when(broadcastLog.start(
                eq("ANNOUNCEMENT"), eq("cms-rev-7"), eq(AnnouncementEmailCategory.APP_UPDATE),
                eq(130), eq("1.3.0"), eq(3), isNull())).thenReturn(logId);

        AppUpdateProperties appUpdate = new AppUpdateProperties(
                true, 130, "1.3.0", 120, "2026-12-23", 15,
                "https://nexachat.io.vn/app.apk", SHA, "Bug fixes");
        RecordingMailSender sender = new RecordingMailSender(true, "bad@example.com");
        AnnouncementEmailListener listener = new AnnouncementEmailListener(
                sender, userRepository, Runnable::run, appUpdate, broadcastLog, Duration.ZERO);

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
        assertThat(sender.sent.get(0).sha256()).isEqualTo(SHA);
        assertThat(sender.sent.get(0).minSupportedVersionCode()).isEqualTo(120);
        assertThat(sender.sent.get(0).gracePeriodDays()).isEqualTo(15);
        assertThat(sender.sent.get(0).category()).isEqualTo(AnnouncementEmailCategory.APP_UPDATE);
        assertThat(sender.sent.get(1).idempotencyKey()).isEqualTo("announce-rev-7-" + u3);
        verify(broadcastLog).finish(logId, "PARTIAL", 2, 1, 0);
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
    void autowiredConstructorsUseTheDedicatedAnnouncementExecutorBean() {
        int autowiredConstructors = 0;
        for (var constructor : AnnouncementEmailListener.class.getConstructors()) {
            if (!constructor.isAnnotationPresent(Autowired.class)) {
                continue;
            }
            autowiredConstructors++;
            String qualifier = null;
            for (var parameter : constructor.getParameters()) {
                if (TaskExecutor.class.isAssignableFrom(parameter.getType())) {
                    Qualifier annotation = parameter.getAnnotation(Qualifier.class);
                    qualifier = annotation == null ? null : annotation.value();
                }
            }
            assertThat(qualifier)
                    .as("constructor %s must inject the dedicated announcement executor", constructor)
                    .isEqualTo(AnnouncementMailConfiguration.EXECUTOR_BEAN);
        }
        assertThat(autowiredConstructors).isGreaterThanOrEqualTo(1);
        assertThat(AnnouncementMailConfiguration.EXECUTOR_BEAN).isNotEqualTo("otpMailTaskExecutor");
    }

    @Test
    void broadcastOnItsOwnExecutorNeverBlocksOrDropsOtpMail() throws Exception {
        TaskExecutor announcementExecutor = new AnnouncementMailConfiguration().announcementMailTaskExecutor();
        TaskExecutor otpExecutor = new OtpMailDispatchConfiguration().otpMailTaskExecutor();
        CountDownLatch broadcasting = new CountDownLatch(1);
        CountDownLatch releaseBroadcast = new CountDownLatch(1);
        CountDownLatch otpSent = new CountDownLatch(1);
        AtomicReference<String> broadcastThread = new AtomicReference<>();
        AtomicReference<String> otpThread = new AtomicReference<>();
        MailSender sender = new MailSender() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public void sendOtp(OtpEmail email) {
                otpThread.set(Thread.currentThread().getName());
                otpSent.countDown();
            }

            @Override
            public void sendAnnouncement(AnnouncementEmail email) {
                if (broadcastThread.compareAndSet(null, Thread.currentThread().getName())) {
                    broadcasting.countDown();
                }
                try {
                    assertThat(releaseBroadcast.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            UserRepository userRepository = mock(UserRepository.class);
            when(userRepository.findActiveVerifiedEmailRecipients())
                    .thenReturn(List.of(new EmailRecipient(UUID.randomUUID(), "one@example.com", "One")));
            AnnouncementEmailListener listener = new AnnouncementEmailListener(
                    sender, userRepository, announcementExecutor, null, Duration.ZERO);
            AnnouncementPublishedEvent event = new AnnouncementPublishedEvent(
                    9L,
                    AnnouncementEmailCategory.IMPORTANT,
                    new SocialSettingsService.Announcement("Tiêu đề", "Nội dung", "Title", "Body"),
                    PUBLISHED_AT);

            listener.onAnnouncementPublished(event);
            assertThat(broadcasting.await(5, TimeUnit.SECONDS)).isTrue();

            // While the broadcast thread is pinned inside a paced send, OTP mail
            // dispatched through the shared recovery path must complete immediately.
            OtpMailDispatcher dispatcher = new OtpMailDispatcher(sender, otpExecutor);
            dispatcher.dispatchPublicRequest(OtpPurpose.RESET_PASSWORD,
                    () -> Optional.of(new OtpMail(UUID.randomUUID(), "user@example.com",
                            OtpPurpose.RESET_PASSWORD, "123456")),
                    mail -> { });
            assertThat(otpSent.await(3, TimeUnit.SECONDS))
                    .as("OTP mail must not wait behind a running announcement broadcast")
                    .isTrue();
            assertThat(broadcastThread.get()).startsWith("announcement-mail-");
            assertThat(otpThread.get()).startsWith("otp-mail-");
        } finally {
            releaseBroadcast.countDown();
            ((ThreadPoolTaskExecutor) announcementExecutor).shutdown();
            ((ThreadPoolTaskExecutor) otpExecutor).shutdown();
        }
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
