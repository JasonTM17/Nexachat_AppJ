package com.nexachat.bot;


import com.nexachat.bot.service.BotOwnerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.dto.BotOwnerDtos.PatchBotRequest;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.AddMemberRequest;
import com.nexachat.message.service.MessageSendDispatcher;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.ws.model.StompUserPrincipal;
import com.nexachat.ws.controller.WsMessageController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL evidence for plan 03-18 Task 1 admission races across
 * transports and internal transactions: a dynamic installation committed
 * between bounded capture and the conversation lock exercises the REST/STOMP
 * two-attempt dispatcher and the internal REQUIRED safe-fallback/outer-rollback
 * path; owner profile writes take the user write parents before the registry
 * bot row while a source waits on that registry; and cross-chat low-ID/high-ID
 * commits order with explicit poll offset ACK semantics. Schedules use latches
 * and real pg_backend_pid()/pg_blocking_pids() observation, never sleeps.
 */
class ExternalBotAdmissionIT extends BotTestSupport {

    @Autowired BotOwnerService ownerService;
    @Autowired MessageService messageService;
    @Autowired MessageSendDispatcher sendDispatcher;
    @Autowired GroupService groupService;
    @Autowired WsMessageController stomp;
    @Autowired PlatformTransactionManager transactionManager;

    private record BotFixture(UUID id, String username, String token) {
    }

    private BotFixture newBot(Actor owner, String username) throws Exception {
        IssuedBot issued = createOwnedExternalBot(owner, username, "Admission Bot " + username);
        setPingCommand(issued);
        return new BotFixture(issued.id(), issued.username(), issued.token());
    }

    private void install(Actor actor, UUID chat, String username) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put(botsPath(chat) + "/" + username)
                        .header("Authorization", bearer(actor)))
                .andExpect(status().isOk());
    }

    private static SendMessageRequest request(UUID client, String text) {
        return new SendMessageRequest(client, "TEXT", text, null, List.of());
    }

    private long updateIdFor(UUID botId, UUID sourceMessageId) {
        return jdbcTemplate.queryForObject("""
                SELECT update_id FROM bot_updates WHERE bot_id = ? AND source_message_id = ?
                """, Long.class, botId, sourceMessageId);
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

    private ResultActionsHolder botPost(String token, String method, String json) throws Exception {
        var builder = post("/api/v1/bot-api/" + method)
                .header("X-NexaChat-Bot-Token", token);
        if (json != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return new ResultActionsHolder(mockMvc.perform(builder));
    }

    /** Thin wrapper keeping MockMvc result handling local to this class. */
    private record ResultActionsHolder(org.springframework.test.web.servlet.ResultActions actions) {
        JsonNode json(com.fasterxml.jackson.databind.ObjectMapper mapper) throws Exception {
            MvcResult result = actions.andReturn();
            return mapper.readTree(result.getResponse().getContentAsString());
        }
    }

    // ---------------------------------- dynamic install between capture and C

    @Test
    void dynamicInstallBetweenCaptureAndConversationLockRetriesRestAndStompOnce()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        BotFixture botA = newBot(owner, "admit_rest_bot");
        BotFixture botB = newBot(owner, "admit_rest_newbot");
        UUID chat = openDirect(alice, bob);
        install(alice, chat, botA.username());

        // REST: blocker holds the conversation row, inserts botB and commits while
        // the REST send is already past capture and waiting on the conversation lock.
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch insertNow = new CountDownLatch(1);
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger blockerPid = new AtomicInteger();
        UUID restClient = UUID.randomUUID();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject(
                                "SELECT id FROM conversations WHERE id = ? FOR UPDATE",
                                UUID.class, chat);
                        blockerPid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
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
            Future<Void> send = executor.submit(() -> {
                sendText(chat, bob, restClient, "/ping@" + botA.username() + " rest")
                        .andExpect(status().isCreated());
                return null;
            });
            assertBlockedBy(blockerPid.get(), "%conversations%");
            assertThat(send.isDone()).isFalse();
            insertNow.countDown();
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            send.get(20, TimeUnit.SECONDS);
        }
        UUID restSource = jdbcTemplate.queryForObject("""
                SELECT id FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, UUID.class, bob.id(), restClient);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'TEXT'",
                chat)).isEqualTo(1);
        assertThat(updateIdFor(botA.id(), restSource)).isEqualTo(1L);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", botB.id())).isZero();
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id = ?",
                chat)).isEqualTo(2);

        // STOMP on a group conversation hits the same two-attempt dispatcher path.
        Actor admin = newUser("Admin");
        Actor member = newUser("Member");
        BotFixture botC = newBot(owner, "admit_stomp_bot");
        BotFixture botD = newBot(owner, "admit_stomp_newbot");
        UUID group = createGroup(admin, "Admission STOMP group", member);
        install(admin, group, botC.username());

        CountDownLatch ready2 = new CountDownLatch(1);
        CountDownLatch insertNow2 = new CountDownLatch(1);
        CountDownLatch inserted2 = new CountDownLatch(1);
        CountDownLatch release2 = new CountDownLatch(1);
        AtomicInteger blocker2Pid = new AtomicInteger();
        UUID stompClient = UUID.randomUUID();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject(
                                "SELECT id FROM conversations WHERE id = ? FOR UPDATE",
                                UUID.class, group);
                        blocker2Pid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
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
            Future<Void> send = executor.submit(() -> {
                stomp.send(group,
                        request(stompClient, "/ping@" + botC.username() + " stomp"),
                        new StompUserPrincipal(member.id()));
                return null;
            });
            assertBlockedBy(blocker2Pid.get(), "%conversations%");
            assertThat(send.isDone()).isFalse();
            insertNow2.countDown();
            assertThat(inserted2.await(10, TimeUnit.SECONDS)).isTrue();
            release2.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            send.get(20, TimeUnit.SECONDS);
        }
        UUID stompSource = jdbcTemplate.queryForObject("""
                SELECT id FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, UUID.class, member.id(), stompClient);
        assertThat(countRows("""
                SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'TEXT'
                  AND sender_id = ? AND client_message_id = ?
                """, group, member.id(), stompClient)).isEqualTo(1);
        assertThat(updateIdFor(botC.id(), stompSource)).isEqualTo(1L);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", botD.id())).isZero();
    }

    // --------------------- internal REQUIRED fallback / outer rollback (GroupService)

    @Test
    void internalGroupServiceRequiredFallbackAndOuterRollbackStayAtomic() throws Exception {
        Actor owner = newUser("Owner");
        Actor admin = newUser("Admin");
        Actor member = newUser("Member");
        Actor newcomer = newUser("Newcomer");
        BotFixture botA = newBot(owner, "required_a_bot");
        BotFixture botB = newBot(owner, "required_b_bot");
        UUID group = createGroup(admin, "Required atomic group", member);
        install(admin, group, botA.username());

        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch insertNow = new CountDownLatch(1);
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger blockerPid = new AtomicInteger();
        UUID client = UUID.randomUUID();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject(
                                "SELECT id FROM conversations WHERE id = ? FOR UPDATE",
                                UUID.class, group);
                        blockerPid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
                        ready.countDown();
                        awaitLatch(insertNow);
                        jdbcTemplate.update("""
                                INSERT INTO conversation_bots (conversation_id, bot_id, installed_by)
                                VALUES (?, ?, ?)
                                """, group, botB.id(), admin.id());
                        inserted.countDown();
                        awaitLatch(release);
                        return null;
                    }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Void> outer = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        messageService.send(member.id(), group,
                                request(client, "/ping@" + botA.username() + " fallback"));
                        groupService.addMembers(admin.id(), group,
                                new AddMemberRequest(List.of(newcomer.id())));
                        return null;
                    }));
            assertBlockedBy(blockerPid.get(), "%conversations%");
            assertThat(outer.isDone()).isFalse();
            insertNow.countDown();
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            outer.get(20, TimeUnit.SECONDS);
        }
        UUID source = jdbcTemplate.queryForObject("""
                SELECT id FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, UUID.class, member.id(), client);
        assertThat(countRows("""
                SELECT count(*) FROM messages
                WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?
                """, group, source)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content FROM messages
                WHERE conversation_id = ? AND type = 'SYSTEM' AND reply_to_id = ?
                """, String.class, group, source)).contains("routing changed");
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id IN (?, ?)",
                botA.id(), botB.id())).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM conversation_members
                WHERE conversation_id = ? AND user_id = ?
                """, group, newcomer.id())).isEqualTo(1);
        assertThat(countRows("""
                SELECT count(*) FROM messages
                WHERE conversation_id = ? AND type = 'SYSTEM' AND content LIKE ?
                """, group, "Admin added Newcomer")).isEqualTo(1);

        // Outer rollback must undo the source, fallback notice and the REQUIRED
        // GroupService membership/system write together (never an inner commit).
        Actor admin2 = newUser("Admin Two");
        Actor member2 = newUser("Member Two");
        Actor newcomer2 = newUser("Newcomer Two");
        BotFixture botC = newBot(owner, "required_c_bot");
        BotFixture botD = newBot(owner, "required_d_bot");
        UUID group2 = createGroup(admin2, "Required rollback group", member2);
        install(admin2, group2, botC.username());

        CountDownLatch ready2 = new CountDownLatch(1);
        CountDownLatch insertNow2 = new CountDownLatch(1);
        CountDownLatch inserted2 = new CountDownLatch(1);
        CountDownLatch release2 = new CountDownLatch(1);
        AtomicInteger blocker2Pid = new AtomicInteger();
        UUID client2 = UUID.randomUUID();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject(
                                "SELECT id FROM conversations WHERE id = ? FOR UPDATE",
                                UUID.class, group2);
                        blocker2Pid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
                        ready2.countDown();
                        awaitLatch(insertNow2);
                        jdbcTemplate.update("""
                                INSERT INTO conversation_bots (conversation_id, bot_id, installed_by)
                                VALUES (?, ?, ?)
                                """, group2, botD.id(), admin2.id());
                        inserted2.countDown();
                        awaitLatch(release2);
                        return null;
                    }));
            assertThat(ready2.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Void> outer = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        messageService.send(member2.id(), group2,
                                request(client2, "/ping@" + botC.username() + " rolled"));
                        groupService.addMembers(admin2.id(), group2,
                                new AddMemberRequest(List.of(newcomer2.id())));
                        tx.setRollbackOnly();
                        return null;
                    }));
            assertBlockedBy(blocker2Pid.get(), "%conversations%");
            assertThat(outer.isDone()).isFalse();
            insertNow2.countDown();
            assertThat(inserted2.await(10, TimeUnit.SECONDS)).isTrue();
            release2.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            outer.get(20, TimeUnit.SECONDS);
        }
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id = ?",
                group2)).isEqualTo(2);
        assertThat(countRows("""
                SELECT count(*) FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, member2.id(), client2)).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'SYSTEM'
                  AND content LIKE ?
                """, group2, "%routing changed%")).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM conversation_members
                WHERE conversation_id = ? AND user_id = ?
                """, group2, newcomer2.id())).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM messages
                WHERE conversation_id = ? AND type = 'SYSTEM' AND content LIKE ?
                """, group2, "Admin Two added Newcomer Two")).isZero();
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id IN (?, ?)",
                botC.id(), botD.id())).isZero();
    }

    // ------------------------ owner profile write vs source-waiting registry

    @Test
    void ownerProfileWriteTakesUserWriteParentsBeforeRegistryWithoutShareUpgrade()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        BotFixture bot = newBot(owner, "profile_lock_bot");
        UUID chat = openDirect(alice, bob);
        install(alice, chat, bot.username());

        CountDownLatch blockerLocked = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicInteger blockerPid = new AtomicInteger();
        AtomicInteger sourcePid = new AtomicInteger();
        UUID client = UUID.randomUUID();
        try (ExecutorService executor = Executors.newFixedThreadPool(3)) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject(
                                "SELECT id FROM bots WHERE id = ? FOR UPDATE",
                                UUID.class, bot.id());
                        blockerPid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
                        blockerLocked.countDown();
                        awaitLatch(releaseBlocker);
                        return null;
                    }));
            assertThat(blockerLocked.await(10, TimeUnit.SECONDS)).isTrue();

            // Source captures + takes users FOR SHARE, then waits on the registry row.
            Future<?> source = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        sourcePid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
                        sendDispatcher.send(bob.id(), chat,
                                request(client, "/ping@" + bot.username() + " lock"));
                        return null;
                    }));
            assertBlockedBy(blockerPid.get(), "%bots%");
            assertThat(source.isDone()).isFalse();

            // Owner profile write must wait at the user write parents before the bot row.
            Future<?> profile = executor.submit(() ->
                    ownerService.updateBot(owner.id(), bot.id(),
                            new PatchBotRequest("Renamed While Blocked", "Updated", true)));
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(jdbcTemplate.queryForObject("""
                            SELECT count(*) FROM pg_stat_activity
                            WHERE datname = current_database() AND pid <> pg_backend_pid()
                              AND ? = ANY(pg_blocking_pids(pid))
                              AND query ILIKE '%users%'
                              AND query ILIKE '%FOR NO KEY UPDATE%'
                            """, Integer.class, sourcePid.get())).isGreaterThanOrEqualTo(1));
            assertThat(profile.isDone()).isFalse();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT display_name FROM users WHERE id = ?", String.class, bot.id()))
                    .isEqualTo("Admission Bot profile_lock_bot");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                    .isEqualTo(2L);

            releaseBlocker.countDown();
            blocker.get(20, TimeUnit.SECONDS);
            source.get(20, TimeUnit.SECONDS);
            profile.get(20, TimeUnit.SECONDS);
        }
        UUID sourceMessage = jdbcTemplate.queryForObject("""
                SELECT id FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, UUID.class, bob.id(), client);
        assertThat(updateIdFor(bot.id(), sourceMessage)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT display_name FROM users WHERE id = ?", String.class, bot.id()))
                .isEqualTo("Renamed While Blocked");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(3L);
    }

    // ----------------------- cross-chat low-ID commit ordering vs poll offset

    @Test
    void crossChatLowIdCommitBlocksHighCommitAndExplicitOffsetAcksPrefix()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        Actor carol = newUser("Carol");
        BotFixture bot = newBot(owner, "offset_lock_bot");
        UUID chatOne = openDirect(alice, bob);
        UUID chatTwo = openDirect(alice, carol);
        install(alice, chatOne, bot.username());
        install(alice, chatTwo, bot.username());

        CountDownLatch lowWritten = new CountDownLatch(1);
        CountDownLatch releaseLow = new CountDownLatch(1);
        AtomicInteger lowPid = new AtomicInteger();
        UUID lowClient = UUID.randomUUID();
        UUID highClient = UUID.randomUUID();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> low = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        messageService.sendStrictAdmission(bob.id(), chatOne,
                                request(lowClient, "/ping@" + bot.username() + " low"));
                        lowPid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
                        lowWritten.countDown();
                        awaitLatch(releaseLow);
                        return null;
                    }));
            assertThat(lowWritten.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Void> high = executor.submit(() -> {
                sendText(chatTwo, carol, highClient,
                        "/ping@" + bot.username() + " high").andExpect(status().isCreated());
                return null;
            });
            assertBlockedBy(lowPid.get(), "%bots%");
            assertThat(high.isDone()).isFalse();
            releaseLow.countDown();
            low.get(20, TimeUnit.SECONDS);
            high.get(20, TimeUnit.SECONDS);
        }
        UUID lowSource = jdbcTemplate.queryForObject("""
                SELECT id FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, UUID.class, bob.id(), lowClient);
        UUID highSource = jdbcTemplate.queryForObject("""
                SELECT id FROM messages WHERE sender_id = ? AND client_message_id = ?
                """, UUID.class, carol.id(), highClient);
        assertThat(updateIdFor(bot.id(), lowSource)).isEqualTo(1L);
        assertThat(updateIdFor(bot.id(), highSource)).isEqualTo(2L);

        // Explicit offset 2 ACKs only ids < 2 (the low-ID chat) and returns the high id.
        botPost(bot.token(), "getUpdates", "{\"offset\":2}")
                .actions()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(2));
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT poll_ack_offset FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(2L);

        // A lower offset never resurrects the lower terminal id.
        botPost(bot.token(), "getUpdates", "{\"offset\":1}")
                .actions()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(2));
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT poll_ack_offset FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(2L);

        // Offset 3 covers the returned prefix and advances the committed high id.
        botPost(bot.token(), "getUpdates", "{\"offset\":3}")
                .actions()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("ACKED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT poll_ack_offset FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(3L);
    }
}
