package com.nexachat.social.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.AnnouncementEmailCategory;
import com.nexachat.mail.model.EmailRecipient;
import com.nexachat.mail.service.MailSender;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.support.MailBroadcastLog;
class AppUpdateEmailAnnouncerTest {

    private static final String SHA = "6b4092f32af8f3d3c90dcce823b740ac60583e14d9d7b07e9248b753438676af";

    private static AppUpdateProperties enabledProps(int versionCode, String versionName) {
        return new AppUpdateProperties(
                true, versionCode, versionName, 1002050, "2026-12-23T00:00:00Z", 15,
                "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v" + versionName + "/app.apk",
                SHA,
                "- Cải thiện tốc độ\n- Sửa lỗi gọi nhóm");
    }

    @Test
    void skipsWhenDisabledUnavailableOrLeaseAlreadyHeld() {
        UserRepository users = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        MailBroadcastLog log = mock(MailBroadcastLog.class);

        RecordingMailSender unavailable = new RecordingMailSender(false, Set.of());
        assertThat(new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), unavailable, users, jdbc, audit, log,
                true, Duration.ZERO, Runnable::run).announceIfNew()).isFalse();

        RecordingMailSender available = new RecordingMailSender(true, Set.of());
        assertThat(new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), available, users, jdbc, audit, log,
                false, Duration.ZERO, Runnable::run).announceIfNew()).isFalse();

        // Another replica already claimed or announced this versionCode.
        when(jdbc.update(contains("email_claimed_version_code"), eq(1002103), eq(1002103), eq(1002103)))
                .thenReturn(0);
        assertThat(new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), available, users, jdbc, audit, log,
                true, Duration.ZERO, Runnable::run).announceIfNew()).isFalse();
        assertThat(available.sent).isEmpty();
    }

    @Test
    void claimsLeaseBroadcastsAndAdvancesMarkerEvenOnPartialDelivery() {
        UserRepository users = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        MailBroadcastLog log = mock(MailBroadcastLog.class);
        UUID logId = UUID.randomUUID();
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();

        when(jdbc.update(contains("email_claimed_version_code = ?"), eq(1002103), eq(1002103), eq(1002103)))
                .thenReturn(1);
        when(users.findActiveVerifiedEmailRecipients()).thenReturn(List.of(
                new EmailRecipient(u1, "ok@example.com", "Ok"),
                new EmailRecipient(u2, "bad@example.com", "Bad")));
        when(log.start(eq("APP_RELEASE_AUTO"), eq("release-v1002103"),
                eq(AnnouncementEmailCategory.APP_UPDATE), eq(1002103), eq("1.2.103"), eq(2), isNull()))
                .thenReturn(logId);

        RecordingMailSender sender = new RecordingMailSender(true, Set.of("bad@example.com"));
        AppUpdateEmailAnnouncer announcer = new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), sender, users, jdbc, audit, log,
                true, Duration.ZERO, Runnable::run);

        assertThat(announcer.announceIfNew()).isTrue();
        assertThat(sender.sent).hasSize(1);
        assertThat(sender.sent.get(0).idempotencyKey()).isEqualTo("release-v1002103-" + u1);
        assertThat(sender.sent.get(0).sha256()).isEqualTo(SHA);
        assertThat(sender.sent.get(0).gracePeriodDays()).isEqualTo(15);
        verify(log).finish(logId, "PARTIAL", 1, 1, 0);
        verify(jdbc).update(contains("GREATEST(email_announced_version_code"), eq(1002103), eq(1002103));
    }

    @Test
    void releasesLeaseWhenAllSendsFail() {
        UserRepository users = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        MailBroadcastLog log = mock(MailBroadcastLog.class);
        UUID logId = UUID.randomUUID();

        when(jdbc.update(contains("email_claimed_version_code = ?"), eq(1002103), eq(1002103), eq(1002103)))
                .thenReturn(1);
        when(users.findActiveVerifiedEmailRecipients()).thenReturn(List.of(
                new EmailRecipient(UUID.randomUUID(), "bad@example.com", "Bad")));
        when(log.start(anyString(), anyString(), any(), anyInt(), anyString(), anyInt(), isNull()))
                .thenReturn(logId);

        RecordingMailSender sender = new RecordingMailSender(true, Set.of("bad@example.com"));
        AppUpdateEmailAnnouncer announcer = new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), sender, users, jdbc, audit, log,
                true, Duration.ZERO, Runnable::run);

        assertThat(announcer.announceIfNew()).isFalse();
        verify(log).finish(logId, "FAILED", 0, 1, 0);
        verify(jdbc).update(contains("email_claimed_version_code = email_announced_version_code"), eq(1002103));
        verify(jdbc, never()).update(contains("GREATEST"), anyInt(), anyInt());
    }

    @Test
    void sendTestEmailValidatesAdminEmailAndSendsOnlyToAdmin() {
        UserRepository users = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        MailBroadcastLog log = mock(MailBroadcastLog.class);
        UUID adminId = UUID.randomUUID();

        User unverified = User.createGoogleOnly("Admin", "admin@example.com", Instant.now());
        ReflectionTestUtils.setField(unverified, "id", adminId);
        ReflectionTestUtils.setField(unverified, "emailVerifiedAt", null);
        when(users.findByIdAndDeletedAtIsNull(adminId)).thenReturn(Optional.of(unverified));

        RecordingMailSender sender = new RecordingMailSender(true, Set.of());
        AppUpdateEmailAnnouncer announcer = new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), sender, users, jdbc, audit, log,
                true, Duration.ZERO, Runnable::run);

        assertThatThrownBy(() -> announcer.sendTestEmail(adminId, User.Role.ADMIN, "127.0.0.1", null, false, null))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        User verified = User.createGoogleOnly("Admin", "admin@example.com", Instant.now());
        ReflectionTestUtils.setField(verified, "id", adminId);
        when(users.findByIdAndDeletedAtIsNull(adminId)).thenReturn(Optional.of(verified));

        AppUpdateEmailAnnouncer.TestEmailResult result =
                announcer.sendTestEmail(adminId, User.Role.ADMIN, "127.0.0.1", null, false, null);

        assertThat(result.sent()).isTrue();
        assertThat(result.category()).isEqualTo("APP_UPDATE");
        assertThat(sender.sent).hasSize(1);
        assertThat(sender.sent.get(0).recipient()).isEqualTo("admin@example.com");
        assertThat(sender.sent.get(0).titleVi()).startsWith("[TEST]");
    }

    @Test
    @SuppressWarnings("unchecked")
    void triggerReleaseBroadcastRespectsAlreadyAnnouncedUnlessForced() {
        UserRepository users = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        MailBroadcastLog log = mock(MailBroadcastLog.class);
        UUID adminId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        when(jdbc.query(contains("SELECT email_announced_version_code"), any(RowMapper.class)))
                .thenReturn(List.of());
        when(users.findActiveVerifiedEmailRecipients()).thenReturn(List.of(
                new EmailRecipient(recipientId, "member@example.com", "Member")));

        RecordingMailSender sender = new RecordingMailSender(true, Set.of());
        AppUpdateEmailAnnouncer announcer = new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), sender, users, jdbc, audit, log,
                true, Duration.ZERO, Runnable::run);

        AppUpdateEmailAnnouncer.ReleaseBroadcastResult first =
                announcer.triggerReleaseBroadcast(adminId, User.Role.ADMIN, "127.0.0.1", false);
        assertThat(first.accepted()).isTrue();
        assertThat(sender.sent).hasSize(1);
        assertThat(sender.sent.get(0).idempotencyKey()).isEqualTo("release-v1002103-" + recipientId);

        // Simulate marker now at 1002103 by returning a marker object via jdbc.query
        JdbcTemplate jdbcAlready = mock(JdbcTemplate.class);
        when(jdbcAlready.query(contains("SELECT email_announced_version_code"), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                    when(rs.getInt("email_announced_version_code")).thenReturn(1002103);
                    when(rs.getTimestamp("email_announced_at")).thenReturn(null);
                    return List.of(mapper.mapRow(rs, 0));
                });

        RecordingMailSender sender2 = new RecordingMailSender(true, Set.of());
        AppUpdateEmailAnnouncer announcerAlready = new AppUpdateEmailAnnouncer(
                enabledProps(1002103, "1.2.103"), sender2, users, jdbcAlready, audit, log,
                true, Duration.ZERO, Runnable::run);

        AppUpdateEmailAnnouncer.ReleaseBroadcastResult skipped =
                announcerAlready.triggerReleaseBroadcast(adminId, User.Role.ADMIN, "127.0.0.1", false);
        assertThat(skipped.accepted()).isFalse();
        assertThat(skipped.alreadyAnnounced()).isTrue();
        assertThat(sender2.sent).isEmpty();

        AppUpdateEmailAnnouncer.ReleaseBroadcastResult forced =
                announcerAlready.triggerReleaseBroadcast(adminId, User.Role.ADMIN, "127.0.0.1", true);
        assertThat(forced.accepted()).isTrue();
        assertThat(forced.alreadyAnnounced()).isTrue();
        assertThat(sender2.sent).hasSize(1);
        assertThat(sender2.sent.get(0).idempotencyKey())
                .startsWith("release-v1002103-r-")
                .endsWith("-" + recipientId);
    }

    private static final class RecordingMailSender implements MailSender {
        private final boolean available;
        private final Set<String> failRecipients;
        private final List<AnnouncementEmail> sent = new ArrayList<>();

        private RecordingMailSender(boolean available, Set<String> failRecipients) {
            this.available = available;
            this.failRecipients = failRecipients;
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
            if (failRecipients.contains(email.recipient())) {
                throw new IllegalStateException("provider error");
            }
            sent.add(email);
        }
    }
}
