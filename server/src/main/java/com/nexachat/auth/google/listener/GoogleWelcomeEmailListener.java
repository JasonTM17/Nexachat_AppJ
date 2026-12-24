package com.nexachat.auth.google.listener;

import com.nexachat.mail.service.MailSender;
import com.nexachat.mail.model.WelcomeEmail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.concurrent.RejectedExecutionException;
import com.nexachat.auth.google.event.GoogleAccountCreatedEvent;
/**
 * Dispatches a welcome email strictly after the new Google account transaction commits.
 * Delivery is asynchronous and best-effort so mail outages never block or fail sign-in.
 */
@Component
public class GoogleWelcomeEmailListener {

    private static final Logger log = LoggerFactory.getLogger(GoogleWelcomeEmailListener.class);

    private final MailSender mailSender;
    private final TaskExecutor taskExecutor;

    public GoogleWelcomeEmailListener(MailSender mailSender,
                                      @Qualifier("otpMailTaskExecutor") TaskExecutor taskExecutor) {
        this.mailSender = mailSender;
        this.taskExecutor = taskExecutor;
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
        WelcomeEmail message = new WelcomeEmail(
                event.email(),
                event.displayName(),
                event.createdAt(),
                event.locale(),
                "welcome-google-" + event.userId());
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
