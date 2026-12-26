package com.nexachat.auth.google.listener;

import com.nexachat.auth.google.event.GoogleAccountCreatedEvent;
import com.nexachat.mail.model.WelcomeEmail;
import com.nexachat.mail.service.EmailUnsubscribeTokenService;
import com.nexachat.mail.service.MailSender;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.concurrent.RejectedExecutionException;
/**
 * Dispatches a welcome email strictly after the new Google account transaction commits,
 * and only when the user has explicitly opted in to email notifications.
 * Delivery is asynchronous and best-effort so mail outages never block or fail sign-in.
 */
@Component
public class GoogleWelcomeEmailListener {

    private static final Logger log = LoggerFactory.getLogger(GoogleWelcomeEmailListener.class);

    private final MailSender mailSender;
    private final UserRepository userRepository;
    private final TaskExecutor taskExecutor;
    private final @Nullable EmailUnsubscribeTokenService unsubscribeTokenService;

    public GoogleWelcomeEmailListener(MailSender mailSender,
                                      UserRepository userRepository,
                                      @Qualifier("otpMailTaskExecutor") TaskExecutor taskExecutor) {
        this(mailSender, userRepository, taskExecutor, null);
    }

    @Autowired
    public GoogleWelcomeEmailListener(MailSender mailSender,
                                      UserRepository userRepository,
                                      @Qualifier("otpMailTaskExecutor") TaskExecutor taskExecutor,
                                      @Nullable EmailUnsubscribeTokenService unsubscribeTokenService) {
        this.mailSender = mailSender;
        this.userRepository = userRepository;
        this.taskExecutor = taskExecutor;
        this.unsubscribeTokenService = unsubscribeTokenService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onGoogleAccountCreated(GoogleAccountCreatedEvent event) {
        if (event == null || event.email() == null || event.email().isBlank()) {
            return;
        }
        if (!mailSender.isAvailable()) {
            log.debug("Skipping welcome email for new Google account: mail delivery is unavailable");
            return;
        }
        boolean optedIn = event.userId() != null && userRepository.findByIdAndDeletedAtIsNull(event.userId())
                .map(User::isEmailNotificationsEnabled)
                .orElse(false);
        if (!optedIn) {
            log.debug("Skipping welcome email for new Google account: email notifications not opted in");
            return;
        }
        String unsubscribeUrl = (unsubscribeTokenService == null || event.userId() == null)
                ? null
                : unsubscribeTokenService.buildUnsubscribeUrl(event.userId());
        WelcomeEmail message = new WelcomeEmail(
                event.email(),
                event.displayName(),
                event.createdAt(),
                event.locale(),
                "welcome-google-" + event.userId(),
                unsubscribeUrl);
        try {
            taskExecutor.execute(() -> {
                try {
                    mailSender.sendWelcome(message);
                } catch (RuntimeException exception) {
                    log.warn("Welcome email delivery failed for new Google account");
                }
            });
        } catch (RejectedExecutionException exception) {
            log.warn("Welcome email queue is unavailable");
        }
    }
}
