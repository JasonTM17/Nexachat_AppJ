package com.nexachat.bot;


import com.nexachat.bot.service.BotOwnerService;
import com.nexachat.bot.service.BotService;
import com.nexachat.bot.service.BotUpdateMaterializer;
import com.nexachat.bot.repository.BotUpdateRepository;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos.CreateBotRequest;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerCommandRequest;
import com.nexachat.bot.dto.BotOwnerDtos.PatchBotRequest;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.AddMemberRequest;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.service.MessageSendDispatcher;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.user.service.UserBlockService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL evidence for plan 03-06: commit-ordered per-bot update IDs,
 * rollback ID reuse, installed-set change retry/safe fallback, current-source
 * privacy guards before dedup, restricted reply writer semantics, TTL/queue
 * caps, blocks, reinstall/leave-rejoin epochs, E2EE, owner/token rotation and
 * normal seq/inbox/read/event behavior. Concurrency races use explicit
 * latches and pg_blocking_pids rather than sleeps or mock-only privacy.
 */
@Import(ExternalBotConcurrencyIT.EventConfiguration.class)
class ExternalBotConcurrencyIT extends BotTestSupport {

    @Autowired BotOwnerService ownerService;
    @Autowired BotService botService;
    @Autowired MessageService messageService;
    @Autowired MessageSendDispatcher sendDispatcher;
    @Autowired BotUpdateRepository updateRepository;
    @Autowired BotUpdateMaterializer materializer;
    @Autowired GroupService groupService;
    @Autowired UserBlockService blockService;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired CommittedCreations events;

    private record BotFixture(UUID id, UUID ownerId, String username, String displayName,
                              long credentialGeneration) {
    }

    private record SourceRef(UUID id, long changeVersion, long seq, Instant expiresAt) {
    }

    private record UpdateRef(long updateId, UUID sourceMessageId, String state,
                             long sourceRevision, UUID installationEpoch,
                             UUID requesterMembershipEpoch, Instant createdAt,
                             Instant expiresAt) {
    }

    // --------------------------------------------------------------- fixtures

    private BotFixture createBot(com.nexachat.testutil.FeatureItSupport.Actor owner,
                                 String username, String displayName, String... commands) {
        var fresh = ownerService.createBot(owner.id(), UUID.randomUUID(),
                new CreateBotRequest(username, displayName, "Concurrency test bot"));
        if (commands.length > 0) {
            List<OwnerCommandRequest> rows = Arrays.stream(commands)
                    .map(command -> new OwnerCommandRequest(command, "Handle " + command, ""))
                    .toList();
            ownerService.replaceCommands(owner.id(), fresh.bot().id(), new CommandsRequest(rows));
        }
        return new BotFixture(fresh.bot().id(), owner.id(), username, displayName,
                fresh.credentialGeneration());
    }

    private void install(Actor actor, UUID chat, BotFixture bot) throws Exception {
        putAs(actor, botsPath(chat) + "/" + bot.username()).andExpect(status().isOk());
    }

    private MessageService.SendResult reply(BotFixture bot, UUID chat, UUID sourceId,
                                            long updateId, UUID client, String text) {
        return replyWithGeneration(bot, bot.credentialGeneration(), chat, sourceId, updateId,
                client, text);
    }

    private MessageService.SendResult replyWithGeneration(BotFixture bot, long generation,
                                                          UUID chat, UUID sourceId,
                                                          long updateId, UUID client,
                                                          String text) {
        return messageService.sendExternalBotMessage(new MessageService.ExternalBotSend(
                bot.id(), generation, chat, client, text, sourceId, updateId));
    }

    private SourceRef dispatchCommand(UUID chat, Actor sender, BotFixture bot, String arguments)
            throws Exception {
        UUID client = UUID.randomUUID();
        sendText(chat, sender, client, "/ping@" + bot.username()
                + (arguments == null || arguments.isBlank() ? "" : " " + arguments))
                .andExpect(status().isCreated());
        return source(sender.id(), client);
    }

    private SourceRef source(UUID senderId, UUID clientId) {
        return jdbcTemplate.queryForObject("""
                SELECT id, change_version, seq, expires_at FROM messages
                WHERE sender_id = ? AND client_message_id = ?
                """, (rs, rowNum) -> new SourceRef(
                rs.getObject("id", UUID.class), rs.getLong("change_version"),
                rs.getLong("seq"), instant(rs, "expires_at")), senderId, clientId);
    }

    private UpdateRef updateForSource(UUID botId, UUID sourceId) {
        return jdbcTemplate.queryForObject("""
                SELECT update_id, source_message_id, state, source_revision,
                       installation_epoch, requester_membership_epoch, created_at, expires_at
                FROM bot_updates WHERE bot_id = ? AND source_message_id = ?
                """, (rs, rowNum) -> new UpdateRef(
                rs.getLong("update_id"), rs.getObject("source_message_id", UUID.class),
                rs.getString("state"), rs.getLong("source_revision"),
                rs.getObject("installation_epoch", UUID.class),
                rs.getObject("requester_membership_epoch", UUID.class),
                instant(rs, "created_at"), instant(rs, "expires_at")), botId, sourceId);
    }

    private List<UpdateRef> updates(UUID botId) {
        return jdbcTemplate.query("""
                SELECT update_id, source_message_id, state, source_revision,
                       installation_epoch, requester_membership_epoch, created_at, expires_at
                FROM bot_updates WHERE bot_id = ? ORDER BY update_id
                """, (rs, rowNum) -> new UpdateRef(
                rs.getLong("update_id"), rs.getObject("source_message_id", UUID.class),
                rs.getString("state"), rs.getLong("source_revision"),
                rs.getObject("installation_epoch", UUID.class),
                rs.getObject("requester_membership_epoch", UUID.class),
                instant(rs, "created_at"), instant(rs, "expires_at")), botId);
    }

    private static SendMessageRequest request(UUID client, String text) {
        return new SendMessageRequest(client, "TEXT", text, null, List.of());
    }

    private static ApiException failure(ThrowingCallable call) {
        ApiException exception = catchThrowableOfType(ApiException.class, call);
        assertThat(exception).isNotNull();
        return exception;
    }

    private void assertBlockedBy(int blockerPid, String queryPattern) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND pid <> pg_backend_pid()
                          AND ? = ANY(pg_blocking_pids(pid)) AND query ILIKE ?
                        """, Integer.class, blockerPid, queryPattern)).isGreaterThanOrEqualTo(1));
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test schedule timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static Instant instant(java.sql.ResultSet rs, String column)
            throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    // ------------------------------------------------------- commit ordering

    @Test
    void concurrentCrossChatSourcesAllocateCommitOrderedIdsAndRollbackReusesUnpublishedId()
            throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob"), carol = newUser("Carol"),
                dave = newUser("Dave");
        UUID chat1 = openDirect(alice, bob), chat2 = openDirect(alice, carol),
                chat3 = openDirect(alice, dave);
        BotFixture bot = createBot(alice, "order_test_bot", "Order Bot");
        install(alice, chat1, bot);
        install(alice, chat2, bot);
        install(alice, chat3, bot);

        CountDownLatch t1Written = new CountDownLatch(1), release1 = new CountDownLatch(1);
        CountDownLatch t2Written = new CountDownLatch(1), release2 = new CountDownLatch(1);
        AtomicInteger firstPid = new AtomicInteger();
        AtomicInteger rollbackPid = new AtomicInteger();
        UUID firstClient = UUID.randomUUID(), secondClient = UUID.randomUUID();
        UUID rollbackClient = UUID.randomUUID(), afterRollbackClient = UUID.randomUUID();

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> first = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        messageService.sendStrictAdmission(bob.id(), chat1,
                                request(firstClient, "/ping@" + bot.username() + " one"));
                        firstPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()",
                                Integer.class));
                        t1Written.countDown();
                        awaitLatch(release1);
                        return null;
                    }));
            assertThat(t1Written.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> second = executor.submit(() -> {
                sendText(chat2, carol, secondClient,
                        "/ping@" + bot.username() + " two").andExpect(status().isCreated());
                return null;
            });
            assertBlockedBy(firstPid.get(), "%bots%");
            assertThat(second.isDone()).isFalse();
            release1.countDown();
            first.get(20, TimeUnit.SECONDS);
            second.get(20, TimeUnit.SECONDS);

            List<UpdateRef> ordered = updates(bot.id());
            assertThat(ordered).extracting(UpdateRef::updateId).containsExactly(1L, 2L);
            assertThat(ordered.get(0).sourceMessageId()).isEqualTo(source(bob.id(), firstClient).id());
            assertThat(ordered.get(1).sourceMessageId()).isEqualTo(source(carol.id(), secondClient).id());
            assertThat(jdbcTemplate.queryForObject("SELECT next_update_id FROM bots WHERE id = ?", Long.class, bot.id()))
                    .isEqualTo(2L);

            Future<?> rollback = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        messageService.sendStrictAdmission(dave.id(), chat3,
                                request(rollbackClient, "/ping@" + bot.username() + " rolled"));
                        rollbackPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()",
                                Integer.class));
                        t2Written.countDown();
                        awaitLatch(release2);
                        tx.setRollbackOnly();
                        return null;
                    }));
            assertThat(t2Written.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> afterRollback = executor.submit(() -> {
                sendText(chat1, bob, afterRollbackClient,
                        "/ping@" + bot.username() + " after").andExpect(status().isCreated());
                return null;
            });
            assertBlockedBy(rollbackPid.get(), "%bots%");
            assertThat(afterRollback.isDone()).isFalse();
            release2.countDown();
            rollback.get(20, TimeUnit.SECONDS);
            afterRollback.get(20, TimeUnit.SECONDS);
        }

        assertThat(countRows("SELECT count(*) FROM messages WHERE sender_id = ? AND client_message_id = ?",
                dave.id(), rollbackClient)).isZero();
        assertThat(countRows("SELECT count(*) FROM messages WHERE sender_id = ? AND client_message_id = ?",
                bob.id(), afterRollbackClient)).isEqualTo(1);
        List<UpdateRef> finalRows = updates(bot.id());
        assertThat(finalRows).extracting(UpdateRef::updateId).containsExactly(1L, 2L, 3L);
        assertThat(finalRows.get(2).sourceMessageId())
                .isEqualTo(source(bob.id(), afterRollbackClient).id());
        assertThat(jdbcTemplate.queryForObject("SELECT next_update_id FROM bots WHERE id = ?", Long.class, bot.id())).isEqualTo(3L);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND source_message_id = ?",
                bot.id(), source(bob.id(), afterRollbackClient).id())).isEqualTo(1);
    }

    // -------------------------------------------- installed-set change retry

    @Test
    void dispatcherRetriesOnceOnInstalledSetChangeWhileSafeSendFallsBackToNotice()
            throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        BotFixture botA = createBot(alice, "install_a_bot", "Install A", "ping");
        BotFixture botB = createBot(alice, "install_b_bot", "Install B", "ping");
        UUID chat = openDirect(alice, bob);
        install(alice, chat, botA);

        CountDownLatch ready = new CountDownLatch(1), insertNow = new CountDownLatch(1),
                inserted = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger blockerPid = new AtomicInteger();
        UUID client = UUID.randomUUID();
        MessageService.SendResult result;
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject("SELECT id FROM conversations WHERE id = ? FOR UPDATE",
                                UUID.class, chat);
                        blockerPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()",
                                Integer.class));
                        ready.countDown();
                        awaitLatch(insertNow);
                        jdbcTemplate.update("""
                                INSERT INTO conversation_bots (conversation_id, bot_id, installed_by)
                                VALUES (?, ?, ?)
                                """, chat, botB.id(), alice.id());
                        inserted.countDown();
                        awaitLatch(release);
                        return null;
                    }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            Future<MessageService.SendResult> send = executor.submit(() ->
                    sendDispatcher.send(bob.id(), chat, request(client, "/ping")));
            assertBlockedBy(blockerPid.get(), "%conversations%");
            insertNow.countDown();
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            result = send.get(20, TimeUnit.SECONDS);
        }
        assertThat(result.created()).isTrue();
        SourceRef source = source(bob.id(), client);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND sender_id = ? AND type = 'TEXT'",
                chat, bob.id())).isEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?",
                chat, source.id())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT content FROM messages WHERE reply_to_id = ? AND type = 'SYSTEM'",
                String.class, source.id())).startsWith("Choose a bot:");
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id IN (?, ?)",
                botA.id(), botB.id())).isZero();

        Actor owner2 = newUser("Owner Two"), admin = newUser("Admin"), member = newUser("Member");
        BotFixture botC = createBot(owner2, "fallback_c_bot", "Fallback C", "ping");
        BotFixture botD = createBot(owner2, "fallback_d_bot", "Fallback D", "ping");
        UUID group = createGroup(admin, "Fallback group", member);
        install(admin, group, botC);

        CountDownLatch ready2 = new CountDownLatch(1), insertNow2 = new CountDownLatch(1),
                inserted2 = new CountDownLatch(1), release2 = new CountDownLatch(1);
        AtomicInteger blocker2Pid = new AtomicInteger();
        UUID client2 = UUID.randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject("SELECT id FROM conversations WHERE id = ? FOR UPDATE",
                                UUID.class, group);
                        blocker2Pid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()",
                                Integer.class));
                        ready2.countDown();
                        awaitLatch(insertNow2);
                        jdbcTemplate.update("""
                                INSERT INTO conversation_bots (conversation_id, bot_id, installed_by)
                                VALUES (?, ?, ?)
                                """, group, botD.id(), admin.id());
                        inserted2.countDown();
                        awaitLatch(release2);
                        return null;
                    }));
            assertThat(ready2.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> safe = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        messageService.send(member.id(), group, request(client2, "/ping"));
                        return null;
                    }));
            assertBlockedBy(blocker2Pid.get(), "%conversations%");
            insertNow2.countDown();
            assertThat(inserted2.await(10, TimeUnit.SECONDS)).isTrue();
            release2.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            safe.get(20, TimeUnit.SECONDS);
        }
        SourceRef fallbackSource = source(member.id(), client2);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?",
                group, fallbackSource.id())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT content FROM messages WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?",
                String.class, group, fallbackSource.id())).contains("routing changed");
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id IN (?, ?)",
                botC.id(), botD.id())).isZero();
    }

    // ----------------------------------------------- source privacy/restricted

    @Test
    void replyWriterEnforcesSourceRevisionRecallExpiryDroppedAckAndFingerprintBeforeDedup()
            throws Exception {
        Actor owner = newUser("Owner"), admin = newUser("Admin"), member = newUser("Member");
        BotFixture bot = createBot(owner, "privacy_src_bot", "Privacy Source", "ping");

        // Direct chat: successful reply, replay, fingerprint conflict and guard-before-dedup on recall.
        UUID chat = openDirect(admin, member);
        install(admin, chat, bot);
        events.clear();
        UUID client = UUID.randomUUID();
        sendText(chat, admin, client, "/ping@" + bot.username() + " hello")
                .andExpect(status().isCreated());
        SourceRef source = source(admin.id(), client);
        UpdateRef update = updateForSource(bot.id(), source.id());
        assertThat(update.sourceRevision()).isEqualTo(source.changeVersion());
        assertThat(update.requesterMembershipEpoch()).isEqualTo(jdbcTemplate.queryForObject(
                "SELECT membership_epoch FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                UUID.class, chat, admin.id()));
        assertThat(update.installationEpoch()).isEqualTo(jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                UUID.class, chat, bot.id()));
        assertThat(update.expiresAt()).isAfter(update.createdAt());

        BotUpdateMaterializer.MaterializeResult materialized = materializer.materialize(bot.id(),
                update.updateId());
        assertThat(materialized.valid()).isTrue();
        assertThat(materialized.update().sourceMessageId()).isEqualTo(source.id());
        assertThat(materialized.update().chatType()).isEqualTo("direct");
        assertThat(materialized.update().senderId()).isEqualTo(admin.id());
        assertThat(materialized.update().text()).isEqualTo("/ping@" + bot.username() + " hello");
        assertThat(materialized.update().commandName()).isEqualTo("ping");
        assertThat(materialized.update().targetUsername()).isEqualTo(bot.username());
        assertThat(materialized.update().arguments()).isEqualTo("hello");
        assertThat(materialized.update().sourceRevision()).isEqualTo(source.changeVersion());

        UUID replyClient = UUID.randomUUID();
        MessageService.SendResult created = reply(bot, chat, source.id(), update.updateId(),
                replyClient, "hello");
        assertThat(created.created()).isTrue();
        assertThat(created.message().senderId()).isEqualTo(bot.id());
        assertThat(created.message().replyToId()).isEqualTo(source.id());
        assertThat(created.message().content()).isEqualTo("Privacy Source (@privacy_src_bot)\nhello");
        assertThat(created.message().seq()).isGreaterThan(source.seq());
        assertThat(created.message().changeVersion()).isEqualTo(source.changeVersion() + 1);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'TEXT'",
                chat)).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ?",
                chat)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_id FROM conversations WHERE id = ?",
                UUID.class, chat)).isEqualTo(created.message().id());
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_seq FROM conversations WHERE id = ?",
                Long.class, chat)).isEqualTo(created.message().seq());
        assertThat(jdbcTemplate.queryForObject("SELECT last_read_seq FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                Long.class, chat, admin.id())).isEqualTo(source.seq());
        assertThat(jdbcTemplate.queryForObject("SELECT last_read_seq FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                Long.class, chat, member.id())).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM conversation_streaks
                WHERE user_low_id = ? OR user_high_id = ?
                """, bot.id(), bot.id())).isZero();
        assertThat(events.created(chat)).extracting(e -> e.message().id())
                .containsExactly(source.id(), created.message().id());

        long changeBeforeReplay = jdbcTemplate.queryForObject(
                "SELECT change_version FROM conversations WHERE id = ?", Long.class, chat);
        MessageService.SendResult replay = reply(bot, chat, source.id(), update.updateId(),
                replyClient, "hello");
        assertThat(replay.created()).isFalse();
        assertThat(replay.message().id()).isEqualTo(created.message().id());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'TEXT'",
                chat)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT change_version FROM conversations WHERE id = ?",
                Long.class, chat)).isEqualTo(changeBeforeReplay);
        assertThat(failure(() -> reply(bot, chat, source.id(), update.updateId(),
                replyClient, "changed")))
                .extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.IDEMPOTENCY_KEY_REUSED);

        messageService.delete(admin.id(), chat, source.id());
        assertThat(failure(() -> reply(bot, chat, source.id(), update.updateId(),
                replyClient, "hello"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);
        assertThat(materializer.materialize(bot.id(), update.updateId()).valid()).isFalse();

        // Edited source invalidates the capability.
        UUID groupEdit = createGroup(admin, "Edited source group", member);
        install(admin, groupEdit, bot);
        SourceRef editedSource = dispatchCommand(groupEdit, member, bot, "before");
        UpdateRef editedUpdate = updateForSource(bot.id(), editedSource.id());
        messageService.edit(member.id(), groupEdit, editedSource.id(),
                "/ping@" + bot.username() + " changed");
        assertThat(failure(() -> reply(bot, groupEdit, editedSource.id(), editedUpdate.updateId(),
                UUID.randomUUID(), "reply"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);
        assertThat(materializer.materialize(bot.id(), editedUpdate.updateId()).error())
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);

        // Source-message expiry invalidates it.
        UUID groupSourceExpiry = createGroup(admin, "Expired source group", member);
        install(admin, groupSourceExpiry, bot);
        SourceRef expiringSource = dispatchCommand(groupSourceExpiry, member, bot, "expire-source");
        UpdateRef expiringUpdate = updateForSource(bot.id(), expiringSource.id());
        jdbcTemplate.update("UPDATE messages SET expires_at = now() - interval '1 second' WHERE id = ?",
                expiringSource.id());
        assertThat(failure(() -> reply(bot, groupSourceExpiry, expiringSource.id(),
                expiringUpdate.updateId(), UUID.randomUUID(), "reply")))
                .extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);
        assertThat(materializer.materialize(bot.id(), expiringUpdate.updateId()).error())
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);

        // Update TTL expiry invalidates it.
        UUID groupUpdateExpiry = createGroup(admin, "Expired update group", member);
        install(admin, groupUpdateExpiry, bot);
        SourceRef updateExpiringSource = dispatchCommand(groupUpdateExpiry, member, bot, "expire-update");
        UpdateRef updateExpiring = updateForSource(bot.id(), updateExpiringSource.id());
        jdbcTemplate.update("""
                UPDATE bot_updates
                SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day'
                WHERE bot_id = ? AND update_id = ?
                """, bot.id(), updateExpiring.updateId());
        assertThat(failure(() -> reply(bot, groupUpdateExpiry, updateExpiringSource.id(),
                updateExpiring.updateId(), UUID.randomUUID(), "reply")))
                .extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);

        // ACKED capability stays valid until TTL; DROPPED never authorizes.
        jdbcTemplate.update("""
                UPDATE bot_updates SET state = 'DROPPED', drop_reason = 'test-isolate'
                WHERE bot_id = ? AND state = 'READY'
                """, bot.id());
        UUID groupAck = createGroup(admin, "Acked group", member);
        install(admin, groupAck, bot);
        SourceRef ackedSource = dispatchCommand(groupAck, member, bot, "ack");
        UpdateRef ackedUpdate = updateForSource(bot.id(), ackedSource.id());
        UUID leaseId = UUID.randomUUID();
        var claimed = updateRepository.claimNext(bot.id(), leaseId, Instant.now().plusSeconds(30));
        assertThat(claimed).isPresent();
        assertThat(claimed.get().updateId()).isEqualTo(ackedUpdate.updateId());
        assertThat(updateRepository.ack(bot.id(), ackedUpdate.updateId(), leaseId,
                claimed.get().claimGeneration(), 0L)).isEqualTo(1);
        assertThat(reply(bot, groupAck, ackedSource.id(), ackedUpdate.updateId(),
                UUID.randomUUID(), "after-ack").created()).isTrue();

        SourceRef droppedSource = dispatchCommand(groupAck, member, bot, "drop");
        UpdateRef droppedUpdate = updateForSource(bot.id(), droppedSource.id());
        assertThat(updateRepository.drop(bot.id(), droppedUpdate.updateId(), "test-drop")).isEqualTo(1);
        assertThat(failure(() -> reply(bot, groupAck, droppedSource.id(), droppedUpdate.updateId(),
                UUID.randomUUID(), "reply"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);
    }

    // ------------------------------- install/rejoin/block/E2EE/owner fences

    @Test
    void replyWriterEnforcesCurrentInstallationMembershipBlocksE2eeAndOwnerBeforeDedup()
            throws Exception {
        Actor owner = newUser("Owner"), admin = newUser("Admin"), member = newUser("Member");
        BotFixture bot = createBot(owner, "fence_current_bot", "Fence Current", "ping");

        // Remove + reinstall changes installation_epoch; old capability never resurrects.
        UUID directChat = openDirect(admin, member);
        install(admin, directChat, bot);
        SourceRef beforeReinstall = dispatchCommand(directChat, admin, bot, "before");
        UpdateRef reinstallUpdate = updateForSource(bot.id(), beforeReinstall.id());
        botService.setInstalled(admin.id(), directChat, bot.username(), false);
        botService.setInstalled(admin.id(), directChat, bot.username(), true);
        assertThat(failure(() -> reply(bot, directChat, beforeReinstall.id(),
                reinstallUpdate.updateId(), UUID.randomUUID(), "old")))
                .extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        assertThat(materializer.materialize(bot.id(), reinstallUpdate.updateId()).error())
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        SourceRef afterReinstall = dispatchCommand(directChat, admin, bot, "after");
        UpdateRef afterReinstallUpdate = updateForSource(bot.id(), afterReinstall.id());
        assertThat(reply(bot, directChat, afterReinstall.id(), afterReinstallUpdate.updateId(),
                UUID.randomUUID(), "new").created()).isTrue();

        // Leave + rejoin changes requester membership_epoch; old capability never resurrects.
        UUID rejoinGroup = createGroup(admin, "Rejoin guard group", member);
        install(admin, rejoinGroup, bot);
        SourceRef beforeLeave = dispatchCommand(rejoinGroup, member, bot, "before-leave");
        UpdateRef leaveUpdate = updateForSource(bot.id(), beforeLeave.id());
        groupService.leave(member.id(), rejoinGroup);
        assertThat(failure(() -> reply(bot, rejoinGroup, beforeLeave.id(), leaveUpdate.updateId(),
                UUID.randomUUID(), "left"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);
        groupService.addMembers(admin.id(), rejoinGroup,
                new AddMemberRequest(List.of(member.id())));
        assertThat(failure(() -> reply(bot, rejoinGroup, beforeLeave.id(), leaveUpdate.updateId(),
                UUID.randomUUID(), "rejoined"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_SOURCE_NOT_FOUND);
        SourceRef afterRejoin = dispatchCommand(rejoinGroup, member, bot, "after-rejoin");
        UpdateRef afterRejoinUpdate = updateForSource(bot.id(), afterRejoin.id());
        assertThat(reply(bot, rejoinGroup, afterRejoin.id(), afterRejoinUpdate.updateId(),
                UUID.randomUUID(), "admitted").created()).isTrue();

        // Both DIRECT block directions fence replies; unblock restores the same capability;
        // blocked source admission never creates an update.
        SourceRef blockedSource = dispatchCommand(directChat, admin, bot, "block-source");
        UpdateRef blockUpdate = updateForSource(bot.id(), blockedSource.id());
        blockService.block(admin.id(), member.id());
        assertThat(failure(() -> reply(bot, directChat, blockedSource.id(), blockUpdate.updateId(),
                UUID.randomUUID(), "blocked-caller"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        assertThat(materializer.materialize(bot.id(), blockUpdate.updateId()).error())
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        blockService.unblock(admin.id(), member.id());
        assertThat(reply(bot, directChat, blockedSource.id(), blockUpdate.updateId(),
                UUID.randomUUID(), "unblocked").created()).isTrue();
        blockService.block(member.id(), admin.id());
        assertThat(failure(() -> reply(bot, directChat, blockedSource.id(), blockUpdate.updateId(),
                UUID.randomUUID(), "blocked-peer"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        int updatesBeforeBlockedSend = countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?",
                bot.id());
        UUID suppressedClient = UUID.randomUUID();
        sendText(directChat, admin, suppressedClient, "/ping@" + bot.username() + " suppressed")
                .andExpect(status().isCreated());
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND source_message_id = ?",
                bot.id(), source(admin.id(), suppressedClient).id())).isZero();
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", bot.id()))
                .isEqualTo(updatesBeforeBlockedSend);
        blockService.block(admin.id(), member.id());
        UUID blockedClient = UUID.randomUUID();
        sendText(directChat, admin, blockedClient, "/ping@" + bot.username() + " refused")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("BLOCKED"));
        assertThat(countRows("SELECT count(*) FROM messages WHERE sender_id = ? AND client_message_id = ?",
                admin.id(), blockedClient)).isZero();
        blockService.unblock(admin.id(), member.id());
        blockService.unblock(member.id(), admin.id());

        // E2EE turns the chat unavailable and ordinary plain source routing stops.
        SourceRef e2eeSource = dispatchCommand(directChat, admin, bot, "e2ee");
        UpdateRef e2eeUpdate = updateForSource(bot.id(), e2eeSource.id());
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", directChat);
        assertThat(failure(() -> reply(bot, directChat, e2eeSource.id(), e2eeUpdate.updateId(),
                UUID.randomUUID(), "encrypted"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        assertThat(materializer.materialize(bot.id(), e2eeUpdate.updateId()).error())
                .isEqualTo(ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        int updatesBeforeE2eeSend = countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?",
                bot.id());
        UUID e2eeClient = UUID.randomUUID();
        sendText(directChat, admin, e2eeClient, "/ping@" + bot.username() + " plain")
                .andExpect(status().isConflict());
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", bot.id()))
                .isEqualTo(updatesBeforeE2eeSend);
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = FALSE WHERE id = ?", directChat);
        assertThat(reply(bot, directChat, e2eeSource.id(), e2eeUpdate.updateId(),
                UUID.randomUUID(), "restored").created()).isTrue();

        // Owner suspension, bot disable and token rotation/revocation are admitted before dedup.
        SourceRef ownerSource = dispatchCommand(directChat, admin, bot, "owner");
        UpdateRef ownerUpdate = updateForSource(bot.id(), ownerSource.id());
        UUID reusableClient = UUID.randomUUID();
        assertThat(reply(bot, directChat, ownerSource.id(), ownerUpdate.updateId(),
                reusableClient, "ok").created()).isTrue();
        jdbcTemplate.update("UPDATE users SET suspended_at = now(), suspended_reason = 'Check' WHERE id = ?",
                owner.id());
        assertThat(failure(() -> reply(bot, directChat, ownerSource.id(), ownerUpdate.updateId(),
                reusableClient, "ok"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_UNAVAILABLE);
        assertThat(materializer.materialize(bot.id(), ownerUpdate.updateId()).error())
                .isEqualTo(ApiErrorCode.BOT_UNAVAILABLE);
        jdbcTemplate.update("UPDATE users SET suspended_at = NULL, suspended_reason = NULL WHERE id = ?",
                owner.id());
        ownerService.updateBot(owner.id(), bot.id(), new PatchBotRequest(null, null, false));
        assertThat(failure(() -> reply(bot, directChat, ownerSource.id(), ownerUpdate.updateId(),
                reusableClient, "ok"))).extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_UNAVAILABLE);
        ownerService.updateBot(owner.id(), bot.id(), new PatchBotRequest(null, null, true));
        assertThat(reply(bot, directChat, ownerSource.id(), ownerUpdate.updateId(),
                reusableClient, "ok").created()).isFalse();

        var rotated = ownerService.rotateToken(owner.id(), bot.id(), UUID.randomUUID());
        assertThat(failure(() -> replyWithGeneration(bot, bot.credentialGeneration(),
                directChat, ownerSource.id(), ownerUpdate.updateId(), UUID.randomUUID(), "stale")))
                .extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_TOKEN_INVALID);
        assertThat(replyWithGeneration(bot, rotated.credentialGeneration(), directChat,
                ownerSource.id(), ownerUpdate.updateId(), UUID.randomUUID(), "fresh").created())
                .isTrue();
        var revoked = ownerService.revokeToken(owner.id(), bot.id());
        assertThat(failure(() -> replyWithGeneration(bot, revoked.credentialGeneration(),
                directChat, ownerSource.id(), ownerUpdate.updateId(), UUID.randomUUID(), "revoked")))
                .extracting(ApiException::getCode)
                .isEqualTo(ApiErrorCode.BOT_TOKEN_INVALID);
    }

    // ------------------------------------------------ TTL, cap and notice

    @Test
    void sourceAndUpdateTtlFollowTheShorterBoundAndFullQueuePreservesSourceWithBusyNotice()
            throws Exception {
        Actor owner = newUser("Owner"), admin = newUser("Admin"), member = newUser("Member"),
                other = newUser("Other");
        BotFixture bot = createBot(owner, "ttl_cap_test_bot", "TTL Cap", "ping");

        UUID disappearingChat = openDirect(admin, member);
        jdbcTemplate.update("UPDATE conversations SET disappearing_seconds = 3600 WHERE id = ?",
                disappearingChat);
        install(admin, disappearingChat, bot);
        SourceRef disappearingSource = dispatchCommand(disappearingChat, admin, bot, "ttl");
        UpdateRef ttlUpdate = updateForSource(bot.id(), disappearingSource.id());
        assertThat(disappearingSource.expiresAt()).isNotNull();
        assertThat(ttlUpdate.expiresAt()).isEqualTo(disappearingSource.expiresAt());

        UUID defaultChat = openDirect(admin, other);
        install(admin, defaultChat, bot);
        SourceRef defaultSource = dispatchCommand(defaultChat, admin, bot, "default-ttl");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT expires_at = created_at + interval '24 hours'
                FROM bot_updates WHERE bot_id = ? AND source_message_id = ?
                """, Boolean.class, bot.id(), defaultSource.id())).isTrue();

        // Full queue: 10,000 pending rows preserve the human source and emit a busy notice.
        Actor capAdmin = newUser("Cap Admin"), capMember = newUser("Cap Member");
        BotFixture capBot = createBot(owner, "cap_queue_bot", "Cap Queue", "ping");
        UUID capChat = openDirect(capAdmin, capMember);
        install(capAdmin, capChat, capBot);
        UUID installEpoch = jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                UUID.class, capChat, capBot.id());
        UUID membershipEpoch = jdbcTemplate.queryForObject(
                "SELECT membership_epoch FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                UUID.class, capChat, capAdmin.id());
        jdbcTemplate.update("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content,
                                      peer_suppressed, change_version, created_at)
                SELECT ?, ?, gen_random_uuid(), 'TEXT', 'seed', FALSE, 1, now()
                FROM generate_series(1, 10000)
                """, capChat, capAdmin.id());
        jdbcTemplate.update("""
                INSERT INTO bot_updates
                    (bot_id, update_id, source_message_id, conversation_id, source_sender_id,
                     source_revision, installation_epoch, requester_membership_epoch,
                     state, expires_at)
                SELECT ?, m.rn, m.id, ?, ?, 1, ?, ?, 'READY', now() + interval '24 hours'
                FROM (
                    SELECT id, row_number() OVER (ORDER BY id) AS rn
                    FROM messages WHERE conversation_id = ? AND content = 'seed'
                ) m
                """, capBot.id(), capChat, capAdmin.id(), installEpoch, membershipEpoch, capChat);
        jdbcTemplate.update("UPDATE bots SET next_update_id = 10000 WHERE id = ?", capBot.id());
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", capBot.id()))
                .isEqualTo(10000);

        UUID fullClient = UUID.randomUUID();
        sendText(capChat, capAdmin, fullClient, "/ping@" + capBot.username() + " overflow")
                .andExpect(status().isCreated());
        SourceRef fullSource = source(capAdmin.id(), fullClient);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", capBot.id()))
                .isEqualTo(10000);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND source_message_id = ?",
                capBot.id(), fullSource.id())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT next_update_id FROM bots WHERE id = ?",
                Long.class, capBot.id())).isEqualTo(10000L);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?",
                capChat, fullSource.id())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content FROM messages
                WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?
                """, String.class, capChat, fullSource.id())).contains("busy");
    }

    // ------------------------------------------------------------ config

    @TestConfiguration(proxyBeanMethods = false)
    static class EventConfiguration {
        @Bean
        CommittedCreations externalBotCommittedCreations() {
            return new CommittedCreations();
        }
    }

    static class CommittedCreations {
        final List<MessageCreatedEvent> committed = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        public void created(MessageCreatedEvent event) {
            committed.add(event);
        }

        void clear() {
            committed.clear();
        }

        List<MessageCreatedEvent> created(UUID chat) {
            return committed.stream()
                    .filter(event -> chat.equals(event.conversationId()) && !event.replay())
                    .toList();
        }
    }
}
