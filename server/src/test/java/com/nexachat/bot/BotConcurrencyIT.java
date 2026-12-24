package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.service.BotService;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.ws.model.StompUserPrincipal;
import com.nexachat.ws.controller.WsMessageController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Actual PostgreSQL schedules; lock observation, rather than timing, chooses the winner. */
@Import(BotConcurrencyIT.EventConfiguration.class)
class BotConcurrencyIT extends BotTestSupport {
    @Autowired WsMessageController stomp;
    @Autowired MessageService messages;
    @Autowired BotService bots;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired CommittedCreations events;

    @BeforeEach void clearEvents() { events.committed.clear(); }

    @Test void simultaneousRestAndStompRetryCreatesOneOrderedSourceReplyPair() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob), client = UUID.randomUUID();
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        SendMessageRequest request = command(client, "/echo@helper_bot duplicate");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var attempts = new java.util.ArrayList<java.util.concurrent.Future<Void>>();
            new TransactionTemplate(transactionManager).execute(tx -> {
                // Hold the sender's parent row until both real transports are waiting.
                // A start barrier alone could still let one attempt finish before the other enters SQL.
                jdbcTemplate.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", UUID.class, bob.id());
                int pid = jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class);
                attempts.add(executor.submit(() -> {
                    sendText(chat, bob, client, request.content()).andExpect(status().is2xxSuccessful());
                    return null;
                }));
                attempts.add(executor.submit(() -> {
                    stomp.send(chat, request, new StompUserPrincipal(bob.id()));
                    return null;
                }));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname=current_database() AND ? = ANY(pg_blocking_pids(pid))
                          AND query ILIKE '%users%'
                        """, Integer.class, pid)).isEqualTo(2));
                return null;
            });
            for (var attempt : attempts) attempt.get(20, TimeUnit.SECONDS);
        }
        UUID source = jdbcTemplate.queryForObject("SELECT id FROM messages WHERE sender_id=? AND client_message_id=?",
            UUID.class, bob.id(), client);
        assertPair(chat, source, bob);
        assertThat(events.created(chat)).extracting(e -> e.message().id())
            .containsExactly(source, jdbcTemplate.queryForObject("SELECT id FROM messages WHERE reply_to_id=?",
                UUID.class, source));
        // A later cross-transport retry repeats its acknowledgement, never the bot execution.
        stomp.send(chat, request, new StompUserPrincipal(bob.id()));
        assertPair(chat, source, bob);
        assertThat(events.created(chat)).hasSize(2);
    }

    @Test void uninstallCommittedBeforeWaitingSendPreventsReply() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob), client = UUID.randomUUID();
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        CountDownLatch removed = new CountDownLatch(1), release = new CountDownLatch(1);
        var blockerPid = new java.util.concurrent.atomic.AtomicInteger();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var removal = executor.submit(() -> new TransactionTemplate(transactionManager).execute(tx -> {
                bots.setInstalled(alice.id(), chat, "helper_bot", false);
                blockerPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                removed.countDown(); awaitLatch(release); return null;
            }));
            try {
                assertThat(removed.await(10, TimeUnit.SECONDS)).isTrue();
                var send = executor.submit(() -> {
                    stomp.send(chat, command(client, "/echo@helper_bot after removal"), new StompUserPrincipal(bob.id()));
                    return null;
                });
                assertBlockedBy(blockerPid.get());
                assertThat(send.isDone()).isFalse();
                release.countDown(); removal.get(20, TimeUnit.SECONDS); send.get(20, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", chat)).isZero();
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=? AND type='TEXT'", chat)).isEqualTo(1);
        assertThat(events.created(chat)).hasSize(1);
    }

    @Test void sendCommittedBeforeWaitingUninstallRetainsExactlyOneDurableReply() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob), client = UUID.randomUUID();
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        CountDownLatch written = new CountDownLatch(1), release = new CountDownLatch(1);
        var source = new java.util.concurrent.atomic.AtomicReference<UUID>();
        var blockerPid = new java.util.concurrent.atomic.AtomicInteger();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var send = executor.submit(() -> new TransactionTemplate(transactionManager).execute(tx -> {
                source.set(messages.send(bob.id(), chat, command(client, "/echo@helper_bot before removal")).message().id());
                blockerPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                written.countDown(); awaitLatch(release); return null;
            }));
            try {
                assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
                var removal = executor.submit(() -> {
                    deleteAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
                    return null;
                });
                assertBlockedBy(blockerPid.get());
                assertThat(removal.isDone()).isFalse();
                assertThat(events.created(chat)).isEmpty();
                release.countDown(); send.get(20, TimeUnit.SECONDS); removal.get(20, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
        assertThat(countRows("SELECT count(*) FROM conversation_bots WHERE conversation_id=?", chat)).isZero();
        assertPair(chat, source.get(), bob);
        assertThat(events.created(chat)).hasSize(2);
        // Removing a bot after commit does not change replay of a previously committed command.
        stomp.send(chat, command(client, "/echo@helper_bot before removal"), new StompUserPrincipal(bob.id()));
        assertPair(chat, source.get(), bob);
        assertThat(events.created(chat)).hasSize(2);
    }

    @Test void rollbackAfterWritingSourceAndReplyPublishesNeitherAndRetryRecovers() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        UUID chat = openDirect(alice, bob), client = UUID.randomUUID();
        putAs(alice, botsPath(chat) + "/helper_bot").andExpect(status().isOk());
        new TransactionTemplate(transactionManager).execute(tx -> {
            messages.send(bob.id(), chat, command(client, "/echo@helper_bot rollback"));
            tx.setRollbackOnly(); return null;
        });
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=?", chat)).isZero();
        assertThat(events.created(chat)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_id FROM conversations WHERE id=?", UUID.class, chat)).isNull();
        sendText(chat, bob, client, "/echo@helper_bot rollback").andExpect(status().isCreated());
        UUID source = jdbcTemplate.queryForObject("SELECT id FROM messages WHERE sender_id=? AND client_message_id=?",
            UUID.class, bob.id(), client);
        assertPair(chat, source, bob);
        assertThat(events.created(chat)).hasSize(2);
    }

    private void assertBlockedBy(int blockerPid) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname=current_database() AND pid<>pg_backend_pid()
                  AND ? = ANY(pg_blocking_pids(pid)) AND query ILIKE '%conversations%'
                """, Integer.class, blockerPid)).isGreaterThanOrEqualTo(1));
    }
    private void assertPair(UUID chat, UUID source, Actor sender) {
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id=? AND type='TEXT'", chat)).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM messages WHERE reply_to_id=? AND sender_id=?", source, BotCatalog.all().getFirst().id())).isEqualTo(1);
        long sourceSeq = jdbcTemplate.queryForObject("SELECT seq FROM messages WHERE id=?", Long.class, source);
        long replySeq = jdbcTemplate.queryForObject("SELECT seq FROM messages WHERE reply_to_id=?", Long.class, source);
        assertThat(replySeq).isGreaterThan(sourceSeq);
        long sourceVersion = jdbcTemplate.queryForObject("SELECT change_version FROM messages WHERE id=?", Long.class, source);
        long replyVersion = jdbcTemplate.queryForObject("SELECT change_version FROM messages WHERE reply_to_id=?", Long.class, source);
        assertThat(replyVersion).isEqualTo(sourceVersion + 1);
        assertThat(jdbcTemplate.queryForObject("SELECT change_version FROM conversations WHERE id=?", Long.class, chat)).isEqualTo(replyVersion);
        UUID replyKey = UUID.nameUUIDFromBytes(("nexachat:bot:" + source + ":" + BotCatalog.all().getFirst().id())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(jdbcTemplate.queryForObject("SELECT client_message_id FROM messages WHERE reply_to_id=?", UUID.class, source))
            .isEqualTo(replyKey);
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_seq FROM conversations WHERE id=?", Long.class, chat)).isEqualTo(replySeq);
        assertThat(jdbcTemplate.queryForObject("SELECT last_read_seq FROM conversation_members WHERE conversation_id=? AND user_id=?",
            Long.class, chat, sender.id())).isEqualTo(sourceSeq);
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id=?", chat)).isEqualTo(2);
    }
    private static SendMessageRequest command(UUID client, String text) {
        return new SendMessageRequest(client, "TEXT", text, null, List.of());
    }
    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Test schedule timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted);
        }
    }
    @TestConfiguration(proxyBeanMethods = false)
    static class EventConfiguration {
        @Bean CommittedCreations botCommittedCreations() { return new CommittedCreations(); }
    }
    static class CommittedCreations {
        final List<MessageCreatedEvent> committed = new CopyOnWriteArrayList<>();
        @TransactionalEventListener public void created(MessageCreatedEvent event) { committed.add(event); }
        List<MessageCreatedEvent> created(UUID chat) {
            return committed.stream().filter(e -> chat.equals(e.conversationId()) && !e.replay()).toList();
        }
    }
}
