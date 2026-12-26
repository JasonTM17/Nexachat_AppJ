package com.nexachat.testutil;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared, non-overlapping phone ranges and FK-ordered fixture cleanup for server ITs. */
public final class ItPhoneRanges {

    private static final Map<String, String> PREFIXES = Map.ofEntries(
            Map.entry("com.nexachat.archive.ArchiveFlowIT", "+84810"),
            Map.entry("com.nexachat.attachment.AttachmentFlowIT", "+84811"),
            Map.entry("com.nexachat.attachment.FileAuthzQueryBudgetIT", "+84803"),
            Map.entry("com.nexachat.attachment.MultipartDefaultTempFileIT", "+84812"),
            Map.entry("com.nexachat.attachment.MultipartTempFileIT", "+84813"),
            Map.entry("com.nexachat.attachment.UploadAdmissionFlowIT", "+84814"),
            Map.entry("com.nexachat.auth.AuthFlowIT", "+84815"),
            Map.entry("com.nexachat.auth.SocialProtectedCookieIT", "+847905"),
            Map.entry("com.nexachat.call.CallFlowIT", "+84816"),
            Map.entry("com.nexachat.contact.ContactConversationIT", "+84817"),
            Map.entry("com.nexachat.conversation.ConversationMuteArchiveFlowIT", "+84818"),
            Map.entry("com.nexachat.conversation.ConversationPinSeenFlowIT", "+84819"),
            Map.entry("com.nexachat.conversation.GroupFlowIT", "+84820"),
            Map.entry("com.nexachat.invite.GroupInviteFlowIT", "+84821"),
            Map.entry("com.nexachat.message.InteractionFlowIT", "+84822"),
            Map.entry("com.nexachat.message.MessageFlowIT", "+84823"),
            Map.entry("com.nexachat.message.ReactionDeltaIdempotencyIT", "+84824"),
            Map.entry("com.nexachat.reminder.ReminderFlowIT", "+84825"),
            Map.entry("com.nexachat.reminder.ReminderSchedulerIT", "+84826"),
            Map.entry("com.nexachat.invite.InviteApprovalMaxUsesIT", "+84827"),
            Map.entry("com.nexachat.invite.InviteJoinIpRateLimitIT", "+84828"),
            Map.entry("com.nexachat.invite.InviteMaxUsesConcurrencyIT", "+84829"),
            Map.entry("com.nexachat.label.LabelFlowIT", "+84840"),
            Map.entry("com.nexachat.location.LiveLocationFlowIT", "+84760"),
            Map.entry("com.nexachat.message.MessageSequenceGuaranteeIT", "+84841"),
            Map.entry("com.nexachat.message.MentionRetryIdempotencyIT", "+84842"),
            Map.entry("com.nexachat.message.RagLexicalIndexIT", "+84843"),
            Map.entry("com.nexachat.perf.ServerHotPathPerfIT", "+84844"),
            Map.entry("com.nexachat.robustness.StompInputRobustnessIT", "+84845"),
            Map.entry("com.nexachat.ws.WsPayloadSecurityIT", "+84846"),
            Map.entry("com.nexachat.firebase.auth.FirebaseLeaseRevocationRaceIT", "+84847"),
            Map.entry("com.nexachat.config.RequestBodySizeLimitChunkedIT", "+84848"),
            Map.entry("com.nexachat.auth.AuthorizationSqlBudgetIT", "+84849"),
            Map.entry("com.nexachat.message.IdempotencyConcurrencyIT", "+84850"),
            Map.entry("com.nexachat.message.MessageFeatureFlowIT", "+84851"),
            Map.entry("com.nexachat.message.MessageMentionFlowIT", "+84852"),
            Map.entry("com.nexachat.message.MessagePageHydrationSqlIT", "+84733"),
            Map.entry("com.nexachat.message.MessageRateLimitFlowIT", "+84853"),
            Map.entry("com.nexachat.message.MessageRecallBoundaryIT", "+84854"),
            Map.entry("com.nexachat.message.SyncDeltaMessageGapIT", "+84855"),
            Map.entry("com.nexachat.message.SuppressedMessagePrivacyIT", "+84778"),
            Map.entry("com.nexachat.conversation.UnreadCountConcurrencyIT", "+84856"),
            Map.entry("com.nexachat.presence.PresenceFlowIT", "+84857"),
            Map.entry("com.nexachat.auth.AuthRateLimitIT", "+84858"),
            Map.entry("com.nexachat.rag.AskOptOutUncitedCacheIT", "+84859"),
            Map.entry("com.nexachat.rag.AskNegativeSemanticCacheIT", "+84801"),
            Map.entry("com.nexachat.rag.AskProviderFirstSemanticCacheIT", "+84802"),
            Map.entry("com.nexachat.summary.ConversationAiOptOutIT", "+84860"),
            Map.entry("com.nexachat.summary.SummaryOptOutIT", "+84861"),
            Map.entry("com.nexachat.summary.SummaryApiIT", "+84862"),
            Map.entry("com.nexachat.rag.AskEditUncitedCacheIT", "+84863"),
            Map.entry("com.nexachat.rag.AskRecallUncitedCacheIT", "+84864"),
            Map.entry("com.nexachat.rag.AskHistoryReceiptIT", "+84720"),
            Map.entry("com.nexachat.rag.RagCitationHashIT", "+84891"),
            Map.entry("com.nexachat.rag.RagContextRaceIT", "+84711"),
            Map.entry("com.nexachat.rag.RagSourceVisibilityIT", "+84719"),
            Map.entry("com.nexachat.rag.RagMediaContextInvalidationIT", "+84731"),
            Map.entry("com.nexachat.rag.RagHybridFtsIT", "+84722"),
            Map.entry("com.nexachat.summary.SummaryResponseBoundaryApiIT", "+84712"),
            Map.entry("com.nexachat.attachment.AvatarOrphanSweepIT", "+84865"),
            Map.entry("com.nexachat.retention.RetentionJobsIT", "+84866"),
            Map.entry("com.nexachat.user.UserSettingsFlowIT", "+84867"),
            Map.entry("com.nexachat.auth.AccessTokenRevocationIT", "+84868"),
            Map.entry("com.nexachat.auth.AccountDeletionD4RegressionIT", "+84869"),
            Map.entry("com.nexachat.auth.AccountDeletionFlowIT", "+84870"),
            Map.entry("com.nexachat.auth.AccountDeletionFirebaseProjectionIT", "+84871"),
            Map.entry("com.nexachat.auth.AuthorizationRouteMatrixIT", "+84872"),
            Map.entry("com.nexachat.auth.AuthorizationFieldAllowlistIT", "+84873"),
            Map.entry("com.nexachat.auth.ChangePasswordBcryptBoundIT", "+84874"),
            Map.entry("com.nexachat.auth.LoginPasswordRehashIT", "+84795"),
            Map.entry("com.nexachat.auth.CorsAndHeadersIT", "+84875"),
            Map.entry("com.nexachat.auth.GoogleSignInDisabledIT", "+84876"),
            Map.entry("com.nexachat.auth.GoogleSignInIT", "+84877"),
            Map.entry("com.nexachat.auth.RefreshRevocationRaceIT", "+84878"),
            Map.entry("com.nexachat.auth.RagStatsAuthorizationIT", "+84879"),
            Map.entry("com.nexachat.auth.RefreshRotationReplayIT", "+84880"),
            Map.entry("com.nexachat.auth.SecurityAbuseIT", "+84881"),
            Map.entry("com.nexachat.auth.SensitiveRequestLoggingIT", "+84882"),
            Map.entry("com.nexachat.auth.SecurityRound3IT", "+84883"),
            Map.entry("com.nexachat.robustness.MultipartInputRobustnessIT", "+84884"),
            Map.entry("com.nexachat.robustness.RangeAndNestedBodyRobustnessIT", "+84885"),
            Map.entry("com.nexachat.robustness.RestInputRobustnessIT", "+84886"),
            Map.entry("com.nexachat.robustness.ExtendedRouteRobustnessIT", "+84887"),
            Map.entry("com.nexachat.user.AccountDeletionAttachmentLockOrderIT", "+84888"),
            Map.entry("com.nexachat.attachment.StorageOutsideTransactionIT", "+84830"),
            Map.entry("com.nexachat.auth.GoogleSignInSignupIT", "+84831"),
            Map.entry("com.nexachat.auth.GoogleOnlyAccountDeletionIT", "+84896"),
            Map.entry("com.nexachat.auth.AccountDeletionFailureRecoveryIT", "+84898"),
            Map.entry("com.nexachat.recovery.GoogleOnlyEmailRemovalIT", "+84897"),
            Map.entry("com.nexachat.auth.MembershipGuardMatrixIT", "+84832"),
            Map.entry("com.nexachat.contact.ContactByEmailIT", "+84833"),
            Map.entry("com.nexachat.message.MessageCommitOrderIT", "+84834"),
            Map.entry("com.nexachat.message.SyncCursorCompatibilityIT", "+84835"),
            Map.entry("com.nexachat.message.SyncCursorMigrationIT", "+84836"),
            Map.entry("com.nexachat.message.SyncCursorRollbackIT", "+84837"),
            Map.entry("com.nexachat.message.SyncLockOrderIT", "+84838"),
            Map.entry("com.nexachat.message.SyncMutationPagingIT", "+84839"),
            Map.entry("com.nexachat.message.SyncV2ChangePageClampIT", "+84889"),
            Map.entry("com.nexachat.migration.UnversionedMessageBackfillIT", "+84890"),
            Map.entry("com.nexachat.poll.PollAdmissionScopeIT", "+84765"),
            Map.entry("com.nexachat.e2ee.E2eeFlowIT", "+84899"),
            Map.entry("com.nexachat.e2ee.E2eeActivationPolicyIT", "+84700"),
            Map.entry("com.nexachat.e2ee.AdminE2eeControlIT", "+84791"),
            Map.entry("com.nexachat.ws.AdmissionRealtimeScopeIT", "+84701"),
            Map.entry("com.nexachat.ws.AdmissionRealtimeMetadataIT", "+84702"),
            Map.entry("com.nexachat.admin.AlertPipelineIT", "+84703"),
            Map.entry("com.nexachat.auth.AdminRouteAuthorizationIT", "+84704"),
            Map.entry("com.nexachat.disappearing.DisappearingMessagesIT", "+84705"),
            Map.entry("com.nexachat.streak.StreakFlowIT", "+84706"),
            Map.entry("com.nexachat.feed.FeedFlowIT", "+84707"),
            Map.entry("com.nexachat.feed.FeedAdminFlowIT", "+84708"),
            Map.entry("com.nexachat.feed.FeedRetentionIT", "+84710"),
            Map.entry("com.nexachat.summary.SummaryScopeApiIT", "+84709"),
            Map.entry("com.nexachat.social.SocialSettingsFlowIT", "+84713"),
            Map.entry("com.nexachat.notes.NotesFlowIT", "+84714"),
            Map.entry("com.nexachat.notes.NotesImageVariantIT", "+84779"),
            Map.entry("com.nexachat.notes.NotesUploadAdmissionIT", "+84783"),
            Map.entry("com.nexachat.user.UserBlockRateLimitIT", "+84784"),
            Map.entry("com.nexachat.migration.NotesMigrationIT", "+84715"),
            Map.entry("com.nexachat.migration.ActivityHistoryMigrationIT", "+84730"),
            Map.entry("com.nexachat.migration.RagMediaContextMigrationIT", "+84732"),
            Map.entry("com.nexachat.migration.FeedVideoMigrationIT", "+84716"),
            Map.entry("com.nexachat.feed.SocialModerationIT", "+84717"),
            Map.entry("com.nexachat.migration.SocialModerationMigrationIT", "+84718"),
            Map.entry("com.nexachat.scheduled.ScheduledMessageFlowIT", "+84766"),
            Map.entry("com.nexachat.scheduled.ScheduledMessageDispatchIT", "+84767"),
            Map.entry("com.nexachat.translate.TranslationSuppressionIT", "+84892"),
            Map.entry("com.nexachat.translate.TranslateRequestLimitRepositoryIT", "+84893"),
            Map.entry("com.nexachat.translate.TranslateConcurrentRefundIT", "+84721"),
            Map.entry("com.nexachat.conversation.GroupInfoIT", "+84725"),
            Map.entry("com.nexachat.presence.OnlineFriendsIT", "+84726"),
            Map.entry("com.nexachat.friend.FriendFlowIT", "+84724"),
            Map.entry("com.nexachat.activity.ActivityAndNotesMediaIT", "+84723"),
            Map.entry("com.nexachat.activity.ActivityFlowIT", "+84782"),
            Map.entry("com.nexachat.conversation.GroupMemberCapBoundaryIT", "+84894"),
            Map.entry("com.nexachat.translate.TranslateTxRollbackIT", "+84895"),
            Map.entry("com.nexachat.call.CallGroupExclusionIT", "+84727"),
            Map.entry("com.nexachat.conversation.GroupCallRateLimitIT", "+84728"),
            Map.entry("com.nexachat.conversation.GroupCallStabilityIT", "+84729"),
            Map.entry("com.nexachat.conversation.GroupCallActiveIT", "+84800"),
            Map.entry("com.nexachat.auth.AdminConsoleCorsIT", "+84377"),
            // Brief 375 owns these two suites. AskApiIT inserts "+849" + 9 digits, and
            // SearchTrigramIndexIT keeps "+8493". Neither file is edited here, so every
            // other suite uses a +848xx range that overlaps neither stem.
            Map.entry("com.nexachat.message.SearchTrigramIndexIT", "+8493"),
            Map.entry("com.nexachat.bot.BotFlowIT", "+84501"),
            Map.entry("com.nexachat.bot.BotConcurrencyIT", "+84502"),
            Map.entry("com.nexachat.bot.BotIdentityIT", "+84503"),
            Map.entry("com.nexachat.bot.BotHumanAuthIT", "+84504"),
            Map.entry("com.nexachat.bot.BotHumanRelationshipsIT", "+84505"),
            Map.entry("com.nexachat.bot.BotOwnerFlowIT", "+84506"),
            Map.entry("com.nexachat.bot.BotDiscoveryIT", "+84507"),
            Map.entry("com.nexachat.bot.ExternalBotConcurrencyIT", "+84508"),
            Map.entry("com.nexachat.bot.ExternalBotFlowIT", "+84509"),
            Map.entry("com.nexachat.bot.BotWebhookControlIT", "+84510"),
            Map.entry("com.nexachat.bot.BotWebhookDeliveryIT", "+84511"),
            Map.entry("com.nexachat.bot.BotWebhookConcurrencyIT", "+84512"),
            Map.entry("com.nexachat.bot.ExternalBotAdmissionIT", "+84513"),
            Map.entry("com.nexachat.bot.ExternalBotLifecycleIT", "+84514"),
            Map.entry("com.nexachat.admin.AdminBotGovernanceIT", "+84515"),
            Map.entry("com.nexachat.auth.AccountDeletionScrubIT", "+84768"),
            Map.entry("com.nexachat.auth.AdminMessageMonitorIT", "+84776"),
            Map.entry("com.nexachat.auth.AdminLoginAuditIT", "+84774"),
            Map.entry("com.nexachat.auth.SecurityITBase", "+84769"),
            Map.entry("com.nexachat.auth.AdminPhoneHijackIT", "+84770"),
            Map.entry("com.nexachat.message.ReactionEventRepositoryIT", "+84771"),
            Map.entry("com.nexachat.scheduled.ScheduledMessageLockOrderIT", "+84772"),
            Map.entry("com.nexachat.conversation.ConversationWallpaperFlowIT", "+84773"),
            Map.entry("com.nexachat.feed.FollowFlowIT", "+84775"),
            Map.entry("com.nexachat.auth.PhonePrivacyBlockIT", "+84777"),
            Map.entry("com.nexachat.auth.AdminUserActivityIT", "+84780"),
            Map.entry("com.nexachat.auth.ContentSafetyPipelineIT", "+84781"),
            Map.entry("com.nexachat.auth.AdminSecurityFeaturesIT", "+84793"),
            Map.entry("com.nexachat.report.admin.ReportWorkflowIT", "+84792"),
            Map.entry("com.nexachat.auth.AdminBulkAuditIT", "+84794"),
            Map.entry("com.nexachat.auth.AdminAuditGovernanceIT", "+84796"),
            Map.entry("com.nexachat.auth.AdminOpsToolsIT", "+84797"),
            Map.entry("com.nexachat.auth.AdminRoleAccessMatrixIT", "+84785"),
            Map.entry("com.nexachat.auth.AdminLiveAuthorityIT", "+84786"),
            Map.entry("com.nexachat.auth.AdminMfaStepUpIT", "+84787"),
            Map.entry("com.nexachat.auth.AdminPasskeyIT", "+84788"),
            Map.entry("com.nexachat.ops.SchedulerPoolLockIT", "+84740"),
            Map.entry("com.nexachat.notification.webpush.WebPushFlowIT", "+84741"));

    private static final Map<String, AtomicInteger> SEQUENCES = new ConcurrentHashMap<>();
    private static final Map<String, String> FIXTURE_PHONES = new ConcurrentHashMap<>();

    private ItPhoneRanges() {
    }

    public static String prefixFor(Class<?> integrationTest) {
        String prefix = PREFIXES.get(integrationTest.getName());
        if (prefix == null) {
            throw new IllegalArgumentException("No integration-test phone range registered for "
                    + integrationTest.getName());
        }
        return prefix;
    }

    public static String nextPhone(Class<?> integrationTest) {
        String prefix = prefixFor(integrationTest);
        AtomicInteger sequence = SEQUENCES.computeIfAbsent(integrationTest.getName(),
                ignored -> new AtomicInteger(ThreadLocalRandom.current().nextInt(900_000)));
        int suffix = sequence.getAndIncrement();
        if (suffix > 999_999) {
            throw new IllegalStateException("Integration-test phone range exhausted for "
                    + integrationTest.getName());
        }
        return prefix + String.format(Locale.ROOT, "%06d", suffix);
    }

    /** Returns one stable, class-scoped phone for each legacy fixture key. */
    public static String phoneFor(Class<?> integrationTest, String fixturePhone) {
        if (fixturePhone == null || fixturePhone.isBlank()) {
            throw new IllegalArgumentException("Fixture phone key must not be blank");
        }
        String key = integrationTest.getName() + "\u0000" + fixturePhone;
        return FIXTURE_PHONES.computeIfAbsent(key, ignored -> nextPhone(integrationTest));
    }

    /**
     * Removes rows owned by this suite in FK order. Conversations include rows
     * created by the suite's users, joined by them, or containing their messages.
     */
    public static void clean(JdbcTemplate jdbcTemplate, Class<?> integrationTest, String... additionalPhones) {
        String prefix = prefixFor(integrationTest) + "%";
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(jdbcTemplate);
        MapSqlParameterSource userParams = new MapSqlParameterSource("prefix", prefix);
        StringBuilder userSql = new StringBuilder("SELECT id FROM users WHERE phone LIKE :prefix");
        List<String> extras = new ArrayList<>();
        if (additionalPhones != null) {
            for (String phone : additionalPhones) {
                if (phone != null && !phone.isBlank()) {
                    extras.add(phone);
                }
            }
        }
        if (!extras.isEmpty()) {
            userSql.append(" OR phone IN (:additionalPhones)");
            userParams.addValue("additionalPhones", extras);
        }

        List<java.util.UUID> userIds = named.query(userSql.toString(), userParams,
                (resultSet, rowNum) -> uuid(resultSet, "id"));
        if (userIds.isEmpty()) {
            return;
        }

        MapSqlParameterSource scope = new MapSqlParameterSource("userIds", userIds);
        List<java.util.UUID> conversationIds = named.query("""
                        SELECT DISTINCT conversation_id AS id
                        FROM (
                            SELECT c.id AS conversation_id
                            FROM conversations c
                            LEFT JOIN conversation_members cm ON cm.conversation_id = c.id
                            WHERE c.created_by IN (:userIds) OR cm.user_id IN (:userIds)
                            UNION
                            SELECT m.conversation_id
                            FROM messages m
                            WHERE m.sender_id IN (:userIds)
                        ) owned_conversations
                        """,
                scope, (resultSet, rowNum) -> uuid(resultSet, "id"));

        String messageScope = "sender_id IN (:userIds)";
        String conversationScope = "FALSE";
        if (!conversationIds.isEmpty()) {
            scope.addValue("conversationIds", conversationIds);
            messageScope += " OR conversation_id IN (:conversationIds)";
            conversationScope = "conversation_id IN (:conversationIds)";
        }
        String messageIds = "SELECT id FROM messages WHERE (" + messageScope + ")";

        named.update("DELETE FROM message_attachments WHERE owner_id IN (:userIds) OR message_id IN ("
                + messageIds + ")", scope);
        named.update("DELETE FROM message_reactions WHERE user_id IN (:userIds) OR message_id IN ("
                + messageIds + ")", scope);
        named.update("DELETE FROM reaction_events WHERE user_id IN (:userIds) OR " + conversationScope
                + " OR message_id IN (" + messageIds + ")", scope);
        named.update("DELETE FROM pinned_messages WHERE pinned_by IN (:userIds) OR " + conversationScope
                + " OR message_id IN (" + messageIds + ")", scope);
        named.update("DELETE FROM messages WHERE " + messageScope, scope);
        named.update("DELETE FROM conversation_members WHERE user_id IN (:userIds) OR " + conversationScope, scope);
        if (!conversationIds.isEmpty()) {
            named.update("DELETE FROM conversations WHERE id IN (:conversationIds)", scope);
        }
        // These user FKs are not ON DELETE CASCADE. Conversation cleanup removes the
        // rows that belong to this suite's conversations; these deletes clear any
        // remaining reference before the users themselves go.
        named.update("DELETE FROM poll_votes WHERE user_id IN (:userIds)", scope);
        named.update("DELETE FROM polls WHERE created_by IN (:userIds) OR closed_by IN (:userIds)", scope);
        named.update("DELETE FROM group_invite_links WHERE created_by IN (:userIds)"
                + " OR revoked_by IN (:userIds)", scope);
        named.update("DELETE FROM group_join_requests WHERE reviewed_by IN (:userIds)", scope);
        named.update("DELETE FROM users WHERE id IN (:userIds)", scope);
    }

    public static Map<String, String> registeredPrefixes() {
        return Map.copyOf(PREFIXES);
    }

    private static java.util.UUID uuid(ResultSet resultSet, String column) throws SQLException {
        return resultSet.getObject(column, java.util.UUID.class);
    }
}
