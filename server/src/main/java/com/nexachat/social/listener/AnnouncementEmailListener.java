package com.nexachat.social.listener;

import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.EmailRecipient;
import com.nexachat.mail.service.EmailUnsubscribeTokenService;
import com.nexachat.mail.service.MailSender;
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
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import com.nexachat.social.config.AnnouncementMailConfiguration;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.event.AnnouncementPublishedEvent;
import com.nexachat.social.service.AppUpdateEmailAnnouncer;
import com.nexachat.social.service.AppUpdateStateService;
import com.nexachat.social.service.SocialSettingsService;
import com.nexachat.social.support.MailBroadcastLog;
/**
 * Broadcasts published important notices and app-update announcements asynchronously
 * after the publish transaction commits. Delivery is paced and best-effort per recipient
 * so one bouncing address or provider hiccup never interrupts other users or admin saves.
 *
 * <p>Broadcasts run on the dedicated bounded {@code announcementMailTaskExecutor}
 * rather than the shared {@code otpMailTaskExecutor}: a paced sweep over every
 * recipient can take tens of minutes and must never delay or drop OTP,
 * verification, password-reset or welcome mail.</p>
 */
@Component
public class AnnouncementEmailListener {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementEmailListener.class);
    static final Duration DEFAULT_PACE_DELAY = Duration.ofMillis(550);

    private final MailSender mailSender;
    private final UserRepository userRepository;
    private final TaskExecutor taskExecutor;
    private final @Nullable AppUpdateProperties appUpdateProperties;
    private final @Nullable AppUpdateStateService appUpdateState;
    private final @Nullable MailBroadcastLog mailBroadcastLog;
    private @Nullable EmailUnsubscribeTokenService unsubscribeTokenService;
    private final Duration paceDelay;

    @Autowired(required = false)
    public void setUnsubscribeTokenService(@Nullable EmailUnsubscribeTokenService unsubscribeTokenService) {
        this.unsubscribeTokenService = unsubscribeTokenService;
    }

    public AnnouncementEmailListener(MailSender mailSender,
                                     UserRepository userRepository,
                                     @Qualifier(AnnouncementMailConfiguration.EXECUTOR_BEAN) TaskExecutor taskExecutor,
                                     @Nullable AppUpdateProperties appUpdateProperties,
                                     @Nullable MailBroadcastLog mailBroadcastLog) {
        this(mailSender, userRepository, taskExecutor, appUpdateProperties, null, mailBroadcastLog, DEFAULT_PACE_DELAY);
    }

    @Autowired
    public AnnouncementEmailListener(MailSender mailSender,
                                     UserRepository userRepository,
                                     @Qualifier(AnnouncementMailConfiguration.EXECUTOR_BEAN) TaskExecutor taskExecutor,
                                     @Nullable AppUpdateProperties appUpdateProperties,
                                     @Nullable AppUpdateStateService appUpdateState,
                                     @Nullable MailBroadcastLog mailBroadcastLog) {
        this(mailSender, userRepository, taskExecutor, appUpdateProperties, appUpdateState, mailBroadcastLog, DEFAULT_PACE_DELAY);
    }

    AnnouncementEmailListener(MailSender mailSender,
                              UserRepository userRepository,
                              TaskExecutor taskExecutor,
                              @Nullable AppUpdateProperties appUpdateProperties,
                              Duration paceDelay) {
        this(mailSender, userRepository, taskExecutor, appUpdateProperties, null, null, paceDelay);
    }

    AnnouncementEmailListener(MailSender mailSender,
                              UserRepository userRepository,
                              TaskExecutor taskExecutor,
                              @Nullable AppUpdateProperties appUpdateProperties,
                              @Nullable MailBroadcastLog mailBroadcastLog,
                              Duration paceDelay) {
        this(mailSender, userRepository, taskExecutor, appUpdateProperties, null, mailBroadcastLog, paceDelay);
    }

    AnnouncementEmailListener(MailSender mailSender,
                              UserRepository userRepository,
                              TaskExecutor taskExecutor,
                              @Nullable AppUpdateProperties appUpdateProperties,
                              @Nullable AppUpdateStateService appUpdateState,
                              @Nullable MailBroadcastLog mailBroadcastLog,
                              Duration paceDelay) {
        this.mailSender = mailSender;
        this.userRepository = userRepository;
        this.taskExecutor = taskExecutor;
        this.appUpdateProperties = appUpdateProperties;
        this.appUpdateState = appUpdateState;
        this.mailBroadcastLog = mailBroadcastLog;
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
        SocialSettingsService.AppUpdateInfo appUpdate = appUpdateState != null
                ? appUpdateState.currentAppUpdate()
                : (appUpdateProperties == null ? null : appUpdateProperties.toPublicInfo());
        Integer versionCode = appUpdate == null ? null : appUpdate.latestVersionCode();
        String versionName = appUpdate == null ? null : appUpdate.latestVersionName();
        String releaseNotes = appUpdate == null ? null : appUpdate.releaseNotes();
        String downloadUrl = appUpdate == null ? null : appUpdate.apkUrl();
        String sha256 = appUpdate == null ? null : appUpdate.sha256();
        int minSupported = appUpdate == null ? 0 : appUpdate.minSupportedVersionCode();
        int graceDays = appUpdate == null ? 0 : appUpdate.gracePeriodDays();
        UUID logId = safeLogStart(
                "ANNOUNCEMENT",
                "cms-rev-" + event.revision(),
                event.category(),
                versionCode,
                versionName,
                recipients.size());

        if (recipients.isEmpty()) {
            safeLogFinish(logId, "SKIPPED", 0, 0, 0);
            log.info("Announcement email broadcast skipped: revision={} category={} recipients=0",
                    event.revision(), event.category());
            return;
        }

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
            String unsubscribeUrl = (unsubscribeTokenService == null || recipient.userId() == null)
                    ? null
                    : unsubscribeTokenService.buildUnsubscribeUrl(recipient.userId());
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
                    "announce-rev-" + event.revision() + "-" + recipient.userId(),
                    sha256,
                    minSupported,
                    graceDays,
                    recipient.preferredLanguage(),
                    unsubscribeUrl);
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
                    safeLogFinish(logId, AppUpdateEmailAnnouncer.computeStatus(sent, failed, skipped, recipients.size()),
                            sent, failed, skipped);
                    log.warn("Announcement email broadcast interrupted: revision={} sent={} failed={} skipped={}",
                            event.revision(), sent, failed, skipped);
                    return;
                }
            }
        }
        String status = AppUpdateEmailAnnouncer.computeStatus(sent, failed, skipped, recipients.size());
        safeLogFinish(logId, status, sent, failed, skipped);
        log.info("Announcement email broadcast finished: revision={} category={} status={} sent={} failed={} skipped={}",
                event.revision(), event.category(), status, sent, failed, skipped);
    }

    private @Nullable UUID safeLogStart(String sourceType,
                                        String releaseKey,
                                        com.nexachat.mail.model.AnnouncementEmailCategory category,
                                        @Nullable Integer versionCode,
                                        @Nullable String versionName,
                                        int totalCount) {
        if (mailBroadcastLog == null) {
            return null;
        }
        try {
            return mailBroadcastLog.start(sourceType, releaseKey, category, versionCode, versionName, totalCount, null);
        } catch (RuntimeException exception) {
            log.warn("Failed to record announcement email broadcast start");
            return null;
        }
    }

    private void safeLogFinish(@Nullable UUID logId, String status, int sent, int failed, int skipped) {
        if (mailBroadcastLog == null || logId == null) {
            return;
        }
        try {
            mailBroadcastLog.finish(logId, status, sent, failed, skipped);
        } catch (RuntimeException exception) {
            log.warn("Failed to record announcement email broadcast completion");
        }
    }
}
