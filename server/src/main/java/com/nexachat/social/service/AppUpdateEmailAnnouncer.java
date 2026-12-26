package com.nexachat.social.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.AnnouncementEmailCategory;
import com.nexachat.mail.model.EmailRecipient;
import com.nexachat.mail.service.EmailUnsubscribeTokenService;
import com.nexachat.mail.service.MailSender;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.support.MailBroadcastLog;
/**
 * Automatically emails active verified-email users whenever the server starts with
 * a strictly higher {@code nexachat.social.app-update.latest-version-code}, and exposes
 * ADMIN-only controls for test previews, manual release broadcasts, and delivery telemetry.
 *
 * <p>An atomic 15-minute lease in {@code app_update_announcements} prevents duplicate
 * broadcasts across restarts or failover replicas (Render + Azure VM sharing the same
 * Postgres database), and every email carries a version-scoped {@code Idempotency-Key}.</p>
 */
@Component
public class AppUpdateEmailAnnouncer {

    private static final Logger log = LoggerFactory.getLogger(AppUpdateEmailAnnouncer.class);
    static final Duration DEFAULT_PACE_DELAY = Duration.ofMillis(550);

    public record EmailBroadcastStatus(
            boolean mailAvailable,
            boolean autoReleaseEmailEnabled,
            long eligibleRecipientCount,
            int emailAnnouncedVersionCode,
            Instant emailAnnouncedAt,
            SocialSettingsService.AppUpdateInfo currentAppUpdate,
            List<MailBroadcastLog.Entry> history
    ) {
    }

    public record TestEmailResult(boolean sent, String category) {
    }

    public record ReleaseBroadcastResult(
            boolean accepted,
            int versionCode,
            String versionName,
            boolean alreadyAnnounced
    ) {
    }

    private record AnnouncedMarker(int versionCode, Instant announcedAt) {
    }

    private final AppUpdateProperties appUpdateProperties;
    private final @Nullable AppUpdateStateService appUpdateState;
    private final MailSender mailSender;
    private final UserRepository userRepository;
    private final JdbcTemplate jdbcTemplate;
    private final AdminAuditService auditService;
    private final MailBroadcastLog mailBroadcastLog;
    private @Nullable EmailUnsubscribeTokenService unsubscribeTokenService;
    private final boolean autoReleaseEmailEnabled;

    @Autowired(required = false)
    public void setUnsubscribeTokenService(@Nullable EmailUnsubscribeTokenService unsubscribeTokenService) {
        this.unsubscribeTokenService = unsubscribeTokenService;
    }
    private final Duration paceDelay;
    private final Executor executor;
    private final @Nullable ExecutorService ownedExecutor;

    @Autowired
    public AppUpdateEmailAnnouncer(
            AppUpdateProperties appUpdateProperties,
            @Nullable AppUpdateStateService appUpdateState,
            MailSender mailSender,
            UserRepository userRepository,
            JdbcTemplate jdbcTemplate,
            AdminAuditService auditService,
            MailBroadcastLog mailBroadcastLog,
            @Value("${nexachat.social.app-update.email-notifications-enabled:true}") boolean autoReleaseEmailEnabled) {
        this(appUpdateProperties, appUpdateState, mailSender, userRepository, jdbcTemplate, auditService,
                mailBroadcastLog, autoReleaseEmailEnabled, DEFAULT_PACE_DELAY, null);
    }

    AppUpdateEmailAnnouncer(
            AppUpdateProperties appUpdateProperties,
            MailSender mailSender,
            UserRepository userRepository,
            JdbcTemplate jdbcTemplate,
            AdminAuditService auditService,
            MailBroadcastLog mailBroadcastLog,
            boolean autoReleaseEmailEnabled,
            Duration paceDelay,
            @Nullable Executor customExecutor) {
        this(appUpdateProperties, null, mailSender, userRepository, jdbcTemplate, auditService,
                mailBroadcastLog, autoReleaseEmailEnabled, paceDelay, customExecutor);
    }

    AppUpdateEmailAnnouncer(
            AppUpdateProperties appUpdateProperties,
            @Nullable AppUpdateStateService appUpdateState,
            MailSender mailSender,
            UserRepository userRepository,
            JdbcTemplate jdbcTemplate,
            AdminAuditService auditService,
            MailBroadcastLog mailBroadcastLog,
            boolean autoReleaseEmailEnabled,
            Duration paceDelay,
            @Nullable Executor customExecutor) {
        this.appUpdateProperties = appUpdateProperties;
        this.appUpdateState = appUpdateState;
        this.mailSender = mailSender;
        this.userRepository = userRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.mailBroadcastLog = mailBroadcastLog;
        this.autoReleaseEmailEnabled = autoReleaseEmailEnabled;
        this.paceDelay = paceDelay == null ? Duration.ZERO : paceDelay;
        if (customExecutor != null) {
            this.executor = customExecutor;
            this.ownedExecutor = null;
        } else {
            ExecutorService single = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "app-update-email-announcer");
                thread.setDaemon(true);
                return thread;
            });
            this.executor = single;
            this.ownedExecutor = single;
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        triggerAsync();
    }

    /** Triggers an asynchronous email broadcast check (safe to call from webhook handlers). */
    public void triggerAsync() {
        executor.execute(() -> {
            try {
                announceIfNew();
            } catch (Exception ex) {
                log.warn("App update email announcement failed: {}", ex.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void shutdown() {
        if (ownedExecutor != null) {
            ownedExecutor.shutdown();
        }
    }

    /** Attempts to claim and broadcast emails for a strictly newer configured release. */
    public boolean announceIfNew() {
        SocialSettingsService.AppUpdateInfo info = resolveAppUpdate();
        if (info == null || !autoReleaseEmailEnabled) {
            return false;
        }
        if (!mailSender.isAvailable()) {
            log.debug("App update email announcement skipped: mail delivery is unavailable");
            return false;
        }
        int latestCode = info.latestVersionCode();
        int claimed = jdbcTemplate.update("""
                UPDATE app_update_announcements
                SET email_claimed_version_code = ?,
                    email_claim_expires_at = now() + interval '15 minutes'
                WHERE id = 1
                  AND email_announced_version_code < ?
                  AND (email_claimed_version_code < ?
                       OR email_claim_expires_at IS NULL
                       OR email_claim_expires_at < now())
                """, latestCode, latestCode, latestCode);
        if (claimed != 1) {
            return false;
        }
        String status = dispatchRelease(info, "APP_RELEASE_AUTO", "release-v" + latestCode, null, false);
        if ("FAILED".equals(status)) {
            jdbcTemplate.update("""
                    UPDATE app_update_announcements
                    SET email_claimed_version_code = email_announced_version_code,
                        email_claim_expires_at = NULL
                    WHERE id = 1 AND email_claimed_version_code = ?
                    """, latestCode);
            return false;
        }
        advanceMarker(latestCode);
        return true;
    }

    public EmailBroadcastStatus broadcastStatus(int limit) {
        AnnouncedMarker marker = readMarker();
        long eligible = userRepository.countActiveVerifiedEmailRecipients();
        return new EmailBroadcastStatus(
                mailSender.isAvailable(),
                autoReleaseEmailEnabled,
                eligible,
                marker.versionCode(),
                marker.announcedAt(),
                resolveAppUpdate(),
                mailBroadcastLog.recent(limit));
    }

    /** Sends a single preview email strictly to the authenticated admin's own verified email. */
    public TestEmailResult sendTestEmail(UUID actorId,
                                         User.Role actorRole,
                                         String ip,
                                         @Nullable String rawCategory,
                                         boolean useDraft,
                                         @Nullable SocialSettingsService.Announcement draft) {
        if (!mailSender.isAvailable()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mail delivery is not configured");
        }
        User actor = userRepository.findByIdAndDeletedAtIsNull(actorId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (actor.getEmail() == null || actor.getEmail().isBlank() || actor.getEmailVerifiedAt() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Admin account must have a verified email to receive test emails");
        }

        SocialSettingsService.AppUpdateInfo appUpdate = resolveAppUpdate();
        AnnouncementEmailCategory category;
        String titleVi;
        String bodyVi;
        String titleEn;
        String bodyEn;
        Integer versionCode = appUpdate == null ? null : appUpdate.latestVersionCode();
        String versionName = appUpdate == null ? null : appUpdate.latestVersionName();
        String releaseNotes = appUpdate == null ? null : appUpdate.releaseNotes();
        String downloadUrl = appUpdate == null ? null : appUpdate.apkUrl();
        String sha256 = appUpdate == null ? null : appUpdate.sha256();
        int minSupported = appUpdate == null ? 0 : appUpdate.minSupportedVersionCode();
        int graceDays = appUpdate == null ? 0 : appUpdate.gracePeriodDays();
        String releaseKey;

        if (useDraft) {
            if (draft == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No saved draft to test");
            }
            category = AnnouncementEmailCategory.resolve(
                    rawCategory, draft.titleVi(), draft.titleEn(), appUpdate != null);
            titleVi = "[TEST] " + draft.titleVi();
            bodyVi = draft.bodyVi();
            titleEn = "[TEST] " + draft.titleEn();
            bodyEn = draft.bodyEn();
            releaseKey = "test-draft";
        } else {
            if (appUpdate == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No active app update is configured");
            }
            category = (rawCategory == null || rawCategory.isBlank())
                    ? AnnouncementEmailCategory.APP_UPDATE
                    : AnnouncementEmailCategory.parseOrDefault(rawCategory);
            String vLabel = versionName == null || versionName.isBlank() ? "" : " v" + versionName;
            titleVi = "[TEST] NexaChat có bản cập nhật mới" + vLabel;
            bodyVi = "Đây là email kiểm thử thông báo phiên bản mới của NexaChat.\nBạn có thể tải bản mới nhất qua nút bên dưới.";
            titleEn = "[TEST] New NexaChat Update Available" + vLabel;
            bodyEn = "This is a test preview of NexaChat's release notification email.\nYou can download the latest version using the button below.";
            releaseKey = "test-release-v" + appUpdate.latestVersionCode();
        }

        UUID logId = safeLogStart("TEST_SEND", releaseKey, category, versionCode, versionName, 1, actorId);
        AnnouncementEmail message = new AnnouncementEmail(
                actor.getEmail(),
                actor.getDisplayName(),
                category,
                titleVi,
                bodyVi,
                titleEn,
                bodyEn,
                versionName,
                releaseNotes,
                downloadUrl,
                Instant.now(),
                "test-" + UUID.randomUUID(),
                sha256,
                minSupported,
                graceDays);
        try {
            mailSender.sendAnnouncement(message);
            safeLogFinish(logId, "COMPLETED", 1, 0, 0);
        } catch (RuntimeException exception) {
            safeLogFinish(logId, "FAILED", 0, 1, 0);
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Test email delivery failed");
        }
        auditService.record(actorId, actorRole, "SOCIAL_EMAIL_TEST_SEND", "social_settings", "1",
                null, Map.of("category", category.name(), "useDraft", useDraft), ip);
        return new TestEmailResult(true, category.name());
    }

    /**
     * Non-sensitive pre-check used by the controller before a step-up token is
     * redeemed: an unconfigured app update or unavailable mail transport is
     * refused with 400 without burning the single-use token.
     * {@link #triggerReleaseBroadcast} repeats the same checks before auditing
     * and dispatching.
     */
    public void requireBroadcastReady() {
        if (resolveAppUpdate() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No active app update is configured");
        }
        if (!mailSender.isAvailable()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Mail delivery is not configured");
        }
    }

    /** Manually triggers an asynchronous broadcast for the currently configured app release. */
    public ReleaseBroadcastResult triggerReleaseBroadcast(UUID actorId,
                                                          User.Role actorRole,
                                                          String ip,
                                                          boolean force) {
        requireBroadcastReady();
        SocialSettingsService.AppUpdateInfo info = resolveAppUpdate();
        AnnouncedMarker marker = readMarker();
        int latestCode = info.latestVersionCode();
        boolean alreadyAnnounced = marker.versionCode() >= latestCode;
        if (alreadyAnnounced && !force) {
            return new ReleaseBroadcastResult(false, latestCode, info.latestVersionName(), true);
        }
        auditService.record(actorId, actorRole, "SOCIAL_RELEASE_EMAIL_TRIGGER", "app_update_announcements", "1",
                null, Map.of("versionCode", latestCode, "force", force), ip);
        String releaseKey = force
                ? "release-v" + latestCode + "-r-" + UUID.randomUUID().toString().substring(0, 8)
                : "release-v" + latestCode;
        executor.execute(() -> {
            String status = dispatchRelease(info, "APP_RELEASE_ADMIN", releaseKey, actorId, force);
            if (!"FAILED".equals(status)) {
                advanceMarker(latestCode);
            }
        });
        return new ReleaseBroadcastResult(true, latestCode, info.latestVersionName(), alreadyAnnounced);
    }

    private String dispatchRelease(SocialSettingsService.AppUpdateInfo info,
                                   String sourceType,
                                   String releaseKey,
                                   @Nullable UUID triggeredBy,
                                   boolean force) {
        List<EmailRecipient> recipients;
        try {
            recipients = userRepository.findActiveVerifiedEmailRecipients();
        } catch (RuntimeException exception) {
            log.warn("Failed to load recipients for release email key={}", releaseKey);
            return "FAILED";
        }
        UUID logId = safeLogStart(
                sourceType, releaseKey, AnnouncementEmailCategory.APP_UPDATE,
                info.latestVersionCode(), info.latestVersionName(), recipients.size(), triggeredBy);
        if (recipients.isEmpty()) {
            safeLogFinish(logId, "SKIPPED", 0, 0, 0);
            log.info("Release email broadcast skipped: key={} recipients=0", releaseKey);
            return "SKIPPED";
        }

        String vName = info.latestVersionName();
        String vLabel = vName == null || vName.isBlank() ? "" : " v" + vName;
        String titleVi = "NexaChat có bản cập nhật mới" + vLabel;
        String bodyVi = "Phiên bản mới nhất của NexaChat đã sẵn sàng với nhiều cải tiến về trải nghiệm, "
                + "độ ổn định và bảo mật.\nVui lòng cập nhật để sử dụng đầy đủ tính năng mới.";
        String titleEn = "New NexaChat Update Available" + vLabel;
        String bodyEn = "The latest version of NexaChat is ready with improvements to experience, "
                + "stability, and security.\nPlease update to enjoy all the newest features.";
        Instant now = Instant.now();
        String idempotencyPrefix = force
                ? releaseKey + "-"
                : "release-v" + info.latestVersionCode() + "-";

        int sent = 0;
        int failed = 0;
        int skipped = 0;
        long lastLeaseRenewNanos = System.nanoTime();
        long leaseRenewEveryNanos = Duration.ofMinutes(5).toNanos();
        for (int index = 0; index < recipients.size(); index++) {
            if (index > 0 && System.nanoTime() - lastLeaseRenewNanos >= leaseRenewEveryNanos) {
                renewClaimLease(info.latestVersionCode());
                lastLeaseRenewNanos = System.nanoTime();
            }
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
                    AnnouncementEmailCategory.APP_UPDATE,
                    titleVi,
                    bodyVi,
                    titleEn,
                    bodyEn,
                    vName,
                    info.releaseNotes(),
                    info.apkUrl(),
                    now,
                    idempotencyPrefix + recipient.userId(),
                    info.sha256(),
                    info.minSupportedVersionCode(),
                    info.gracePeriodDays(),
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
                    String interruptedStatus = computeStatus(sent, failed, skipped, recipients.size());
                    safeLogFinish(logId, interruptedStatus, sent, failed, skipped);
                    log.warn("Release email broadcast interrupted: key={} sent={} failed={} skipped={}",
                            releaseKey, sent, failed, skipped);
                    return interruptedStatus;
                }
            }
        }
        String status = computeStatus(sent, failed, skipped, recipients.size());
        safeLogFinish(logId, status, sent, failed, skipped);
        log.info("Release email broadcast finished: key={} versionCode={} status={} sent={} failed={} skipped={}",
                releaseKey, info.latestVersionCode(), status, sent, failed, skipped);
        return status;
    }

    /** Keeps the auto-broadcast claim alive during long paced runs across instances. */
    private void renewClaimLease(int versionCode) {
        try {
            jdbcTemplate.update("""
                    UPDATE app_update_announcements
                    SET email_claim_expires_at = now() + interval '15 minutes'
                    WHERE id = 1
                      AND email_claimed_version_code = ?
                      AND email_claim_expires_at IS NOT NULL
                    """, versionCode);
        } catch (RuntimeException exception) {
            log.warn("Release email broadcast lease renewal failed ({})",
                    exception.getClass().getSimpleName());
        }
    }

    private @Nullable SocialSettingsService.AppUpdateInfo resolveAppUpdate() {
        if (appUpdateState != null) {
            return appUpdateState.currentAppUpdate();
        }
        return appUpdateProperties == null ? null : appUpdateProperties.toPublicInfo();
    }

    private void advanceMarker(int versionCode) {
        jdbcTemplate.update("""
                UPDATE app_update_announcements
                SET email_announced_version_code = GREATEST(email_announced_version_code, ?),
                    email_announced_at = CASE
                        WHEN email_announced_version_code < ? THEN now()
                        ELSE email_announced_at
                    END,
                    email_claim_expires_at = NULL
                WHERE id = 1
                """, versionCode, versionCode);
    }

    private AnnouncedMarker readMarker() {
        List<AnnouncedMarker> rows = jdbcTemplate.query("""
                SELECT email_announced_version_code, email_announced_at
                FROM app_update_announcements
                WHERE id = 1
                """, (rs, rowNum) -> new AnnouncedMarker(
                rs.getInt("email_announced_version_code"),
                rs.getTimestamp("email_announced_at") == null
                        ? null
                        : rs.getTimestamp("email_announced_at").toInstant()));
        return rows.isEmpty() ? new AnnouncedMarker(0, null) : rows.get(0);
    }

    public static String computeStatus(int sent, int failed, int skipped, int total) {
        if (total == 0 || (sent == 0 && failed == 0 && skipped == total)) {
            return "SKIPPED";
        }
        if (sent > 0 && failed == 0) {
            return "COMPLETED";
        }
        if (sent > 0) {
            return "PARTIAL";
        }
        return "FAILED";
    }

    private @Nullable UUID safeLogStart(String sourceType,
                                        String releaseKey,
                                        AnnouncementEmailCategory category,
                                        @Nullable Integer versionCode,
                                        @Nullable String versionName,
                                        int totalCount,
                                        @Nullable UUID triggeredBy) {
        try {
            return mailBroadcastLog.start(sourceType, releaseKey, category, versionCode, versionName, totalCount, triggeredBy);
        } catch (RuntimeException exception) {
            log.warn("Failed to record email broadcast start: source={}", sourceType);
            return null;
        }
    }

    private void safeLogFinish(@Nullable UUID logId, String status, int sent, int failed, int skipped) {
        if (logId == null) {
            return;
        }
        try {
            mailBroadcastLog.finish(logId, status, sent, failed, skipped);
        } catch (RuntimeException exception) {
            log.warn("Failed to record email broadcast completion");
        }
    }
}
