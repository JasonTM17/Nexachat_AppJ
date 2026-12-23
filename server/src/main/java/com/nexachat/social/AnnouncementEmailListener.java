package com.nexachat.social;

import com.nexachat.mail.AnnouncementEmail;
import com.nexachat.mail.EmailRecipient;
import com.nexachat.mail.MailSender;
import com.nexachat.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

/**
 * Broadcasts published important notices and app-update announcements asynchronously
 * after the publish transaction commits. Delivery is paced and best-effort per recipient
 * so one bouncing address or provider hiccup never interrupts other users or admin saves.
 */
@Component
public class AnnouncementEmailListener {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementEmailListener.class);
    static final Duration DEFAULT_PACE_DELAY = Duration.ofMillis(150);

    private final MailSender mailSender;
    private final UserRepository userRepository;
    private final TaskExecutor taskExecutor;
    private final @Nullable AppUpdateProperties appUpdateProperties;
    private final Duration paceDelay;

    @Autowired
    public AnnouncementEmailListener(MailSender mailSender,
                                     UserRepository userRepository,
                                     @Qualifier("otpMailTaskExecutor") TaskExecutor taskExecutor,
                                     @Nullable AppUpdateProperties appUpdateProperties) {
        this(mailSender, userRepository, taskExecutor, appUpdateProperties, DEFAULT_PACE_DELAY);
    }

    AnnouncementEmailListener(MailSender mailSender,
                              UserRepository userRepository,
                              TaskExecutor taskExecutor,
                              @Nullable AppUpdateProperties appUpdateProperties,
                              Duration paceDelay) {
        this.mailSender = mailSender;
        this.userRepository = userRepository;
        this.taskExecutor = taskExecutor;
        this.appUpdateProperties = appUpdateProperties;
        this.paceDelay = paceDelay == null ? Duration.ZERO : paceDelay;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAnnouncementPublished(AnnouncementPublishedEvent event) {
        if (event == null || event.announcement() == null) {
            return;
        }
        if (!mailSender.isAvailable()) {
            log.debug("Skipping announcement email broadcast for revision={}: mail delivery is unavailable",
                    event.revision());
            return;
        }
        try {
            taskExecutor.execute(() -> dispatchAll(event));
        } catch (RejectedExecutionException exception) {
            log.warn("Announcement email queue is unavailable for revision={}", event.revision());
        }
    }

    private void dispatchAll(AnnouncementPublishedEvent event) {
        List<EmailRecipient> recipients;
        try {
            recipients = userRepository.findActiveVerifiedEmailRecipients();
        } catch (RuntimeException exception) {
            log.warn("Failed to load recipients for announcement email revision={}", event.revision());
            return;
        }
        if (recipients.isEmpty()) {
            log.info("Announcement email broadcast skipped: revision={} category={} recipients=0",
                    event.revision(), event.category());
            return;
        }

        SocialSettingsService.AppUpdateInfo appUpdate = appUpdateProperties == null
                ? null
                : appUpdateProperties.toPublicInfo();
        String versionName = appUpdate == null ? null : appUpdate.latestVersionName();
        String releaseNotes = appUpdate == null ? null : appUpdate.releaseNotes();
        String downloadUrl = appUpdate == null ? null : appUpdate.apkUrl();
        SocialSettingsService.Announcement copy = event.announcement();

        int sent = 0;
        int failed = 0;
        int skipped = 0;
        for (int index = 0; index < recipients.size(); index++) {
            EmailRecipient recipient = recipients.get(index);
            if (recipient == null || recipient.email() == null || recipient.email().isBlank()) {
                skipped++;
                continue;
            }
            AnnouncementEmail message = new AnnouncementEmail(
                    recipient.email(),
                    recipient.displayName(),
                    event.category(),
                    copy.titleVi(),
                    copy.bodyVi(),
                    copy.titleEn(),
                    copy.bodyEn(),
                    versionName,
                    releaseNotes,
                    downloadUrl,
                    event.publishedAt(),
                    "announce-rev-" + event.revision() + "-" + recipient.userId());
            try {
                mailSender.sendAnnouncement(message);
                sent++;
            } catch (RuntimeException exception) {
                failed++;
            }
            if (index < recipients.size() - 1 && !paceDelay.isZero() && !paceDelay.isNegative()) {
                try {
                    Thread.sleep(paceDelay.toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    log.warn("Announcement email broadcast interrupted: revision={} sent={} failed={} skipped={}",
                            event.revision(), sent, failed, skipped);
                    return;
                }
            }
        }
        log.info("Announcement email broadcast finished: revision={} category={} sent={} failed={} skipped={}",
                event.revision(), event.category(), sent, failed, skipped);
    }
}
