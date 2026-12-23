package com.nexachat.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.delivery.BotDeliveryProperties;
import com.nexachat.bot.delivery.BotWebhookWorker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL and synthetic HTTPS concurrency evidence for plan 03-10
 * Task 2: committed policy/install/source/member/config/drop/token/owner races
 * before admission, admitted-bytes limitation and stale 2xx ACK after
 * generation changes, ordered head retention, receiver dedup identity, and a
 * real PostgreSQL row blocker pausing materialization (never arbitrary sleeps
 * as the race mechanism; only bounded latches/blockers to hold real work).
 */
@Import(BotTestSupport.SyntheticWebhookConfiguration.class)
class BotWebhookConcurrencyIT extends BotTestSupport {

    private static final String SECRET_ONE = "secret_ONE-race_123";
    private static final String SECRET_TWO = "secret_TWO-race_456";
    private static final String TEST_KEY = syntheticKey();

    @Autowired
    private BotWebhookWorker worker;
    @Autowired
    private BotDeliveryProperties deliveryProperties;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private record Scenario(Actor owner, Actor alice, Actor bob, IssuedBot bot,
                            UUID chat, UUID source, long updateId) {
    }

    @BeforeEach
    void resetFixture() {
        SyntheticWebhook.reset();
        SyntheticWebhook.start();
        BotDeliveryProperties defaults = new BotDeliveryProperties();
        deliveryProperties.setDns(defaults.getDns());
        deliveryProperties.setHttp(defaults.getHttp());
        deliveryProperties.setWorker(defaults.getWorker());
        deliveryProperties.getEncryption().setKey(TEST_KEY);
        deliveryProperties.getEncryption().setKeyVersion(1);
    }

    @AfterAll
    static void stopReceiver() {
        SyntheticWebhook.stop();
    }

    private static String syntheticKey() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (i + 97);
        }
        return java.util.Base64.getEncoder().encodeToString(key);
    }

    private Scenario prepare(String username, String path) throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, username, "Race Bot " + username);
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "race payload");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url(path), SECRET_ONE);
        return new Scenario(owner, alice, bob, bot, chat, source, updateId);
    }

    private void pauseAtDnsLookup() {
        SyntheticWebhook.blockNextDnsLookup();
        worker.runOnce();
        assertThat(SyntheticWebhook.awaitDnsLookupBlocked(10)).isTrue();
    }

    private void releaseDnsAndAwaitIdle() {
        SyntheticWebhook.releaseDnsLookup();
        awaitIdle();
    }

    private void awaitIdle() {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(worker.inFlightCount()).isZero());
    }

    private long updateIdFor(UUID botId, UUID sourceMessageId) {
        return jdbcTemplate.queryForObject("""
                SELECT update_id FROM bot_updates WHERE bot_id = ? AND source_message_id = ?
                """, Long.class, botId, sourceMessageId);
    }

    private SyntheticWebhook.CapturedWebhook awaitRequest(int count) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(SyntheticWebhook.requests()).hasSizeGreaterThanOrEqualTo(count));
        return SyntheticWebhook.requests().get(count - 1);
    }

    private void awaitState(UUID botId, long updateId, String state) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(botUpdateState(botId, updateId)).isEqualTo(state));
    }

    private void markDueNow(UUID botId, long updateId) {
        jdbcTemplate.update("""
                UPDATE bot_updates SET next_attempt_at = now() - interval '1 second'
                WHERE bot_id = ? AND update_id = ?
                """, botId, updateId);
    }

    private String dropReason(UUID botId, long updateId) {
        return jdbcTemplate.queryForObject(
                "SELECT drop_reason FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                String.class, botId, updateId);
    }

    private long deliveryGeneration(UUID botId) {
        return jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, botId);
    }

    // ------------------------------------------- policy before admission

    @Test
    void e2eePolicyCommittedBeforeAdmissionSuppressesBytes() throws Exception {
        Scenario s = prepare("race_e2ee_bot", "/hook");
        pauseAtDnsLookup();
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", s.chat());
        releaseDnsAndAwaitIdle();

        awaitState(s.bot().id(), s.updateId(), "DROPPED");
        assertThat(dropReason(s.bot().id(), s.updateId())).isEqualTo("chat_unavailable");
        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM bot_dispatch_config WHERE bot_id = ?",
                java.time.OffsetDateTime.class, s.bot().id())).isNull();
    }

    @Test
    void uninstallCommittedBeforeAdmissionSuppressesBytes() throws Exception {
        Scenario s = prepare("race_install_bot", "/hook");
        pauseAtDnsLookup();
        mockMvc.perform(delete(botsPath(s.chat()) + "/" + s.bot().username())
                        .header(HttpHeaders.AUTHORIZATION, bearer(s.alice())))
                .andExpect(status().isOk());
        releaseDnsAndAwaitIdle();

        awaitState(s.bot().id(), s.updateId(), "DROPPED");
        assertThat(dropReason(s.bot().id(), s.updateId())).isEqualTo("chat_unavailable");
        assertThat(SyntheticWebhook.requests()).isEmpty();
    }

    @Test
    void sourceChangeCommittedBeforeAdmissionSuppressesBytes() throws Exception {
        Scenario s = prepare("race_source_bot", "/hook");
        pauseAtDnsLookup();
        jdbcTemplate.update("""
                UPDATE messages
                SET deleted_at = now(), change_version = change_version + 1
                WHERE id = ?
                """, s.source());
        releaseDnsAndAwaitIdle();

        awaitState(s.bot().id(), s.updateId(), "DROPPED");
        assertThat(dropReason(s.bot().id(), s.updateId())).isEqualTo("source_ineligible");
        assertThat(SyntheticWebhook.requests()).isEmpty();
    }

    @Test
    void membershipEpochChangeCommittedBeforeAdmissionSuppressesBytes() throws Exception {
        Scenario s = prepare("race_member_bot", "/hook");
        pauseAtDnsLookup();
        jdbcTemplate.update("""
                UPDATE conversation_members
                SET membership_epoch = gen_random_uuid()
                WHERE conversation_id = ? AND user_id = ?
                """, s.chat(), s.alice().id());
        releaseDnsAndAwaitIdle();

        awaitState(s.bot().id(), s.updateId(), "DROPPED");
        assertThat(dropReason(s.bot().id(), s.updateId())).isEqualTo("source_ineligible");
        assertThat(SyntheticWebhook.requests()).isEmpty();
    }

    // ------------------------------------------- control/owner races before admission

    @Test
    void configChangeBeforeAdmissionNeverDeliversOldGenerationAndPreservesPending() throws Exception {
        Scenario s = prepare("race_config_bot", "/hook");
        pauseAtDnsLookup();
        setOwnerWebhook(s.owner(), s.bot(), SyntheticWebhook.url("/hook2"), SECRET_TWO);
        assertThat(deliveryGeneration(s.bot().id())).isEqualTo(2L);
        releaseDnsAndAwaitIdle();

        assertThat(botUpdateState(s.bot().id(), s.updateId())).isEqualTo("READY");
        assertThat(updateAttempts(s.bot().id(), s.updateId())).isEqualTo(1);
        assertThat(SyntheticWebhook.requests()).isEmpty();

        worker.runOnce();
        SyntheticWebhook.CapturedWebhook request = awaitRequest(1);
        assertThat(request.path()).isEqualTo("/hook2");
        assertThat(request.secretHeader()).isEqualTo(SECRET_TWO);
        awaitState(s.bot().id(), s.updateId(), "ACKED");
        assertThat(updateAttempts(s.bot().id(), s.updateId())).isEqualTo(2);
    }

    @Test
    void dropPendingBeforeAdmissionDropsWithoutHttp() throws Exception {
        Scenario s = prepare("race_drop_bot", "/hook");
        pauseAtDnsLookup();
        deleteOwnerWebhook(s.owner(), s.bot().id(), true);
        releaseDnsAndAwaitIdle();

        awaitState(s.bot().id(), s.updateId(), "DROPPED");
        assertThat(dropReason(s.bot().id(), s.updateId())).isEqualTo("webhook_deleted");
        assertThat(SyntheticWebhook.requests()).isEmpty();
    }

    @Test
    void rotateTokenBeforeAdmissionInvalidatesOldLeaseAndNewGenerationDelivers() throws Exception {
        Scenario s = prepare("race_rotate_bot", "/hook");
        pauseAtDnsLookup();
        mockMvc.perform(post("/api/v1/bots/me/" + s.bot().id() + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(s.owner()))
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk());
        assertThat(deliveryGeneration(s.bot().id())).isEqualTo(2L);
        releaseDnsAndAwaitIdle();

        assertThat(botUpdateState(s.bot().id(), s.updateId())).isEqualTo("READY");
        assertThat(SyntheticWebhook.requests()).isEmpty();

        worker.runOnce();
        awaitRequest(1);
        awaitState(s.bot().id(), s.updateId(), "ACKED");
        assertThat(updateAttempts(s.bot().id(), s.updateId())).isEqualTo(2);
    }

    @Test
    void revokeTokenBeforeAdmissionPausesWithoutHttpAndPreservesPending() throws Exception {
        Scenario s = prepare("race_revoke_bot", "/hook");
        pauseAtDnsLookup();
        mockMvc.perform(delete("/api/v1/bots/me/" + s.bot().id() + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(s.owner())))
                .andExpect(status().isOk());
        releaseDnsAndAwaitIdle();

        assertThat(botUpdateState(s.bot().id(), s.updateId())).isEqualTo("READY");
        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(worker.runOnce()).isZero();
        assertThat(botUpdateState(s.bot().id(), s.updateId())).isEqualTo("READY");
        assertThat(updateAttempts(s.bot().id(), s.updateId())).isEqualTo(1);
        assertThat(SyntheticWebhook.requests()).isEmpty();
    }

    @Test
    void ownerSuspensionBeforeAdmissionRetriesWithoutHttpThenRecovers() throws Exception {
        Scenario s = prepare("race_owner_bot", "/hook");
        pauseAtDnsLookup();
        jdbcTemplate.update("UPDATE users SET suspended_at = now() WHERE id = ?", s.owner().id());
        releaseDnsAndAwaitIdle();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(botUpdateState(s.bot().id(), s.updateId())).isEqualTo("READY");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT last_error_code FROM bot_dispatch_config WHERE bot_id = ?",
                    String.class, s.bot().id())).isEqualTo("BOT_UNAVAILABLE");
        });
        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(updateAttempts(s.bot().id(), s.updateId())).isEqualTo(1);

        jdbcTemplate.update(
                "UPDATE users SET suspended_at = NULL, suspended_reason = NULL WHERE id = ?",
                s.owner().id());
        markDueNow(s.bot().id(), s.updateId());
        worker.runOnce();
        awaitRequest(1);
        awaitState(s.bot().id(), s.updateId(), "ACKED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_error_code FROM bot_dispatch_config WHERE bot_id = ?",
                String.class, s.bot().id())).isNull();
    }

    @Test
    void botDeleteBeforeAdmissionSuppressesBytesAndRemovesQueue() throws Exception {
        Scenario s = prepare("race_delete_bot", "/hook");
        pauseAtDnsLookup();
        mockMvc.perform(delete("/api/v1/bots/me/" + s.bot().id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(s.owner())))
                .andExpect(status().isNoContent());
        releaseDnsAndAwaitIdle();

        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?",
                s.bot().id())).isZero();
        assertThat(countRows("SELECT count(*) FROM bot_dispatch_config WHERE bot_id = ?",
                s.bot().id())).isZero();
    }

    // --------------------------- admitted bytes, stale 2xx, generation races

    @Test
    void admittedBytesWithConfigChangeBefore2xxStaleAckCannotConsumeNewGenerationAndHeadRetained()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "race_2xx_bot", "Race 2xx Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID sourceOne = sendPingCommand(chat, alice, bot.username(), "first");
        UUID sourceTwo = sendPingCommand(chat, alice, bot.username(), "second");
        long updateOne = updateIdFor(bot.id(), sourceOne);
        long updateTwo = updateIdFor(bot.id(), sourceTwo);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hold"), SECRET_ONE);

        SyntheticWebhook.armHttpHold();
        worker.runOnce();
        assertThat(SyntheticWebhook.awaitHttpHold(10)).isTrue();
        SyntheticWebhook.CapturedWebhook oldAttempt = SyntheticWebhook.requests().getFirst();
        assertThat(oldAttempt.secretHeader()).isEqualTo(SECRET_ONE);
        assertThat(objectMapper.readTree(oldAttempt.bodyText()).get("update_id").asLong())
                .isEqualTo(updateOne);

        // Policy/config committed after admission but before the 2xx response.
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hold"), SECRET_TWO);
        assertThat(deliveryGeneration(bot.id())).isEqualTo(2L);
        assertThat(botUpdateState(bot.id(), updateOne)).isEqualTo("READY");
        assertThat(botUpdateState(bot.id(), updateTwo)).isEqualTo("READY");

        SyntheticWebhook.releaseHttpHold();
        awaitIdle();
        // The old in-flight 2xx ACK predicate is 0: it cannot consume the new generation.
        assertThat(botUpdateState(bot.id(), updateOne)).isEqualTo("READY");
        assertThat(botUpdateState(bot.id(), updateTwo)).isEqualTo("READY");
        assertThat(updateAttempts(bot.id(), updateOne)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM bot_dispatch_config WHERE bot_id = ?",
                java.time.OffsetDateTime.class, bot.id())).isNull();
        assertThat(SyntheticWebhook.requests()).hasSize(1);

        // New generation delivers the retained head, then the next ordered update;
        // the same (bot, update) identity is re-sent for receiver dedup.
        worker.runOnce();
        awaitRequest(2);
        awaitState(bot.id(), updateOne, "ACKED");
        SyntheticWebhook.CapturedWebhook retriedHead = SyntheticWebhook.requests().get(1);
        assertThat(retriedHead.secretHeader()).isEqualTo(SECRET_TWO);
        assertThat(objectMapper.readTree(retriedHead.bodyText()).get("update_id").asLong())
                .isEqualTo(updateOne);
        assertThat(retriedHead.bodyText()).isEqualTo(oldAttempt.bodyText());

        worker.runOnce();
        SyntheticWebhook.CapturedWebhook second = awaitRequest(3);
        awaitState(bot.id(), updateTwo, "ACKED");
        assertThat(second.secretHeader()).isEqualTo(SECRET_TWO);
        assertThat(objectMapper.readTree(second.bodyText()).get("update_id").asLong())
                .isEqualTo(updateTwo);
        assertThat(SyntheticWebhook.requests()).hasSize(3);
    }

    @Test
    void admittedBytesWithE2eeCommittedAfterAdmissionAreNotRetractedAndAckCompletes()
            throws Exception {
        Scenario s = prepare("race_after_admit_bot", "/hold");
        SyntheticWebhook.armHttpHold();
        worker.runOnce();
        assertThat(SyntheticWebhook.awaitHttpHold(10)).isTrue();
        SyntheticWebhook.CapturedWebhook admitted = SyntheticWebhook.requests().getFirst();
        JsonNode payload = objectMapper.readTree(admitted.bodyText());
        assertThat(payload.get("update_id").asLong()).isEqualTo(s.updateId());

        // Privacy/source change after admission cannot retract bytes already received.
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", s.chat());
        SyntheticWebhook.releaseHttpHold();
        awaitIdle();

        awaitState(s.bot().id(), s.updateId(), "ACKED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM bot_dispatch_config WHERE bot_id = ?",
                java.time.OffsetDateTime.class, s.bot().id())).isNotNull();
        assertThat(SyntheticWebhook.requests()).hasSize(1);
    }

    @Test
    void realPostgresParentLockBlocksMaterializationUntilReleased() throws Exception {
        Scenario s = prepare("race_lock_bot", "/hook");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger blockerPid = new AtomicInteger();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> blocker = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(tx -> {
                        jdbcTemplate.queryForObject(
                                "SELECT id FROM users WHERE id = ? FOR UPDATE",
                                UUID.class, s.alice().id());
                        blockerPid.set(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid()", Integer.class));
                        locked.countDown();
                        awaitLatch(release);
                        return null;
                    }));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                worker.runOnce();
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(jdbcTemplate.queryForObject("""
                                SELECT count(*) FROM pg_stat_activity
                                WHERE datname = current_database()
                                  AND ? = ANY(pg_blocking_pids(pid))
                                  AND query ILIKE '%users%'
                                """, Integer.class, blockerPid.get())).isGreaterThanOrEqualTo(1));
                assertThat(SyntheticWebhook.requests()).isEmpty();
                release.countDown();
                blocker.get(20, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        SyntheticWebhook.CapturedWebhook request = awaitRequest(1);
        awaitState(s.bot().id(), s.updateId(), "ACKED");
        assertThat(request.secretHeader()).isEqualTo(SECRET_ONE);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test PostgreSQL blocker timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
