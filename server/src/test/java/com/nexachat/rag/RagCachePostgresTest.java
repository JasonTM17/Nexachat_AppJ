package com.nexachat.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskProvenance;
import com.nexachat.rag.model.AskReason;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.RagMessageIndex;
/**
 * Real-PostgreSQL evidence for the negative answer cache row and the cache-hit
 * fast-path validation queries (light context check, combined response-scope
 * lock). Uses an isolated migrated database; no production state is touched.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class RagCachePostgresTest {

    private PostgresTestDatabase database;
    private javax.sql.DataSource dataSource;
    private JdbcTemplate jdbc;
    private RagQuestionCache cache;
    private final java.util.concurrent.atomic.AtomicInteger phoneCounter = new java.util.concurrent.atomic.AtomicInteger();

    @BeforeAll
    public void setUpDatabase() {
        database = PostgresTestDatabase.create("rag-cache");
        dataSource = database.dataSource();
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(dataSource);
        cache = new RagQuestionCache(
                jdbc,
                new ObjectMapper(),
                mock(RagMessageIndex.class),
                Clock.systemUTC(),
                new RagProperties());
    }

    @AfterAll
    public void tearDownDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    public void negativeRowUsesShortTtlAndReplaysOnlyForMatchingContextConsentAndLanguage() {
        UUID userId = createUser("Negative caller");
        grantConsent(userId, 3);
        UUID conversationId = createConversation(userId, "neg-context");
        addMember(conversationId, userId);
        addMessage(conversationId, userId, "The budget was approved.");
        RagQuestionCache.ContextSnapshot snapshot = cache.contextSnapshot(conversationId);
        SummaryConsentRepository.ConsentSnapshot consent =
                new SummaryConsentRepository.ConsentSnapshot(true, 3);
        RagQuestionCache.CachedAsk negative = negativeAsk(
                snapshot, SummaryLanguage.EN, AskReason.NO_EVIDENCE, 3, true);

        assertThat(cache.saveIfConsentSnapshotMatches(
                userId, consent, conversationId, "lexical", "negative-hash",
                new float[]{1f, 0f}, negative)).isTrue();

        RagQuestionCache.CachedAsk loaded = cache.findExact(
                conversationId, "lexical", "negative-hash", userId).orElseThrow();
        assertThat(loaded.mode()).isEqualTo("NOT_FOUND");
        assertThat(loaded.answer()).isNull();
        assertThat(loaded.citations()).isEmpty();
        assertThat(loaded.citedIds()).isEmpty();
        assertThat(loaded.expectedContentVersion()).isEqualTo(snapshot.revision());
        assertThat(loaded.provenance().llmAttempted()).isTrue();
        assertThat(loaded.negative()).isEqualTo(
                new RagQuestionCache.CachedNegative(AskReason.NO_EVIDENCE, false, 3));
        assertThat(loaded.questionSkeleton()).isNull();

        Boolean shortTtl = jdbc.queryForObject("""
                SELECT expires_at > now() + interval '9 minutes'
                   AND expires_at < now() + interval '11 minutes'
                FROM rag_ask_cache WHERE conversation_id = ? AND question_hash = 'negative-hash'
                """, Boolean.class, conversationId);
        assertThat(shortTtl).isTrue();

        // Consent epoch is part of the negative payload contract.
        RagQuestionCache.CachedAsk staleConsent = negativeAsk(
                snapshot, SummaryLanguage.EN, AskReason.NO_EVIDENCE, 2, true);
        assertThat(cache.saveIfConsentSnapshotMatches(
                userId, consent, conversationId, "lexical", "stale-consent",
                new float[]{1f, 0f}, staleConsent)).isFalse();

        // A source append advances ai_context_seq, so both exact lookup and the light
        // context check reject the previous snapshot and negative row.
        addMessage(conversationId, userId, "A new message changes the context.");
        assertThat(cache.findExact(conversationId, "lexical", "negative-hash", userId)).isEmpty();
        assertThat(cache.contextUnchanged(conversationId, snapshot)).isFalse();
        assertThat(cache.lockResponseScope(
                conversationId, userId, snapshot, Instant.EPOCH)).isFalse();

        // Explicit invalidation (recall/edit listeners and opt-out purge) removes the row.
        cache.deleteAllForConversation(conversationId);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM rag_ask_cache WHERE conversation_id = ?",
                Integer.class, conversationId)).isZero();
    }

    @Test
    public void negativeExpiryIsCappedByTheUncitedSourceExpiry() {
        UUID userId = createUser("Expiry caller");
        grantConsent(userId, 1);
        UUID conversationId = createConversation(userId, "neg-expiry");
        addMember(conversationId, userId);
        addMessage(conversationId, userId, "This message expires soon.");
        jdbc.update("UPDATE messages SET expires_at = now() + interval '4 minutes' WHERE conversation_id = ?",
                conversationId);
        RagQuestionCache.ContextSnapshot snapshot = cache.contextSnapshot(conversationId);
        assertThat(snapshot.expiresAt()).isNotNull();
        SummaryConsentRepository.ConsentSnapshot consent =
                new SummaryConsentRepository.ConsentSnapshot(true, 1);
        RagQuestionCache.CachedAsk negative = negativeAsk(
                snapshot, SummaryLanguage.EN, AskReason.LOW_SCORE, 1, false);

        assertThat(cache.saveIfConsentSnapshotMatches(
                userId, consent, conversationId, "lexical", "expiring-negative",
                new float[]{1f, 0f}, negative)).isTrue();

        Instant stored = jdbc.queryForObject(
                "SELECT expires_at FROM rag_ask_cache WHERE conversation_id = ? AND question_hash = 'expiring-negative'",
                OffsetDateTime.class, conversationId).toInstant();
        assertThat(stored).isEqualTo(snapshot.expiresAt());
    }

    @Test
    public void contextChecksHonorOptOutAndE2eeRevisionBumps() {
        UUID userId = createUser("Revision caller");
        UUID peerId = createUser("Revision peer");
        UUID conversationId = createConversation(userId, "revision");
        addMember(conversationId, userId);
        addMember(conversationId, peerId);
        addMessage(conversationId, peerId, "Peer message.");
        RagQuestionCache.ContextSnapshot snapshot = cache.contextSnapshot(conversationId);
        assertThat(cache.contextUnchanged(conversationId, snapshot)).isTrue();
        assertThat(cache.lockContextForResponse(conversationId, snapshot)).isTrue();

        jdbc.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                conversationId, peerId);
        assertThat(cache.contextUnchanged(conversationId, snapshot)).isFalse();
        assertThat(cache.contextSnapshot(conversationId).epoch()).isGreaterThan(snapshot.epoch());

        RagQuestionCache.ContextSnapshot afterOptOut = cache.contextSnapshot(conversationId);
        jdbc.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", conversationId);
        assertThat(cache.contextUnchanged(conversationId, afterOptOut)).isFalse();
        assertThat(cache.contextSnapshot(conversationId).epoch()).isGreaterThan(afterOptOut.epoch());
    }

    @Test
    public void lockResponseScopeValidatesAdmissionAndHoldsAMembershipShareLock() throws Exception {
        UUID userId = createUser("Scope caller");
        UUID outsiderId = createUser("Scope outsider");
        UUID conversationId = createConversation(userId, "scope");
        Instant admittedFrom = Instant.parse("2026-12-01T00:00:00Z");
        jdbc.update("INSERT INTO conversation_members (conversation_id, user_id, joined_at) VALUES (?, ?, ?)",
                conversationId, userId, OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        addMessage(conversationId, userId, "Scope message.");
        RagQuestionCache.ContextSnapshot snapshot = cache.contextSnapshot(conversationId);

        assertThat(cache.lockResponseScope(conversationId, userId, snapshot, admittedFrom)).isTrue();
        assertThat(cache.lockResponseScope(conversationId, userId, snapshot,
                admittedFrom.plusSeconds(1))).isFalse();
        assertThat(cache.lockResponseScope(conversationId, outsiderId, snapshot, admittedFrom)).isFalse();
        assertThat(cache.lockResponseScope(conversationId, userId,
                new RagQuestionCache.ContextSnapshot(snapshot.revision() + 1, snapshot.expiresAt(), snapshot.epoch()),
                admittedFrom)).isFalse();
        assertThat(cache.lockResponseScope(conversationId, userId,
                new RagQuestionCache.ContextSnapshot(snapshot.revision(), Instant.now().minusSeconds(5), snapshot.epoch()),
                admittedFrom)).isFalse();

        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> holder = executor.submit(() -> tx.execute(status -> {
                boolean valid = cache.lockResponseScope(conversationId, userId, snapshot, admittedFrom);
                locked.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("lock holder was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return valid;
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement timeout = connection.prepareStatement("SET LOCAL lock_timeout = '400ms'");
                     PreparedStatement update = connection.prepareStatement(
                             "UPDATE conversation_members SET joined_at = joined_at "
                                     + "WHERE conversation_id = ? AND user_id = ?")) {
                    timeout.execute();
                    update.setObject(1, conversationId);
                    update.setObject(2, userId);
                    assertThatThrownBy(update::executeUpdate)
                            .isInstanceOf(SQLException.class)
                            .hasMessageContaining("lock timeout");
                } finally {
                    connection.rollback();
                }
            } finally {
                release.countDown();
            }
            assertThat(holder.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private RagQuestionCache.CachedAsk negativeAsk(
            RagQuestionCache.ContextSnapshot snapshot,
            SummaryLanguage language,
            AskReason reason,
            long consentEpoch,
            boolean llmAttempted) {
        return new RagQuestionCache.CachedAsk(
                null, List.of(), AskMode.NOT_FOUND.name(), List.of(), null, language,
                snapshot.revision(), snapshot.expiresAt(),
                AskProvenance.attemptOnly(llmAttempted), false, null,
                new RagQuestionCache.CachedNegative(reason, false, consentEpoch), null);
    }

    private UUID createUser(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                id, "+849" + String.format("%08d", 10_000_000 + phoneCounter.incrementAndGet()), name);
        return id;
    }

    private void grantConsent(UUID userId, long epoch) {
        jdbc.update("UPDATE users SET ai_summary_consent = TRUE, ai_summary_consent_epoch = ? WHERE id = ?",
                epoch, userId);
    }

    private UUID createConversation(UUID creator, String key) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO conversations (id, type, direct_key, created_by)
                VALUES (?, 'DIRECT', ?, ?)
                """, id, key + "-" + id, creator);
        return id;
    }

    private void addMember(UUID conversationId, UUID userId) {
        jdbc.update("INSERT INTO conversation_members (conversation_id, user_id, joined_at) VALUES (?, ?, now() - interval '1 day')",
                conversationId, userId);
    }

    private void addMessage(UUID conversationId, UUID userId, String content) {
        jdbc.update("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, gen_random_uuid(), 'TEXT', ?)
                """, conversationId, userId, content);
    }
}
