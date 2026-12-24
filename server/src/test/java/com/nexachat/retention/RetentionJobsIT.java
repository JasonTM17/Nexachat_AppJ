package com.nexachat.retention;

import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.PatchGroupRequest;
import io.micrometer.core.instrument.MeterRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import com.nexachat.ops.support.ScheduledAdvisoryLock;
import com.nexachat.ops.support.ScheduledLockIds;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.service.RetentionAttachmentCleaner;
import com.nexachat.retention.service.RetentionJobRunner;
import com.nexachat.retention.support.RetentionStorageDeleteQueue;
/**
 * Populated-PostgreSQL coverage for the opt-in retention jobs.
 *
 * <p>Every test owns synthetic users and conversations in the private IT
 * database selected by {@code IT_DB_URL}; it never uses the application DB.</p>
 */
@SpringBootTest
@ActiveProfiles("it")
@TestPropertySource(properties = "nexachat.storage.root=${java.io.tmpdir}/nexachat-retention-it")
@Testcontainers
public class RetentionJobsIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("nexachat_retention_it")
            .withUsername("nexachat")
            .withPassword("nexachat");

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private ApplicationContext applicationContext;
    @Autowired
    private RetentionJobRunner retentionJobRunner;
    @Autowired
    private RetentionProperties retentionProperties;
    @Autowired
    private GroupService groupService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @MockitoSpyBean
    private com.nexachat.attachment.service.StorageService storageService;
    @Autowired
    private DataSource dataSource;

    private UUID firstUserId;
    private UUID secondUserId;
    private UUID conversationId;
    private final List<UUID> conversationIds = new ArrayList<>();
    private final List<String> storageKeys = new ArrayList<>();

    @BeforeEach
    public void createBaseRows() {
        firstUserId = insertUser("first");
        secondUserId = insertUser("second");
        conversationId = insertConversation(firstUserId);
    }

    @AfterEach
    public void removeSyntheticRowsAndFiles() throws Exception {
        reset(storageService);
        for (String key : storageKeys) {
            jdbcTemplate.update("DELETE FROM pending_storage_deletions WHERE storage_key = ?", key);
            Files.deleteIfExists(storagePath(key));
        }
        if (firstUserId != null && secondUserId != null) {
            jdbcTemplate.update("DELETE FROM message_attachments WHERE owner_id IN (?, ?)",
                    firstUserId, secondUserId);
        }
        for (UUID id : conversationIds) {
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", id);
        }
        if (firstUserId != null) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", firstUserId);
        }
        if (secondUserId != null) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", secondUserId);
        }
        conversationIds.clear();
        storageKeys.clear();
    }

    @Test
    public void registersRetentionJobRunner() {
        assertThat(applicationContext.containsBean("retentionJobRunner"))
                .as("the bounded retention coordinator should be registered")
                .isTrue();
    }

    @Test
    public void defaultSwitchesKeepEveryJobDisabled() {
        retentionProperties.setEnabled(false);

        assertThat(retentionJobRunner.runEnabledJobs()).isEmpty();
    }

    @Test
    public void scheduledSweepSkipsWhenAnotherApplicationSessionOwnsTheRetentionLock() throws Exception {
        String expired = insertIdempotency("retention-lock-contention", "now() - interval '2 days'");
        retentionProperties.setEnabled(true);
        retentionProperties.setDryRun(false);
        retentionProperties.getJobs().getIdempotency().setEnabled(true);

        try {
            try (var secondContext = new AnnotationConfigApplicationContext()) {
                secondContext.registerBean("retentionLockJdbcTemplate", JdbcTemplate.class,
                        () -> new JdbcTemplate(dataSource));
                secondContext.registerBean(ScheduledAdvisoryLock.class,
                        () -> new ScheduledAdvisoryLock(secondContext.getBean(
                                "retentionLockJdbcTemplate", JdbcTemplate.class)));
                secondContext.refresh();
                secondContext.getBean(ScheduledAdvisoryLock.class).withLock(
                        ScheduledLockIds.RETENTION_SWEEP, () -> {
                            retentionJobRunner.scheduledSweep();
                            assertThat(idempotencyExists(expired))
                                    .as("a second application context holding the sweep lock blocks this run")
                                    .isTrue();
                            return Boolean.TRUE;
                        });
            }
            retentionJobRunner.scheduledSweep();
            assertThat(idempotencyExists(expired)).isFalse();
        } finally {
            retentionProperties.setEnabled(false);
            retentionProperties.setDryRun(true);
            retentionProperties.getJobs().getIdempotency().setEnabled(false);
        }
    }

    @Test
    public void purgesExpiredAndRevokedRefreshTokensAndStaleDeviceTokensAtAgeBoundaries() {
        UUID expired = insertRefreshToken("now() - interval '31 days'", "NULL");
        UUID revoked = insertRefreshToken("now() + interval '1 day'", "now() - interval '31 days'");
        UUID recent = insertRefreshToken("now() - interval '29 days'", "NULL");
        UUID active = insertRefreshToken("now() + interval '1 day'", "NULL");

        UUID staleDevice = insertDeviceToken("old-device", "now() - interval '181 days'");
        UUID recentDevice = insertDeviceToken("recent-device", "now() - interval '179 days'");
        UUID activeDevice = insertDeviceToken("active-device", "now()");

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.REFRESH_TOKENS, false)
                .rowsAffected()).isEqualTo(2);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.DEVICE_TOKENS, false)
                .rowsAffected()).isEqualTo(1);

        assertThat(rowExists("refresh_tokens", "id", expired)).isFalse();
        assertThat(rowExists("refresh_tokens", "id", revoked)).isFalse();
        assertThat(rowExists("refresh_tokens", "id", recent)).isTrue();
        assertThat(rowExists("refresh_tokens", "id", active)).isTrue();
        assertThat(rowExists("user_device_tokens", "id", staleDevice)).isFalse();
        assertThat(rowExists("user_device_tokens", "id", recentDevice)).isTrue();
        assertThat(rowExists("user_device_tokens", "id", activeDevice)).isTrue();
    }

    @Test
    public void rerunningTheSameRetentionJobIsIdempotent() {
        UUID expired = insertRefreshToken("now() - interval '31 days'", "NULL");
        UUID revoked = insertRefreshToken("now() + interval '1 day'", "now() - interval '31 days'");

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.REFRESH_TOKENS, false)
                .rowsAffected()).isEqualTo(2);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.REFRESH_TOKENS, false)
                .rowsAffected()).isZero();

        assertThat(rowExists("refresh_tokens", "id", expired)).isFalse();
        assertThat(rowExists("refresh_tokens", "id", revoked)).isFalse();
    }

    @Test
    public void removesFinishedJoinAndInviteHistoryButKeepsPendingAndCurrentRows() {
        UUID revokedConversation = insertConversation(firstUserId);
        UUID expiredConversation = insertConversation(firstUserId);
        UUID usedUpConversation = insertConversation(firstUserId);
        UUID activeConversation = insertConversation(firstUserId);
        UUID revoked = insertInviteLink(revokedConversation, null, null, 0,
                "now() - interval '31 days'", firstUserId);
        UUID expired = insertInviteLink(expiredConversation,
                timeAgo(Duration.ofDays(31)), null, 0, "now() - interval '40 days'", null);
        UUID usedUp = insertInviteLink(usedUpConversation, null, 1, 1,
                "now() - interval '31 days'", null);
        UUID active = insertInviteLink(activeConversation,
                timeAhead(Duration.ofDays(10)), 2, 0, "now()", null);

        UUID oldReviewed = insertJoinRequest(revokedConversation, revoked, "APPROVED",
                timeAgo(Duration.ofDays(31)));
        UUID recentReviewed = insertJoinRequest(conversationId, null, "REJECTED",
                timeAgo(Duration.ofDays(29)));
        UUID pending = insertJoinRequest(activeConversation, active, "PENDING", null);
        UUID pendingConversation = insertConversation(firstUserId);
        UUID expiredPendingLink = insertInviteLink(pendingConversation,
                timeAgo(Duration.ofDays(31)), null, 0, "now() - interval '40 days'", null);
        UUID pendingOnExpired = insertJoinRequest(pendingConversation, expiredPendingLink, "PENDING", null);
        UUID pendingBan = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_invite_bans (id, conversation_id, user_id, invite_link_id, created_at)
                VALUES (?, ?, ?, ?, now() - interval '35 days')
                """, pendingBan, pendingConversation, secondUserId, expiredPendingLink);
        UUID oldLinkBan = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_invite_bans (id, conversation_id, user_id, invite_link_id, created_at)
                VALUES (?, ?, ?, ?, now() - interval '31 days')
                """, oldLinkBan, revokedConversation, secondUserId, revoked);
        UUID durableBan = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_invite_bans (id, conversation_id, user_id, invite_link_id, created_at)
                VALUES (?, ?, ?, NULL, now() - interval '500 days')
                """, durableBan, activeConversation, secondUserId);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.JOIN_REQUESTS, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.INVITE_BANS, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.INVITE_LINKS, false)
                .rowsAffected()).isEqualTo(3);

        assertThat(rowExists("group_join_requests", "id", oldReviewed)).isFalse();
        assertThat(rowExists("group_join_requests", "id", recentReviewed)).isTrue();
        assertThat(rowExists("group_join_requests", "id", pending)).isTrue();
        assertThat(rowExists("group_invite_bans", "id", oldLinkBan)).isFalse();
        assertThat(rowExists("group_join_requests", "id", pendingOnExpired)).isTrue();
        assertThat(rowExists("group_invite_bans", "id", pendingBan)).isTrue();
        assertThat(rowExists("group_invite_links", "id", expiredPendingLink)).isTrue();
        jdbcTemplate.update("""
                UPDATE group_join_requests SET status='REJECTED', reviewed_at=now(), reviewed_by=? WHERE id=?
                """, firstUserId, pendingOnExpired);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.INVITE_BANS, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(rowExists("group_invite_bans", "id", pendingBan)).isFalse();
        assertThat(rowExists("group_invite_bans", "id", durableBan)).isTrue();
        assertThat(rowExists("group_invite_links", "id", revoked)).isFalse();
        assertThat(rowExists("group_invite_links", "id", expired)).isFalse();
        assertThat(rowExists("group_invite_links", "id", usedUp)).isFalse();
        assertThat(rowExists("group_invite_links", "id", active)).isTrue();
    }

    @Test
    public void purgesExpiredIdempotencyRowsButKeepsRowsInsideTtl() {
        String oldKey = insertIdempotency("old-idem", "now() - interval '26 hours'");
        String recentKey = insertIdempotency("recent-idem", "now() - interval '22 hours'");

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.IDEMPOTENCY, false)
                .rowsAffected()).isEqualTo(1);

        assertThat(idempotencyExists(oldKey)).isFalse();
        assertThat(idempotencyExists(recentKey)).isTrue();
    }

    @Test
    public void purgesFinishedRemindersWithoutTouchingRepeatingOrRecentReminders() {
        UUID oldFired = insertReminder("NONE", "now() - interval '31 days'");
        UUID recentFired = insertReminder("NONE", "now() - interval '29 days'");
        UUID repeating = insertReminder("WEEKLY", "NULL");

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.REMINDERS, false)
                .rowsAffected()).isEqualTo(1);

        assertThat(rowExists("conversation_reminders", "id", oldFired)).isFalse();
        assertThat(rowExists("conversation_reminders", "id", recentFired)).isTrue();
        assertThat(rowExists("conversation_reminders", "id", repeating)).isTrue();
    }

    @Test
    public void expiresSummaryRagAndReactionCachesAtTheirStoredBoundaries() {
        UUID messageId = insertMessage("event source", null);
        long oldReaction = insertReactionEvent(messageId, "now() - interval '31 days'");
        long recentReaction = insertReactionEvent(messageId, "now() - interval '29 days'");
        UUID expiredSummary = insertSummary("now() - interval '1 second'");
        UUID liveSummary = insertSummary("now() + interval '1 day'");
        UUID expiredRag = insertRagCache("now() - interval '1 second'");
        UUID liveRag = insertRagCache("now() + interval '1 day'");
        OffsetDateTime oldMinute = timeAgo(Duration.ofDays(2));
        OffsetDateTime freshMinute = timeAgo(Duration.ofHours(6));
        OffsetDateTime oldDay = timeAgo(Duration.ofDays(3));
        OffsetDateTime freshDay = timeAgo(Duration.ofDays(1));
        insertRateWindow("summary_request_limits", "MINUTE", oldMinute);
        insertRateWindow("summary_request_limits", "MINUTE", freshMinute);
        insertRateWindow("summary_request_limits", "DAY", oldDay);
        insertRateWindow("summary_request_limits", "DAY", freshDay);
        insertRateWindow("rag_ask_request_limits", "MINUTE", oldMinute);
        insertRateWindow("rag_ask_request_limits", "MINUTE", freshMinute);
        insertRateWindow("rag_ask_request_limits", "DAY", oldDay);
        insertRateWindow("rag_ask_request_limits", "DAY", freshDay);
        UUID expiredTranslationMessage = insertMessage("translation source expired", null);
        UUID liveTranslationMessage = insertMessage("translation source live", null);
        insertTranslation(expiredTranslationMessage, "now() - interval '1 second'");
        insertTranslation(liveTranslationMessage, "now() + interval '1 day'");
        insertRateWindow("translate_request_limits", "MINUTE", oldMinute);
        insertRateWindow("translate_request_limits", "MINUTE", freshMinute);
        insertRateWindow("translate_request_limits", "DAY", oldDay);
        insertRateWindow("translate_request_limits", "DAY", freshDay);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.REACTION_EVENTS, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.SUMMARIES, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.SUMMARY_LIMITS, false)
                .rowsAffected()).isEqualTo(2);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.RAG_CACHE, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.RAG_LIMITS, false)
                .rowsAffected()).isEqualTo(2);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.TRANSLATION_CACHE, false)
                .rowsAffected()).isEqualTo(1);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.TRANSLATION_LIMITS, false)
                .rowsAffected()).isEqualTo(2);

        assertThat(rowExists("reaction_events", "id", oldReaction)).isFalse();
        assertThat(rowExists("reaction_events", "id", recentReaction)).isTrue();
        assertThat(rowExists("message_summaries", "id", expiredSummary)).isFalse();
        assertThat(rowExists("message_summaries", "id", liveSummary)).isTrue();
        assertThat(rowExists("rag_ask_cache", "id", expiredRag)).isFalse();
        assertThat(rowExists("rag_ask_cache", "id", liveRag)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM summary_request_limits WHERE user_id = ?
                  AND window_start IN (?, ?)
                """, Integer.class, firstUserId, freshMinute, freshDay)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM rag_ask_request_limits WHERE user_id = ?
                  AND window_start IN (?, ?)
                """, Integer.class, firstUserId, freshMinute, freshDay)).isEqualTo(2);
        assertThat(rowExists("message_translations", "message_id", expiredTranslationMessage)).isFalse();
        assertThat(rowExists("message_translations", "message_id", liveTranslationMessage)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM translate_request_limits WHERE user_id = ?
                  AND window_start IN (?, ?)
                """, Integer.class, firstUserId, freshMinute, freshDay)).isEqualTo(2);
    }

    @Test
    public void agesClosedPollsIntoVersionedTombstonesAndKeepsActivePolls() {
        UUID oldClosed = insertPoll("old closed", timeAgo(Duration.ofDays(366)), null);
        UUID recentClosed = insertPoll("recent closed", timeAgo(Duration.ofDays(364)), null);
        UUID active = insertPoll("active", null, timeAhead(Duration.ofDays(2)));
        UUID oldDeleted = insertPoll("old deleted", null, null);
        jdbcTemplate.update("UPDATE polls SET deleted_at = now() - interval '366 days' WHERE id = ?",
                oldDeleted);
        long oldClosedVersion = pollVersion(oldClosed);
        long oldDeletedVersion = pollVersion(oldDeleted);
        UUID oldClosedOption = insertPollOption(oldClosed, "old option");
        UUID oldDeletedOption = insertPollOption(oldDeleted, "deleted option");
        insertPollVote(oldClosed, oldClosedOption);
        insertPollVote(oldDeleted, oldDeletedOption);
        UUID activeOption = insertPollOption(active, "active option");
        insertPollVote(active, activeOption);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.POLLS, false)
                .rowsAffected()).isGreaterThanOrEqualTo(4);

        assertThat(pollDeletedAt(oldClosed)).isNotNull();
        assertThat(pollVersion(oldClosed)).isGreaterThan(oldClosedVersion);
        assertThat(pollQuestion(oldClosed)).isEqualTo("[retained]");
        assertThat(pollVersion(oldDeleted)).isEqualTo(oldDeletedVersion);
        assertThat(pollQuestion(oldDeleted)).isEqualTo("[retained]");
        assertThat(rowExists("poll_options", "id", oldClosedOption)).isFalse();
        assertThat(rowExists("poll_options", "id", oldDeletedOption)).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM poll_votes WHERE poll_id IN (?, ?)",
                Integer.class, oldClosed, oldDeleted)).isZero();
        assertThat(pollDeletedAt(recentClosed)).isNull();
        assertThat(pollQuestion(recentClosed)).isEqualTo("recent closed");
        assertThat(pollDeletedAt(active)).isNull();
        assertThat(pollQuestion(active)).isEqualTo("active");
        assertThat(rowExists("poll_options", "id", activeOption)).isTrue();
    }

    @Test
    public void purgesOnlyEndedCallRecords() {
        UUID oldEnded = insertCallRecord("ENDED", timeAgo(Duration.ofDays(366)));
        UUID recentEnded = insertCallRecord("ENDED", timeAgo(Duration.ofDays(364)));
        UUID active = insertCallRecord("ACTIVE", null);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.CALL_RECORDS, false)
                .rowsAffected()).isEqualTo(1);

        assertThat(rowExists("call_records", "call_id", oldEnded)).isFalse();
        assertThat(rowExists("call_records", "call_id", recentEnded)).isTrue();
        assertThat(rowExists("call_records", "call_id", active)).isTrue();
    }

    @Test
    public void cleansOrphanedFilesWithoutRemovingLiveOrReferencedFiles() throws Exception {
        UUID deletedMessage = insertMessage("deleted payload", timeAgo(Duration.ofDays(31)));
        UUID liveMessage = insertMessage("live payload", null);
        String oldOrphanKey = insertAttachment(null, "now() - interval '25 hours'");
        String recentOrphanKey = insertAttachment(null, "now() - interval '23 hours'");
        String tombstoneKey = insertAttachment(deletedMessage, "now() - interval '40 days'");
        String liveKey = insertAttachment(liveMessage, "now() - interval '40 days'");
        String avatarReferencedKey = insertAttachment(null, "now() - interval '40 days'");
        String groupAvatarReferencedKey = insertAttachment(null, "now() - interval '40 days'");
        jdbcTemplate.update("UPDATE users SET avatar_url = ? WHERE id = ?",
                "/api/v1/files/" + avatarReferencedKey, firstUserId);
        jdbcTemplate.update("UPDATE conversations SET avatar_url = ? WHERE id = ?",
                "https://nexachat.example/api/v1/files/" + groupAvatarReferencedKey + "?v=1",
                conversationId);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.ATTACHMENTS, false)
                .rowsAffected()).isEqualTo(2);

        assertThat(Files.exists(storagePath(oldOrphanKey))).isFalse();
        assertThat(Files.exists(storagePath(tombstoneKey))).isFalse();
        assertThat(Files.exists(storagePath(recentOrphanKey))).isTrue();
        assertThat(Files.exists(storagePath(liveKey))).isTrue();
        assertThat(Files.exists(storagePath(avatarReferencedKey))).isTrue();
        assertThat(Files.exists(storagePath(groupAvatarReferencedKey))).isTrue();
        assertThat(attachmentExists(oldOrphanKey)).isFalse();
        assertThat(attachmentExists(tombstoneKey)).isFalse();
        assertThat(attachmentExists(recentOrphanKey)).isTrue();
        assertThat(attachmentExists(liveKey)).isTrue();
        assertThat(attachmentExists(avatarReferencedKey)).isTrue();
        assertThat(attachmentExists(groupAvatarReferencedKey)).isTrue();
    }

    @Test
    public void avatarReferenceAppearingAfterRowLockKeepsRowAndObject() throws Exception {
        String key = insertAttachment(null, "now() - interval '40 days'");
        // Simulates the race a single locking SELECT cannot see: the avatar claim
        // becomes visible after the row lock but before the guarded DELETE runs.
        JdbcTemplate racingJdbc = new JdbcTemplate(dataSource) {
            @Override
            public int update(String sql, Object... args) {
                if (sql.contains("DELETE FROM message_attachments")) {
                    super.update("UPDATE users SET avatar_url = ? WHERE id = ?",
                            "/api/v1/files/" + key, firstUserId);
                }
                return super.update(sql, args);
            }
        };
        RetentionAttachmentCleaner cleaner = new RetentionAttachmentCleaner(
                racingJdbc, storageService, retentionProperties);

        RetentionJobRunner.JobRunResult result = cleaner.run(
                new TransactionTemplate(transactionManager), 5_000L);

        assertThat(result.errors()).isZero();
        assertThat(result.rowsAffected()).isZero();
        assertThat(attachmentExists(key)).isTrue();
        assertThat(Files.exists(storagePath(key))).isTrue();
        verify(storageService, times(0)).deleteIfExists(key);
    }

    @Test
    public void storageFailureQueuesObjectForRetryAfterRowDeleteCommits() throws Exception {
        String key = insertAttachment(null, "now() - interval '40 days'");
        AtomicBoolean failOnce = new AtomicBoolean(true);
        AtomicBoolean rowVisibleDuringObjectDelete = new AtomicBoolean();
        doAnswer(invocation -> {
            String requestedKey = invocation.getArgument(0);
            assertThat(requestedKey).isEqualTo(key);
            rowVisibleDuringObjectDelete.set(attachmentExists(key));
            if (failOnce.getAndSet(false)) {
                throw new IllegalStateException("injected storage outage");
            }
            return invocation.callRealMethod();
        }).when(storageService).deleteIfExists(anyString());

        RetentionJobRunner.JobRunResult failed = retentionJobRunner.runNow(
                RetentionJobRunner.Job.ATTACHMENTS, false);

        assertThat(rowVisibleDuringObjectDelete.get())
                .as("row delete must commit before object deletion so a rollback cannot strand a row")
                .isFalse();
        assertThat(failed.rowsAffected()).isEqualTo(1);
        assertThat(failed.filesDeleted()).isZero();
        assertThat(failed.errors()).isEqualTo(1);
        assertThat(attachmentExists(key)).isFalse();
        assertThat(Files.exists(storagePath(key))).isTrue();
        assertThat(pendingStorageDeletes(key)).isEqualTo(1);

        RetentionJobRunner.JobRunResult retried = retentionJobRunner.runNow(
                RetentionJobRunner.Job.ATTACHMENTS, false);

        assertThat(retried.rowsAffected()).isZero();
        assertThat(retried.filesDeleted()).isEqualTo(1);
        assertThat(retried.errors()).isZero();
        assertThat(attachmentExists(key)).isFalse();
        assertThat(Files.exists(storagePath(key))).isFalse();
        assertThat(pendingStorageDeletes(key)).isZero();
    }

    @Test
    public void unboundAttachmentClaimedBeforePerRowLockIsNotDeleted() throws Exception {
        String first = insertAttachment(null, "now() - interval '42 days'");
        String second = insertAttachment(null, "now() - interval '41 days'");
        UUID liveMessageId = insertMessage("Live message claiming attachment", null);
        doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (key.equals(first)) {
                jdbcTemplate.update("UPDATE message_attachments SET message_id = ? WHERE storage_key = ?",
                        liveMessageId, second);
            }
            return invocation.callRealMethod();
        }).when(storageService).deleteIfExists(anyString());

        RetentionJobRunner.JobRunResult result = retentionJobRunner.runNow(
                RetentionJobRunner.Job.ATTACHMENTS, false);

        assertThat(result.errors()).isZero();
        assertThat(result.rowsAffected()).isEqualTo(1);
        assertThat(attachmentExists(first)).isFalse();
        assertThat(Files.exists(storagePath(first))).isFalse();
        assertThat(attachmentExists(second)).isTrue();
        assertThat(Files.exists(storagePath(second))).isTrue();
        verify(storageService, times(0)).deleteIfExists(second);
    }

    @Test
    public void failedPartOfAttachmentBatchResumesWithoutDeletingCompletedObjectTwice() throws Exception {
        String first = insertAttachment(null, "now() - interval '42 days'");
        String second = insertAttachment(null, "now() - interval '41 days'");
        doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (key.equals(second)) {
                throw new IllegalStateException("injected mid-batch storage outage");
            }
            return invocation.callRealMethod();
        }).when(storageService).deleteIfExists(anyString());

        RetentionJobRunner.JobRunResult partial = retentionJobRunner.runNow(
                RetentionJobRunner.Job.ATTACHMENTS, false);

        assertThat(partial.rowsAffected()).isEqualTo(2);
        assertThat(partial.filesDeleted()).isEqualTo(1);
        assertThat(partial.errors()).isEqualTo(1);
        assertThat(attachmentExists(first)).isFalse();
        assertThat(attachmentExists(second)).isFalse();
        assertThat(Files.exists(storagePath(first))).isFalse();
        assertThat(Files.exists(storagePath(second))).isTrue();
        assertThat(pendingStorageDeletes(second)).isEqualTo(1);
        verify(storageService, times(1)).deleteIfExists(first);
        verify(storageService, times(1)).deleteIfExists(second);

        org.mockito.Mockito.reset(storageService);
        RetentionJobRunner.JobRunResult resumed = retentionJobRunner.runNow(
                RetentionJobRunner.Job.ATTACHMENTS, false);

        assertThat(resumed.rowsAffected()).isZero();
        assertThat(resumed.filesDeleted()).isEqualTo(1);
        assertThat(resumed.errors()).isZero();
        assertThat(attachmentExists(first)).isFalse();
        assertThat(attachmentExists(second)).isFalse();
        assertThat(pendingStorageDeletes(second)).isZero();
        verify(storageService, times(0)).deleteIfExists(first);
        verify(storageService, times(1)).deleteIfExists(second);
        assertThat(Files.exists(storagePath(second))).isFalse();
    }

    @Test
    public void storageRetryBackoffLetsNewerPendingDeletesProceedPastPoisonedKeys() throws Exception {
        String poisonOldest = "attachments/" + UUID.randomUUID() + ".txt";
        String poisonSecond = "attachments/" + UUID.randomUUID() + ".txt";
        String newer = "attachments/" + UUID.randomUUID() + ".txt";
        for (String key : List.of(poisonOldest, poisonSecond, newer)) {
            createStorageFile(key);
            storageKeys.add(key);
        }
        jdbcTemplate.update("""
                INSERT INTO pending_storage_deletions (storage_key, created_at)
                VALUES (?, now() - interval '3 days'), (?, now() - interval '2 days'),
                       (?, now() - interval '1 day')
                """, poisonOldest, poisonSecond, newer);
        doAnswer(invocation -> {
            String requested = invocation.getArgument(0);
            if (requested.equals(poisonOldest) || requested.equals(poisonSecond)) {
                throw new IllegalStateException("injected poisoned object");
            }
            return invocation.callRealMethod();
        }).when(storageService).deleteIfExists(anyString());
        RetentionStorageDeleteQueue queue = new RetentionStorageDeleteQueue(
                jdbcTemplate, storageService);

        assertThat(queue.drain("attachments/", 1)).containsExactly(0, 1);
        assertThat(queue.drain("attachments/", 1)).containsExactly(0, 1);
        assertThat(queue.drain("attachments/", 1)).containsExactly(0, 1);
        assertThat(queue.drain("attachments/", 1)).containsExactly(0, 1);
        assertThat(queue.drain("attachments/", 1)).containsExactly(1, 0);

        assertThat(pendingStorageDeletes(newer)).isZero();
        assertThat(Files.exists(storagePath(newer))).isFalse();
        assertThat(pendingStorageDeletes(poisonOldest)).isEqualTo(1);
        assertThat(pendingStorageDeletes(poisonSecond)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM pending_storage_deletions WHERE storage_key = ?",
                Integer.class, poisonOldest)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT next_attempt_at > now() FROM pending_storage_deletions WHERE storage_key = ?
                """, Boolean.class, poisonOldest)).isTrue();

        jdbcTemplate.update("UPDATE pending_storage_deletions SET next_attempt_at = now() - interval '1 second'");
        reset(storageService);
        assertThat(queue.drain("attachments/", 2)).containsExactly(2, 0);
        assertThat(pendingStorageDeletes(poisonOldest)).isZero();
        assertThat(pendingStorageDeletes(poisonSecond)).isZero();
        assertThat(Files.exists(storagePath(poisonOldest))).isFalse();
        assertThat(Files.exists(storagePath(poisonSecond))).isFalse();
    }

    @Test
    public void presignedUploadCleanupDeletesRowBeforeObjectAndRetriesFailedObject() throws Exception {
        String key = "attachments/" + UUID.randomUUID() + ".txt";
        createStorageFile(key);
        storageKeys.add(key);
        UUID uploadId = insertExpiredPresignedUpload(firstUserId, "ATTACHMENT", key);
        AtomicBoolean failOnce = new AtomicBoolean(true);
        AtomicBoolean reservationVisibleDuringObjectDelete = new AtomicBoolean(true);
        doAnswer(invocation -> {
            String requestedKey = invocation.getArgument(0);
            assertThat(requestedKey).isEqualTo(key);
            reservationVisibleDuringObjectDelete.set(presignedUploadExists(uploadId));
            if (failOnce.getAndSet(false)) {
                throw new IllegalStateException("injected storage outage");
            }
            return invocation.callRealMethod();
        }).when(storageService).deleteIfExists(anyString());

        RetentionJobRunner.JobRunResult failed = retentionJobRunner.runNow(
                RetentionJobRunner.Job.PRESIGNED_UPLOADS, false);

        assertThat(reservationVisibleDuringObjectDelete.get())
                .as("reservation delete must commit before object deletion so a rollback cannot strand a row")
                .isFalse();
        assertThat(failed.rowsAffected()).isEqualTo(1);
        assertThat(failed.filesDeleted()).isZero();
        assertThat(failed.errors()).isEqualTo(1);
        assertThat(presignedUploadExists(uploadId)).isFalse();
        assertThat(Files.exists(storagePath(key))).isTrue();
        assertThat(pendingStorageDeletes(key)).isEqualTo(1);

        RetentionJobRunner.JobRunResult retried = retentionJobRunner.runNow(
                RetentionJobRunner.Job.PRESIGNED_UPLOADS, false);

        assertThat(retried.rowsAffected()).isZero();
        assertThat(retried.filesDeleted()).isEqualTo(1);
        assertThat(retried.errors()).isZero();
        assertThat(presignedUploadExists(uploadId)).isFalse();
        assertThat(Files.exists(storagePath(key))).isFalse();
        assertThat(pendingStorageDeletes(key)).isZero();
    }

    @Test
    public void presignedUploadCleanupRollsBackQueueWhenReservationDeleteFails() throws Exception {
        String key = "attachments/" + UUID.randomUUID() + ".txt";
        createStorageFile(key);
        storageKeys.add(key);
        UUID uploadId = insertExpiredPresignedUpload(firstUserId, "ATTACHMENT", key);
        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_retention_presign_delete()
                RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'forced retention rollback';
                END
                $$
                """);
        jdbcTemplate.execute("""
                CREATE TRIGGER fail_retention_presign_delete
                BEFORE DELETE ON pending_presigned_uploads
                FOR EACH ROW EXECUTE FUNCTION fail_retention_presign_delete()
                """);

        try {
            assertThatThrownBy(() -> retentionJobRunner.runNow(
                    RetentionJobRunner.Job.PRESIGNED_UPLOADS, false))
                    .isInstanceOf(RuntimeException.class);

            assertThat(presignedUploadExists(uploadId)).isTrue();
            assertThat(Files.exists(storagePath(key))).isTrue();
            assertThat(pendingStorageDeletes(key)).isZero();
            verify(storageService, times(0)).deleteIfExists(key);
        } finally {
            jdbcTemplate.execute(
                    "DROP TRIGGER IF EXISTS fail_retention_presign_delete ON pending_presigned_uploads");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_retention_presign_delete()");
        }

        RetentionJobRunner.JobRunResult retried = retentionJobRunner.runNow(
                RetentionJobRunner.Job.PRESIGNED_UPLOADS, false);

        assertThat(retried.rowsAffected()).isEqualTo(1);
        assertThat(retried.filesDeleted()).isEqualTo(1);
        assertThat(retried.errors()).isZero();
        assertThat(presignedUploadExists(uploadId)).isFalse();
        assertThat(Files.exists(storagePath(key))).isFalse();
        assertThat(pendingStorageDeletes(key)).isZero();
    }

    @Test
    public void presignedUploadCleanupKeepsReferencedObjectsAndDropsReservations() throws Exception {
        String attachmentKey = "attachments/" + UUID.randomUUID() + ".txt";
        String feedKey = "feed/" + UUID.randomUUID() + ".png";
        insertAttachment(attachmentKey, null, "now()");
        createStorageFile(feedKey);
        storageKeys.add(feedKey);
        UUID imageId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes)
                VALUES (?, ?, ?, 'image/png', 16)
                """, imageId, firstUserId, feedKey);
        UUID attachmentUpload = insertExpiredPresignedUpload(firstUserId, "ATTACHMENT", attachmentKey);
        UUID feedUpload = insertExpiredPresignedUpload(firstUserId, "FEED", feedKey);

        try {
            RetentionJobRunner.JobRunResult result = retentionJobRunner.runNow(
                    RetentionJobRunner.Job.PRESIGNED_UPLOADS, false);

            assertThat(result.rowsAffected()).isEqualTo(2);
            assertThat(result.filesDeleted()).isZero();
            assertThat(result.errors()).isZero();
            assertThat(presignedUploadExists(attachmentUpload)).isFalse();
            assertThat(presignedUploadExists(feedUpload)).isFalse();
            assertThat(attachmentExists(attachmentKey)).isTrue();
            assertThat(Files.exists(storagePath(attachmentKey))).isTrue();
            assertThat(Files.exists(storagePath(feedKey))).isTrue();
            assertThat(pendingStorageDeletes(attachmentKey)).isZero();
            assertThat(pendingStorageDeletes(feedKey)).isZero();
            verify(storageService, times(0)).deleteIfExists(attachmentKey);
            verify(storageService, times(0)).deleteIfExists(feedKey);
        } finally {
            jdbcTemplate.update("DELETE FROM public_images WHERE id = ?", imageId);
        }
    }

    @Test
    public void readerCanFinishWhileRetentionDeletionIsPausedBeforeObjectRemoval() throws Exception {
        String key = insertAttachment(null, "now() - interval '40 days'");
        CountDownLatch deletionAtStorageBoundary = new CountDownLatch(1);
        CountDownLatch allowObjectRemoval = new CountDownLatch(1);
        doAnswer(invocation -> {
            deletionAtStorageBoundary.countDown();
            if (!allowObjectRemoval.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for concurrent attachment read");
            }
            return invocation.callRealMethod();
        }).when(storageService).deleteIfExists(key);

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<RetentionJobRunner.JobRunResult> deletion = executor.submit(
                    () -> retentionJobRunner.runNow(RetentionJobRunner.Job.ATTACHMENTS, false));
            assertThat(deletionAtStorageBoundary.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(storageService.read(key)).isEqualTo("synthetic attachment".getBytes());

            allowObjectRemoval.countDown();
            assertThat(deletion.get(10, TimeUnit.SECONDS).rowsAffected()).isEqualTo(1);
        } finally {
            allowObjectRemoval.countDown();
        }
        assertThat(attachmentExists(key)).isFalse();
        assertThat(Files.exists(storagePath(key))).isFalse();
    }

    @Test
    public void attachmentStorageKeyReferencedByAvatarIsNeverDeleted() throws Exception {
        String key = insertAttachment(null, "now() - interval '40 days'");
        jdbcTemplate.update("UPDATE users SET avatar_url = ? WHERE id = ?",
                "/api/v1/files/" + key, firstUserId);

        RetentionJobRunner.JobRunResult first = retentionJobRunner.runNow(
                RetentionJobRunner.Job.ATTACHMENTS, false);

        assertThat(first.rowsAffected()).isZero();
        assertThat(attachmentExists(key)).isTrue();
        assertThat(Files.exists(storagePath(key))).isTrue();
    }

    @Test
    public void canonicalizesEncodedGroupAvatarPathBeforeAttachmentCleanup() throws Exception {
        jdbcTemplate.update("""
                INSERT INTO conversation_members (conversation_id, user_id, role)
                VALUES (?, ?, 'ADMIN')
                """, conversationId, firstUserId);
        String storageKey = "attachments/00000000-0000-0000-0000-00000000000a.txt";
        insertAttachment(storageKey, null, "now() - interval '40 days'");
        String encodedUrl = "/api/v1/files/attachments/00000000-0000-0000-0000-00000000000%61.txt?v=1";

        var update = groupService.updateGroup(firstUserId, conversationId,
                new PatchGroupRequest(null, encodedUrl));

        assertThat(update.avatarUrl()).isEqualTo("/api/v1/files/" + storageKey + "?v=1");
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.ATTACHMENTS, false)
                .rowsAffected()).isZero();
        assertThat(attachmentExists(storageKey)).isTrue();
        assertThat(Files.exists(storagePath(storageKey))).isTrue();
    }

    @Test
    public void cleanupRetainsLegacyEncodedConversationAvatarReferences() throws Exception {
        String storageKey = "attachments/00000000-0000-0000-0000-00000000000a.txt";
        insertAttachment(storageKey, null, "now() - interval '40 days'");
        String legacyAvatarUrl = "/api/v1/files/attachments/00000000-0000-0000-0000-00000000000%61.txt?v=legacy";
        jdbcTemplate.update("UPDATE conversations SET avatar_url = ? WHERE id = ?",
                legacyAvatarUrl, conversationId);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.ATTACHMENTS, false)
                .rowsAffected()).isZero();
        assertThat(attachmentExists(storageKey)).isTrue();
        assertThat(Files.exists(storagePath(storageKey))).isTrue();
    }

    @Test
    public void groupUpdateKeepsFileAfterAttachmentDeleteRollback() throws Exception {
        jdbcTemplate.update("""
                INSERT INTO conversation_members (conversation_id, user_id, role)
                VALUES (?, ?, 'ADMIN')
                """, conversationId, firstUserId);
        String storageKey = insertAttachment(null, "now() - interval '40 days'");
        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_retention_attachment_delete()
                RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'forced retention rollback';
                END
                $$
                """);
        jdbcTemplate.execute("""
                CREATE TRIGGER fail_retention_attachment_delete
                BEFORE DELETE ON message_attachments
                FOR EACH ROW EXECUTE FUNCTION fail_retention_attachment_delete()
                """);

        try {
            RetentionJobRunner.JobRunResult cleanupResult = retentionJobRunner.runNow(
                    RetentionJobRunner.Job.ATTACHMENTS, false);

            assertThat(cleanupResult.rowsAffected()).isZero();
            assertThat(cleanupResult.errors()).isEqualTo(1);
            assertThat(attachmentExists(storageKey)).isTrue();
            assertThat(Files.exists(storagePath(storageKey)))
                    .as("the object must survive when the row delete rolls back")
                    .isTrue();
            var update = groupService.updateGroup(firstUserId, conversationId,
                    new PatchGroupRequest(null, "/api/v1/files/" + storageKey));
            assertThat(update.avatarUrl()).isEqualTo("/api/v1/files/" + storageKey);
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS fail_retention_attachment_delete ON message_attachments");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_retention_attachment_delete()");
        }
    }

    @Test
    public void groupAvatarReferenceLockPreventsConcurrentAttachmentDeletion() throws Exception {
        jdbcTemplate.update("""
                INSERT INTO conversation_members (conversation_id, user_id, role)
                VALUES (?, ?, 'ADMIN')
                """, conversationId, firstUserId);
        String storageKey = insertAttachment(null, "now() - interval '40 days'");
        String avatarUrl = "/api/v1/files/" + storageKey;
        RetentionJobRunner.JobRunResult[] cleanupResult = new RetentionJobRunner.JobRunResult[1];

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(transactionManager).execute(status -> {
                groupService.updateGroup(firstUserId, conversationId,
                        new PatchGroupRequest(null, avatarUrl));
                Future<RetentionJobRunner.JobRunResult> cleanup = executor.submit(
                        () -> retentionJobRunner.runNow(RetentionJobRunner.Job.ATTACHMENTS, false));
                try {
                    cleanupResult[0] = cleanup.get(10, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException("Concurrent attachment cleanup did not finish", failure);
                }
                assertThat(cleanupResult[0].rowsAffected()).isZero();
                assertThat(Files.exists(storagePath(storageKey))).isTrue();
                return null;
            });
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT avatar_url FROM conversations WHERE id = ?", String.class, conversationId))
                .isEqualTo(avatarUrl);
        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.ATTACHMENTS, false)
                .rowsAffected()).isZero();
        assertThat(attachmentExists(storageKey)).isTrue();
        assertThat(Files.exists(storagePath(storageKey))).isTrue();
    }

    @Test
    public void purgesOldTombstonePayloadAndEmbeddingsButKeepsMessagesAndRecentContent() {
        jdbcTemplate.update("INSERT INTO conversation_members (conversation_id, user_id) VALUES (?, ?)",
                conversationId, firstUserId);
        jdbcTemplate.update("INSERT INTO conversation_members (conversation_id, user_id) VALUES (?, ?)",
                conversationId, secondUserId);
        UUID oldTombstone = insertMessage("old private text", timeAgo(Duration.ofDays(31)));
        UUID recentTombstone = insertMessage("recent private text", timeAgo(Duration.ofDays(29)));
        UUID liveMessage = insertMessage("live content", null);
        addEmbedding(oldTombstone);
        addMention(oldTombstone);

        assertThat(retentionJobRunner.runNow(RetentionJobRunner.Job.MESSAGE_TOMBSTONES, false)
                .rowsAffected()).isGreaterThanOrEqualTo(3);

        assertThat(messageExists(oldTombstone)).isTrue();
        assertThat(messageContent(oldTombstone)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM message_embeddings WHERE message_id = ?",
                Integer.class, oldTombstone)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM message_mentions WHERE message_id = ?",
                Integer.class, oldTombstone)).isZero();
        assertThat(messageContent(recentTombstone)).isEqualTo("recent private text");
        assertThat(messageContent(liveMessage)).isEqualTo("live content");
    }

    @Test
    public void dryRunCountsWithoutChangingRowsAndRecordsMetrics() {
        String oldKey = insertIdempotency("dry-run", "now() - interval '26 hours'");
        io.micrometer.core.instrument.Counter dryRunRuns = meterRegistry.counter(
                "nexachat.retention.job.runs", "job", "idempotency", "outcome", "dry_run");
        double before = dryRunRuns.count();

        RetentionJobRunner.JobRunResult result = retentionJobRunner.runNow(
                RetentionJobRunner.Job.IDEMPOTENCY, true);

        assertThat(result.rowsAffected()).isEqualTo(1);
        assertThat(idempotencyExists(oldKey)).isTrue();
        assertThat(dryRunRuns.count()).isEqualTo(before + 1);
        assertThat(meterRegistry.get("nexachat.retention.rows.observed")
                .tag("job", "idempotency").counter().count()).isGreaterThan(0);
    }

    @Test
    public void concurrentRunnersSkipLockedRowsAndDeleteDisjointBatches() throws Exception {
        for (int index = 0; index < 220; index++) {
            insertIdempotency("concurrent-" + index, "now() - interval '2 days'");
        }
        List<String> lockedKeys = new ArrayList<>();
        CountDownLatch rowsLocked = new CountDownLatch(1);
        CountDownLatch releaseLocks = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(3)) {
            Future<?> lockHolder = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                lockedKeys.addAll(jdbcTemplate.query("""
                        SELECT key FROM request_idempotency
                        WHERE user_id = ? AND key LIKE 'concurrent-%'
                          AND created_at <= now() - interval '24 hours'
                        ORDER BY created_at, user_id, key
                        LIMIT 100
                        FOR UPDATE
                        """, (rs, rowNum) -> rs.getString(1), firstUserId));
                rowsLocked.countDown();
                try {
                    if (!releaseLocks.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release deterministic row locks");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while holding deterministic row locks", interrupted);
                }
                return null;
            }));

            try {
                assertThat(rowsLocked.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(lockedKeys).hasSize(100);
                Future<RetentionJobRunner.JobRunResult> first = executor.submit(
                        () -> retentionJobRunner.runNow(RetentionJobRunner.Job.IDEMPOTENCY, false));
                Future<RetentionJobRunner.JobRunResult> second = executor.submit(
                        () -> retentionJobRunner.runNow(RetentionJobRunner.Job.IDEMPOTENCY, false));

                int removed = first.get(10, TimeUnit.SECONDS).rowsAffected()
                        + second.get(10, TimeUnit.SECONDS).rowsAffected();
                assertThat(removed).isEqualTo(120);
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM request_idempotency
                        WHERE user_id = ? AND key LIKE 'concurrent-%'
                        """, Integer.class, firstUserId)).isEqualTo(100);

                String placeholders = String.join(",", java.util.Collections.nCopies(lockedKeys.size(), "?"));
                Object[] parameters = new Object[lockedKeys.size() + 1];
                parameters[0] = firstUserId;
                for (int index = 0; index < lockedKeys.size(); index++) {
                    parameters[index + 1] = lockedKeys.get(index);
                }
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM request_idempotency WHERE user_id = ? AND key IN ("
                                + placeholders + ")",
                        Integer.class, parameters)).isEqualTo(100);
            } finally {
                releaseLocks.countDown();
            }
            lockHolder.get(5, TimeUnit.SECONDS);
        }
    }

    private UUID insertUser(String label) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, phone, password_hash, display_name)
                VALUES (?, ?, ?, ?)
                """, id, ItPhoneRanges.nextPhone(RetentionJobsIT.class), "x".repeat(60), "retention-" + label);
        return id;
    }

    private UUID insertConversation(UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO conversations (id, type, title, created_by)
                VALUES (?, 'GROUP', 'retention fixture', ?)
                """, id, ownerId);
        conversationIds.add(id);
        return id;
    }

    private UUID insertRefreshToken(String expiresAtSql, String revokedAtSql) {
        UUID id = UUID.randomUUID();
        String hash = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO refresh_tokens (id, user_id, token_hash, created_at, expires_at, revoked_at)
                VALUES (?, ?, ?, now() - interval '40 days', %s, %s)
                """.formatted(expiresAtSql, revokedAtSql), id, firstUserId, hash);
        return id;
    }

    private UUID insertDeviceToken(String token, String lastUsedAtSql) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO user_device_tokens (id, user_id, token, created_at, updated_at, last_used_at)
                VALUES (?, ?, ?, now() - interval '200 days', now() - interval '200 days', %s)
                """.formatted(lastUsedAtSql), id, firstUserId, token);
        return id;
    }

    private UUID insertInviteLink(UUID convId, OffsetDateTime expiresAt, Integer maxUses,
                                  int useCount, String updatedAtSql, UUID revokedBy) {
        UUID id = UUID.randomUUID();
        String tokenHash = UUID.randomUUID().toString().replace("-", "");
        String revokedAtSql = revokedBy == null ? "NULL" : "now() - interval '31 days'";
        jdbcTemplate.update("""
                INSERT INTO group_invite_links
                    (id, conversation_id, created_by, token_hash, requires_approval, expires_at,
                     max_uses, use_count, revoked_at, revoked_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, false, ?, ?, ?, %s, ?, now() - interval '40 days', %s)
                """.formatted(revokedAtSql, updatedAtSql), id, convId, firstUserId,
                tokenHash, expiresAt, maxUses, useCount, revokedBy);
        return id;
    }

    private UUID insertJoinRequest(UUID convId, UUID linkId, String status, OffsetDateTime reviewedAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO group_join_requests
                    (id, conversation_id, invite_link_id, user_id, status, created_at, reviewed_at, reviewed_by)
                VALUES (?, ?, ?, ?, ?, now() - interval '40 days', ?, ?)
                """, id, convId, linkId, secondUserId, status, reviewedAt,
                "PENDING".equals(status) ? null : firstUserId);
        return id;
    }

    private UUID insertReminder(String repeatRule, String firedAtSql) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO conversation_reminders
                    (id, conversation_id, created_by, title, remind_at, anchor_at, repeat_rule,
                     fired_at, last_fired_at, created_at, updated_at)
                VALUES (?, ?, ?, 'retention fixture', now() + interval '1 day', now() + interval '1 day',
                        ?, %s, %s, now() - interval '40 days', now() - interval '40 days')
                """.formatted(firedAtSql, firedAtSql), id, conversationId, firstUserId, repeatRule);
        return id;
    }

    private UUID insertPoll(String question, OffsetDateTime closedAt, OffsetDateTime closesAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO polls (id, conversation_id, created_by, question, multiple_choice, anonymous,
                                   closes_at, closed_at, closed_by, deleted_at, created_at)
                VALUES (?, ?, ?, ?, false, false, ?, ?, ?, NULL, now() - interval '400 days')
                """, id, conversationId, firstUserId, question, closesAt, closedAt,
                closedAt == null ? null : firstUserId);
        return id;
    }

    private UUID insertPollOption(UUID pollId, String label) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO poll_options (id, poll_id, position, label) VALUES (?, ?, 0, ?)
                """, id, pollId, label);
        return id;
    }

    private void insertPollVote(UUID pollId, UUID optionId) {
        jdbcTemplate.update("INSERT INTO poll_votes (poll_id, option_id, user_id) VALUES (?, ?, ?)",
                pollId, optionId, secondUserId);
    }

    private UUID insertCallRecord(String state, OffsetDateTime endedAt) {
        UUID id = UUID.randomUUID();
        if ("ENDED".equals(state)) {
            jdbcTemplate.update("""
                    INSERT INTO call_records
                        (call_id, conversation_id, caller_id, callee_id, state, end_reason,
                         started_at, answered_at, ended_at, duration_seconds)
                    VALUES (?, ?, ?, ?, 'ENDED', 'COMPLETED', ?, ?, ?, 8)
                    """, id, conversationId, firstUserId, secondUserId,
                    timeAgo(Duration.ofDays(370)), endedAt, endedAt);
        } else {
            jdbcTemplate.update("""
                    INSERT INTO call_records
                        (call_id, conversation_id, caller_id, callee_id, state, end_reason,
                         started_at, answered_at, ended_at, duration_seconds)
                    VALUES (?, ?, ?, ?, 'ACTIVE', NULL, now() - interval '1 minute', now(), NULL, NULL)
                    """, id, conversationId, firstUserId, secondUserId);
        }
        return id;
    }

    private UUID insertMessage(String content, OffsetDateTime deletedAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type,
                                      content, deleted_at, created_at)
                VALUES (?, ?, ?, ?, 'TEXT', ?, ?, now() - interval '400 days')
                """, id, conversationId, firstUserId, UUID.randomUUID(), content, deletedAt);
        return id;
    }

    private long insertReactionEvent(UUID messageId, String createdAtSql) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO reaction_events (conversation_id, message_id, user_id, emoji, action, created_at)
                VALUES (?, ?, ?, '👍', 'REMOVE', %s) RETURNING id
                """.formatted(createdAtSql), Long.class, conversationId, messageId, secondUserId);
    }

    private UUID insertSummary(String expiresAtSql) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO message_summaries
                    (id, conversation_id, from_seq, to_seq, content_hash, provider, language,
                     payload_json, created_at, expires_at)
                VALUES (?, ?, 1, 1, ?, 'LOCAL', 'EN', '{\"summary\":\"fixture\"}'::jsonb,
                        now() - interval '2 days', %s)
                """.formatted(expiresAtSql), id, conversationId,
                UUID.randomUUID().toString().replace("-", "").repeat(2));
        return id;
    }

    private UUID insertRagCache(String expiresAtSql) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO rag_ask_cache
                    (id, conversation_id, model, question_hash, question_vector, language,
                     payload_json, cited_message_ids, cited_content_hash, created_at, expires_at)
                VALUES (?, ?, 'fixture', ?, decode('00000000', 'hex'), 'EN', '{\"answer\":\"fixture\"}'::jsonb,
                        ARRAY[]::uuid[], ?, now() - interval '2 days', %s)
                """.formatted(expiresAtSql), id, conversationId,
                UUID.randomUUID().toString().replace("-", ""),
                UUID.randomUUID().toString().replace("-", "").repeat(2));
        return id;
    }

    private void insertTranslation(UUID messageId, String expiresAtSql) {
        jdbcTemplate.update("""
                INSERT INTO message_translations
                    (message_id, change_version, target_lang, glossary_hash, source_lang,
                     translated_text, model, provider, created_at, expires_at)
                VALUES (?, 1, 'EN', ?, 'VI', 'fixture translation', 'fixture', 'local',
                        now() - interval '2 days', %s)
                """.formatted(expiresAtSql), messageId, "a".repeat(64));
    }

    private void insertRateWindow(String table, String type, OffsetDateTime windowStart) {
        if (!"summary_request_limits".equals(table) && !"rag_ask_request_limits".equals(table)
                && !"translate_request_limits".equals(table)) {
            throw new IllegalArgumentException("Unsupported test table");
        }
        jdbcTemplate.update("INSERT INTO " + table + " (user_id, window_type, window_start, request_count) "
                        + "VALUES (?, ?, ?, 1)", firstUserId, type, windowStart);
    }

    private String insertIdempotency(String key, String createdAtSql) {
        jdbcTemplate.update("""
                INSERT INTO request_idempotency (user_id, key, endpoint, payload_hash, response_hash, created_at)
                VALUES (?, ?, '/fixture', 'payload', 'response', %s)
                """.formatted(createdAtSql), firstUserId, key);
        return key;
    }

    private String insertAttachment(UUID messageId, String createdAtSql) throws Exception {
        String key = "attachments/" + UUID.randomUUID() + ".txt";
        return insertAttachment(key, messageId, createdAtSql);
    }

    private void createStorageFile(String key) throws Exception {
        Path file = storagePath(key);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "synthetic pending object");
    }

    private UUID insertExpiredPresignedUpload(UUID ownerId, String scope, String storageKey) {
        UUID uploadId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO pending_presigned_uploads (upload_id, owner_id, scope, storage_key, expires_at)
                VALUES (?, ?, ?, ?, now() - interval '2 days')
                """, uploadId, ownerId, scope, storageKey);
        return uploadId;
    }

    private boolean presignedUploadExists(UUID uploadId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pending_presigned_uploads WHERE upload_id = ?)",
                Boolean.class, uploadId));
    }

    private String insertAttachment(String key, UUID messageId, String createdAtSql) throws Exception {
        Path file = storagePath(key);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "synthetic attachment");
        storageKeys.add(key);
        jdbcTemplate.update("""
                INSERT INTO message_attachments
                    (id, message_id, owner_id, storage_key, original_name, mime_type, size_bytes, created_at)
                VALUES (?, ?, ?, ?, 'fixture.txt', 'text/plain', 20, %s)
                """.formatted(createdAtSql), UUID.randomUUID(), messageId, firstUserId, key);
        return key;
    }

    private void addEmbedding(UUID messageId) {
        jdbcTemplate.update("""
                INSERT INTO message_embeddings
                    (message_id, conversation_id, model, dim, vector, content_hash)
                VALUES (?, ?, 'fixture', 1, decode('00000000', 'hex'), ?)
                """, messageId, conversationId, UUID.randomUUID().toString().replace("-", "").repeat(2));
    }

    private void addMention(UUID messageId) {
        jdbcTemplate.update("""
                INSERT INTO message_mentions
                    (message_id, conversation_id, user_id, mention_offset, mention_length)
                VALUES (?, ?, ?, 0, 4)
                """, messageId, conversationId, secondUserId);
    }

    private boolean rowExists(String table, String column, Object id) {
        if (!List.of("refresh_tokens", "user_device_tokens", "group_join_requests",
                "group_invite_bans", "group_invite_links", "conversation_reminders", "poll_options",
                "call_records", "message_summaries", "rag_ask_cache", "reaction_events",
                "message_translations").contains(table)) {
            throw new IllegalArgumentException("Unsupported test table");
        }
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM " + table + " WHERE " + column + " = ?)",
                Boolean.class, id));
    }

    private boolean idempotencyExists(String key) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM request_idempotency WHERE user_id = ? AND key = ?)
                """, Boolean.class, firstUserId, key));
    }

    private boolean attachmentExists(String key) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM message_attachments WHERE storage_key = ?)
                """, Boolean.class, key));
    }

    private int pendingStorageDeletes(String key) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pending_storage_deletions WHERE storage_key = ?",
                Integer.class, key);
        return count == null ? 0 : count;
    }

    private boolean messageExists(UUID id) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM messages WHERE id = ?)", Boolean.class, id));
    }

    private String messageContent(UUID id) {
        return jdbcTemplate.queryForObject("SELECT content FROM messages WHERE id = ?", String.class, id);
    }

    private String pollQuestion(UUID id) {
        return jdbcTemplate.queryForObject("SELECT question FROM polls WHERE id = ?", String.class, id);
    }

    private long pollVersion(UUID id) {
        return jdbcTemplate.queryForObject("SELECT version FROM polls WHERE id = ?", Long.class, id);
    }

    private OffsetDateTime pollDeletedAt(UUID id) {
        return jdbcTemplate.queryForObject("SELECT deleted_at FROM polls WHERE id = ?",
                (rs, rowNum) -> rs.getObject(1, OffsetDateTime.class), id);
    }

    private Path storagePath(String key) {
        return Path.of(System.getProperty("java.io.tmpdir"), "nexachat-retention-it", key);
    }

    private OffsetDateTime timeAgo(Duration duration) {
        return OffsetDateTime.ofInstant(Instant.now().minus(duration), ZoneOffset.UTC);
    }

    private OffsetDateTime timeAhead(Duration duration) {
        return OffsetDateTime.ofInstant(Instant.now().plus(duration), ZoneOffset.UTC);
    }
}
