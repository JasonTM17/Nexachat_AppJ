package com.nexachat.auth.google.listener;

import com.nexachat.auth.google.event.GoogleAccountCreatedEvent;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.mail.model.WelcomeEmail;
import com.nexachat.mail.service.MailSender;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
class GoogleWelcomeEmailListenerTest {

    private static final Instant NOW = Instant.parse("2026-12-23T09:00:00Z");

    @Test
    void skipsByDefaultWhenEmailNotificationsAreNotOptedIn() {
        RecordingMailSender sender = new RecordingMailSender(true, false);
        UserRepository users = mock(UserRepository.class);
        UUID userId = UUID.randomUUID();
        User user = User.createGoogleOnly("New User", "new.user@example.com", NOW);
        when(users.findByIdAndDeletedAtIsNull(userId)).thenReturn(Optional.of(user));
        GoogleWelcomeEmailListener listener = new GoogleWelcomeEmailListener(sender, users, Runnable::run);

        listener.onGoogleAccountCreated(new GoogleAccountCreatedEvent(
                userId, "new.user@example.com", "New User", NOW, Locale.forLanguageTag("vi-VN")));

        assertThat(sender.welcomes).isEmpty();
    }

    @Test
    void dispatchesWelcomeEmailWhenOptedInWithAccountScopedIdempotencyKey() {
        RecordingMailSender sender = new RecordingMailSender(true, false);
        UserRepository users = mock(UserRepository.class);
        UUID userId = UUID.randomUUID();
        User user = User.createGoogleOnly("New User", "new.user@example.com", NOW);
        user.changeEmailNotificationsEnabled(true);
        when(users.findByIdAndDeletedAtIsNull(userId)).thenReturn(Optional.of(user));
        TaskExecutor direct = Runnable::run;
        GoogleWelcomeEmailListener listener = new GoogleWelcomeEmailListener(sender, users, direct);
        Locale vi = Locale.forLanguageTag("vi-VN");

        listener.onGoogleAccountCreated(new GoogleAccountCreatedEvent(
                userId, "new.user@example.com", "New User", NOW, vi));

        assertThat(sender.welcomes).hasSize(1);
        WelcomeEmail sent = sender.welcomes.get(0);
        assertThat(sent.recipient()).isEqualTo("new.user@example.com");
        assertThat(sent.displayName()).isEqualTo("New User");
        assertThat(sent.createdAt()).isEqualTo(NOW);
        assertThat(sent.locale()).isEqualTo(vi);
        assertThat(sent.idempotencyKey()).isEqualTo("welcome-google-" + userId);
    }

    @Test
    void skipsSilentlyWhenMailDeliveryIsUnavailable() {
        RecordingMailSender sender = new RecordingMailSender(false, false);
        UserRepository users = mock(UserRepository.class);
        GoogleWelcomeEmailListener listener = new GoogleWelcomeEmailListener(sender, users, Runnable::run);

        listener.onGoogleAccountCreated(new GoogleAccountCreatedEvent(
                UUID.randomUUID(), "new.user@example.com", "New User", NOW, Locale.ENGLISH));

        assertThat(sender.welcomes).isEmpty();
    }

    @Test
    void swallowsDeliveryFailureAndQueueRejection() {
        UserRepository users = mock(UserRepository.class);
        UUID userId = UUID.randomUUID();
        User optedIn = User.createGoogleOnly("New User", "new.user@example.com", NOW);
        optedIn.changeEmailNotificationsEnabled(true);
        when(users.findByIdAndDeletedAtIsNull(userId)).thenReturn(Optional.of(optedIn));

        RecordingMailSender failingSender = new RecordingMailSender(true, true);
        GoogleWelcomeEmailListener listenerWithFailingMail =
                new GoogleWelcomeEmailListener(failingSender, users, Runnable::run);
        assertThatCode(() -> listenerWithFailingMail.onGoogleAccountCreated(
                new GoogleAccountCreatedEvent(
                        userId, "new.user@example.com", "New User", NOW, Locale.ENGLISH)))
                .doesNotThrowAnyException();

        TaskExecutor rejectingExecutor = task -> {
            throw new RejectedExecutionException("full");
        };
        RecordingMailSender sender = new RecordingMailSender(true, false);
        GoogleWelcomeEmailListener listenerWithFullQueue =
                new GoogleWelcomeEmailListener(sender, users, rejectingExecutor);
        assertThatCode(() -> listenerWithFullQueue.onGoogleAccountCreated(
                new GoogleAccountCreatedEvent(
                        userId, "new.user@example.com", "New User", NOW, Locale.ENGLISH)))
                .doesNotThrowAnyException();
        assertThat(sender.welcomes).isEmpty();
    }

    @Test
    void eventToStringOmitsEmailAndDisplayName() {
        GoogleAccountCreatedEvent event = new GoogleAccountCreatedEvent(
                UUID.randomUUID(), "secret@example.com", "Private Name", NOW, Locale.ENGLISH);

        assertThat(event.toString()).doesNotContain("secret@example.com", "Private Name");
    }

    private static final class RecordingMailSender implements MailSender {
        private final boolean available;
        private final boolean failSend;
        private final List<WelcomeEmail> welcomes = new ArrayList<>();

        private RecordingMailSender(boolean available, boolean failSend) {
            this.available = available;
            this.failSend = failSend;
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
        public void sendWelcome(WelcomeEmail email) {
            if (failSend) {
                throw new IllegalStateException("provider failure");
            }
            welcomes.add(email);
        }
    }
}
