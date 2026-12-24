package com.nexachat.translate;

import com.nexachat.conversation.service.ConversationService;
import com.nexachat.conversation.dto.OpenDirectRequest;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.translate.dto.GlossaryTermDto;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import com.nexachat.translate.config.TranslateProperties;
import com.nexachat.translate.repository.TranslationCacheRepository;
import com.nexachat.translate.repository.TranslationGlossaryRepository;
import com.nexachat.translate.service.TranslateRateLimiter;
import com.nexachat.translate.service.TranslateService;
import com.nexachat.translate.support.GlossaryHasher;
/**
 * Runtime proof of the translate transaction boundaries that
 * {@link TranslateServiceTxContractTest} only asserts by reflection (that
 * reflection check stays as the smoke test). A forced SQL exception
 * mid-flow — a BEFORE trigger that RAISEs, the injection style
 * {@code StorageOutsideTransactionIT} uses — must roll the whole Spring
 * transaction back on a real PostgreSQL, leaving no partial state:
 *
 * <ul>
 *   <li>{@code TranslateService.replaceGlossary}: the DELETE plus any inserts
 *       that already ran before the poisoned insert vanish; the previous
 *       glossary survives untouched.</li>
 *   <li>{@code TranslationCacheRepository.save}: the upsert and the cap trim
 *       stand or fall together in the cache write's own transaction — the
 *       atomicity the non-transactional translate flow depends on.</li>
 *   <li>{@code TranslateRateLimiter.tryConsume}: a crash inside the
 *       minute-token refund cannot leave the consumed token behind — the
 *       refund really runs in the same transaction as the consume.</li>
 * </ul>
 *
 * <p>Runs on a disposable PostgreSQL container, so it needs no
 * {@code IT_DB_URL} and never touches a developer or CI service database.</p>
 */
@Testcontainers
@SpringBootTest
@ActiveProfiles("it")
public class TranslateTxRollbackIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("nexachat_translate_tx_it")
                    .withUsername("nexachat")
                    .withPassword("nexachat");

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ConversationService conversationService;
    @Autowired
    private MessageService messageService;
    @Autowired
    private TranslateService translateService;
    @Autowired
    private TranslationCacheRepository cacheRepository;
    @Autowired
    private TranslationGlossaryRepository glossaryRepository;
    @Autowired
    private TranslateRateLimiter rateLimiter;
    @Autowired
    private TranslateProperties translateProperties;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private User owner;
    private UUID conversationId;
    private UUID messageId;

    @BeforeEach
    public void createFixture() {
        owner = userRepository.save(User.create(
                ItPhoneRanges.nextPhone(TranslateTxRollbackIT.class), "x".repeat(60),
                "Translate tx rollback owner"));
        User peer = userRepository.save(User.create(
                ItPhoneRanges.nextPhone(TranslateTxRollbackIT.class), "x".repeat(60),
                "Translate tx rollback peer"));
        conversationId = conversationService
                .openDirect(owner.getId(), new OpenDirectRequest(null, peer.getId()))
                .body().id();
        messageId = messageService.send(owner.getId(), conversationId,
                        new SendMessageRequest(UUID.randomUUID(), "TEXT",
                                "tx rollback fixture message", null, List.of()))
                .message().id();
    }

    @AfterEach
    public void removeFixture() {
        // Failure injection is schema state on the shared container database:
        // always uninstall it, then drop the suite's rows in FK order (the
        // translate tables cascade from users / conversations / messages).
        dropInjection("ttx_glossary_reject", "translation_glossary_terms",
                "ttx_glossary_reject_fn");
        dropInjection("ttx_trim_reject", "message_translations", "ttx_trim_reject_fn");
        dropInjection("ttx_refund_reject", "translate_request_limits",
                "ttx_refund_reject_fn");
        ItPhoneRanges.clean(jdbcTemplate, TranslateTxRollbackIT.class);
    }

    @Test
    public void glossaryReplaceFailureMidFlowLeavesThePreviousGlossaryUntouched() {
        translateService.replaceGlossary(owner.getId(), conversationId, List.of(
                new GlossaryTermDto("keep-alpha", "Keep Alpha"),
                new GlossaryTermDto("keep-beta", null)));
        jdbcTemplate.execute("""
                CREATE FUNCTION ttx_glossary_reject_fn() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'ttx glossary insert rejected';
                END $$;
                """);
        // The poisoned term passes every service-side check, so the failure
        // lands mid-flow: after the DELETE and the first INSERT have already
        // run inside the still-open transaction.
        jdbcTemplate.execute("""
                CREATE TRIGGER ttx_glossary_reject BEFORE INSERT ON translation_glossary_terms
                FOR EACH ROW WHEN (NEW.term = 'ttx-poison-term')
                EXECUTE FUNCTION ttx_glossary_reject_fn();
                """);

        Throwable failure = catchThrowable(() -> translateService.replaceGlossary(
                owner.getId(), conversationId, List.of(
                        new GlossaryTermDto("fresh-first", "Fresh"),
                        new GlossaryTermDto("ttx-poison-term", null),
                        new GlossaryTermDto("fresh-third", null))));

        assertThat(failure).as("the poisoned insert must surface as a SQL failure")
                .hasStackTraceContaining("ttx glossary insert rejected");
        assertThat(glossaryRepository.findTerms(conversationId, owner.getId()))
                .as("the DELETE and the insert that already ran before the failure rolled back")
                .extracting(TranslationGlossaryRepository.GlossaryTerm::term)
                .containsExactlyInAnyOrder("keep-alpha", "keep-beta");
    }

    @Test
    public void cacheSaveFailureMidFlowDropsTheUpsertAndKeepsThePriorRevisionRow() {
        // One cached row at an older revision: saving a newer revision must
        // try to trim it away — the failure lands on that second statement.
        long oldVersion = currentVersion();
        long nextVersion = oldVersion + 1;
        cacheRepository.save(messageId, oldVersion, "en", GlossaryHasher.EMPTY_HASH,
                new TranslationCacheRepository.CacheEntry("hello", "vi",
                        "it-rollback-model", "local"),
                Instant.now().plusSeconds(3600), 8);
        // Leave the old row in place to exercise the cache's own trim.
        jdbcTemplate.update("UPDATE messages SET change_version = ? WHERE id = ?", nextVersion, messageId);
        jdbcTemplate.execute("""
                CREATE FUNCTION ttx_trim_reject_fn() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'ttx cache trim rejected';
                END $$;
                """);
        jdbcTemplate.execute(("""
                CREATE TRIGGER ttx_trim_reject BEFORE DELETE ON message_translations
                FOR EACH ROW WHEN (OLD.message_id = '%s')
                EXECUTE FUNCTION ttx_trim_reject_fn();
                """).formatted(messageId));

        Throwable failure = catchThrowable(() -> cacheRepository.save(messageId, nextVersion, "fr",
                GlossaryHasher.EMPTY_HASH,
                new TranslationCacheRepository.CacheEntry("salut", "en",
                        "it-rollback-model", "local"),
                Instant.now().plusSeconds(3600), 8));

        assertThat(failure).as("the cap trim must surface as a SQL failure")
                .hasStackTraceContaining("ttx cache trim rejected");
        assertThat(cachedRows(nextVersion, "fr"))
                .as("the upsert that ran before the failing trim rolled back").isZero();
        assertThat(cachedRows(oldVersion, "en"))
                .as("the old-revision row the trim tried to delete survived the rollback")
                .isEqualTo(1);
    }

    @Test
    public void lateTranslationOfEditedMessageCannotEvictTheCurrentRevision() {
        long oldVersion = currentVersion();
        messageService.edit(owner.getId(), conversationId, messageId, "updated translation source");
        long newVersion = currentVersion();
        assertThat(newVersion).isGreaterThan(oldVersion);

        assertThat(saveTranslation(newVersion, "new translation")).isTrue();
        assertThat(saveTranslation(oldVersion, "late translation")).isFalse();

        assertThat(cachedRows(oldVersion, "en")).isZero();
        assertThat(cacheRepository.find(messageId, newVersion, "en", GlossaryHasher.EMPTY_HASH))
                .map(TranslationCacheRepository.CacheEntry::translatedText).contains("new translation");
    }

    @Test
    public void lateTranslationOfRecalledMessageCannotRecreateItsCache() {
        long oldVersion = currentVersion();
        assertThat(saveTranslation(oldVersion, "original translation")).isTrue();
        messageService.delete(owner.getId(), conversationId, messageId);

        assertThat(saveTranslation(oldVersion, "late translation")).isFalse();

        assertThat(cachedRows(oldVersion, "en")).isZero();
    }

    @Test
    public void blockedSaveRechecksTheMessageRevisionAfterTheEditCommits() throws Exception {
        long oldVersion = currentVersion();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<Boolean> lateSave = new TransactionTemplate(transactionManager).execute(status -> {
                messageService.edit(owner.getId(), conversationId, messageId, "updated while save is in flight");
                int writerPid = jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class);
                Future<Boolean> future = executor.submit(() -> saveTranslation(oldVersion, "late translation"));
                // The IT pool has two connections. Read lock state on the writer's connection.
                await().pollInSameThread().atMost(Duration.ofSeconds(5)).until(() -> {
                    jdbcTemplate.execute("SELECT pg_stat_clear_snapshot()");
                    return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                            SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                                           WHERE ? = ANY(pg_blocking_pids(pid)))
                            """, Boolean.class, writerPid));
                });
                return future;
            });
            assertThat(lateSave.get(5, TimeUnit.SECONDS)).isFalse();
        }
        assertThat(cachedRows(oldVersion, "en")).isZero();
    }

    private long currentVersion() {
        return jdbcTemplate.queryForObject("SELECT change_version FROM messages WHERE id = ?", Long.class, messageId);
    }

    private boolean saveTranslation(long version, String text) {
        return cacheRepository.save(messageId, version, "en", GlossaryHasher.EMPTY_HASH,
                new TranslationCacheRepository.CacheEntry(text, "vi", "it-model", "local"),
                Instant.now().plusSeconds(3600), 8);
    }

    @Test
    public void refundFailureMidFlowConsumesNoToken() {
        // Day windows at their cap: the next consume is refused after the
        // minute window already took its token, so the limiter refunds — and
        // a crash inside that refund must not leave the consumed token behind.
        // Yesterday/tomorrow rows keep the seeded cap valid even if the UTC
        // day rolls between seeding and the call.
        UUID userId = owner.getId();
        int cap = translateProperties.getRateLimitPerDay();
        LocalDate today = LocalDate.ofInstant(Instant.now(), ZoneOffset.UTC);
        for (LocalDate day : List.of(today.minusDays(1), today, today.plusDays(1))) {
            jdbcTemplate.update("""
                    INSERT INTO translate_request_limits
                        (user_id, window_type, window_start, request_count)
                    VALUES (?, 'DAY', ?, ?)
                    """, userId, OffsetDateTime.ofInstant(
                    day.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC), cap);
        }
        jdbcTemplate.execute("""
                CREATE FUNCTION ttx_refund_reject_fn() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'ttx refund delete rejected';
                END $$;
                """);
        jdbcTemplate.execute("""
                CREATE TRIGGER ttx_refund_reject BEFORE DELETE ON translate_request_limits
                FOR EACH ROW WHEN (OLD.window_type = 'MINUTE')
                EXECUTE FUNCTION ttx_refund_reject_fn();
                """);

        Throwable failure = catchThrowable(() -> rateLimiter.tryConsume(userId, 1));

        assertThat(failure).as("the refund must surface as a SQL failure")
                .hasStackTraceContaining("ttx refund delete rejected");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM translate_request_limits
                WHERE user_id = ? AND window_type = 'MINUTE'
                """, Integer.class, userId))
                .as("the minute token consumed before the refund crash rolled back")
                .isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM translate_request_limits
                WHERE user_id = ? AND window_type = 'DAY' AND request_count = ?
                """, Integer.class, userId, cap))
                .as("the seeded day windows are untouched")
                .isEqualTo(3);
    }

    private int cachedRows(long changeVersion, String targetLang) {
        return jdbcTemplate.queryForObject("""
                SELECT count(*) FROM message_translations
                WHERE message_id = ? AND change_version = ? AND target_lang = ?
                """, Integer.class, messageId, changeVersion, targetLang);
    }

    private void dropInjection(String trigger, String table, String function) {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS " + trigger + " ON " + table);
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS " + function + "()");
    }

    @Test
    public void consentEpochAndOptOutAtomicallyGateTranslationCacheSave() {
        long version = currentVersion();
        UUID viewerId = owner.getId();
        jdbcTemplate.update("UPDATE users SET ai_summary_consent = TRUE, ai_summary_consent_epoch = 3 WHERE id = ?",
                viewerId);
        TranslationCacheRepository.CacheEntry entry = new TranslationCacheRepository.CacheEntry(
                "hello", "vi", "it-model", "local");

        // Stale epoch (2 vs 3) must NOT persist.
        assertThat(cacheRepository.save(messageId, version, "en", "hash-stale",
                entry, Instant.now().plusSeconds(3600), 8, viewerId, 2L)).isFalse();

        // Matching consented epoch persists cleanly.
        assertThat(cacheRepository.save(messageId, version, "en", "hash-ok",
                entry, Instant.now().plusSeconds(3600), 8, viewerId, 3L)).isTrue();

        // Revoked consent blocks cache commit even when caller held an old snapshot.
        jdbcTemplate.update("UPDATE users SET ai_summary_consent = FALSE WHERE id = ?", viewerId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-revoked",
                entry, Instant.now().plusSeconds(3600), 8, viewerId, 3L)).isFalse();
        assertThat(cachedRows(version, "fr")).isZero();
    }

    @Test
    void cacheLookupSeparatesRevisionTargetAndGlossaryHashAndReusesOnlyUnexpiredRows() {
        long version = currentVersion();
        TranslationCacheRepository.CacheEntry english = new TranslationCacheRepository.CacheEntry(
                "hello", "vi", "it-model", "local");
        TranslationCacheRepository.CacheEntry french = new TranslationCacheRepository.CacheEntry(
                "bonjour", "vi", "it-model", "local");
        Instant future = Instant.now().plusSeconds(3600);
        assertThat(cacheRepository.save(messageId, version, "en", "scope-a", english, future, 8)).isTrue();
        assertThat(cacheRepository.save(messageId, version, "fr", "scope-a", french, future, 8)).isTrue();
        assertThat(cacheRepository.save(messageId, version, "en", "scope-b", english, future, 8)).isTrue();

        assertThat(cacheRepository.find(messageId, version, "en", "scope-a"))
                .map(TranslationCacheRepository.CacheEntry::translatedText).contains("hello");
        assertThat(cacheRepository.find(messageId, version, "fr", "scope-a"))
                .map(TranslationCacheRepository.CacheEntry::translatedText).contains("bonjour");
        assertThat(cacheRepository.find(messageId, version, "en", "scope-b"))
                .map(TranslationCacheRepository.CacheEntry::translatedText).contains("hello");
        assertThat(cacheRepository.find(messageId, version, "en", "scope-c")).isEmpty();
        assertThat(cacheRepository.find(messageId, version, "de", "scope-a")).isEmpty();
        assertThat(cacheRepository.find(messageId, version + 1, "en", "scope-a")).isEmpty();

        // At or before the expiry instant (expires_at > now() is strict) the row is not reused.
        jdbcTemplate.update("""
                UPDATE message_translations SET expires_at = now()
                WHERE message_id = ? AND change_version = ? AND target_lang = ? AND glossary_hash = ?
                """, messageId, version, "en", "scope-a");
        assertThat(cacheRepository.find(messageId, version, "en", "scope-a")).isEmpty();

        // Reusing the expired key with a fresh TTL succeeds and replaces only that row.
        assertThat(cacheRepository.save(messageId, version, "en", "scope-a", english, future, 8)).isTrue();
        assertThat(cacheRepository.find(messageId, version, "en", "scope-a")).isPresent();
        assertThat(cacheRepository.find(messageId, version, "fr", "scope-a")).isPresent();
    }

    @Test
    void cacheSaveIsAtomicallyGatedOnMembershipAdmissionOptOutE2eeAndSourceState() {
        long version = currentVersion();
        UUID viewerId = owner.getId();
        jdbcTemplate.update("UPDATE users SET ai_summary_consent = TRUE, ai_summary_consent_epoch = 4 WHERE id = ?",
                viewerId);
        TranslationCacheRepository.CacheEntry entry = new TranslationCacheRepository.CacheEntry(
                "hello", "vi", "it-model", "local");
        Instant future = Instant.now().plusSeconds(3600);
        assertThat(cacheRepository.save(messageId, version, "en", "hash-ok",
                entry, future, 8, viewerId, 4L)).isTrue();

        java.sql.Timestamp joinedAt = jdbcTemplate.queryForObject(
                "SELECT joined_at FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                java.sql.Timestamp.class, conversationId, viewerId);
        // Admission moved past the message: not cacheable for this viewer.
        jdbcTemplate.update("UPDATE conversation_members SET joined_at = ? WHERE conversation_id = ? AND user_id = ?",
                java.sql.Timestamp.from(Instant.now().plusSeconds(3600)), conversationId, viewerId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-admission",
                entry, future, 8, viewerId, 4L)).isFalse();
        jdbcTemplate.update("UPDATE conversation_members SET joined_at = ? WHERE conversation_id = ? AND user_id = ?",
                joinedAt, conversationId, viewerId);

        // Removed membership blocks the cache write.
        jdbcTemplate.update("DELETE FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                conversationId, viewerId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-nonmember",
                entry, future, 8, viewerId, 4L)).isFalse();
        jdbcTemplate.update("INSERT INTO conversation_members (conversation_id, user_id, joined_at) VALUES (?, ?, ?)",
                conversationId, viewerId, joinedAt);

        // Sender opt-out blocks the cache write.
        jdbcTemplate.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                conversationId, viewerId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-optout",
                entry, future, 8, viewerId, 4L)).isFalse();
        jdbcTemplate.update("DELETE FROM conversation_ai_opt_outs WHERE conversation_id = ? AND user_id = ?",
                conversationId, viewerId);

        // E2EE conversation blocks the cache write.
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", conversationId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-e2ee",
                entry, future, 8, viewerId, 4L)).isFalse();
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = FALSE WHERE id = ?", conversationId);

        // Deleted source blocks the cache write.
        jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", messageId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-deleted",
                entry, future, 8, viewerId, 4L)).isFalse();
        jdbcTemplate.update("UPDATE messages SET deleted_at = NULL WHERE id = ?", messageId);

        // Expired disappearing source blocks the cache write.
        jdbcTemplate.update("UPDATE messages SET expires_at = now() - interval '1 second' WHERE id = ?", messageId);
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-expired",
                entry, future, 8, viewerId, 4L)).isFalse();
        jdbcTemplate.update("UPDATE messages SET expires_at = NULL WHERE id = ?", messageId);

        // Restored state can write again.
        assertThat(cacheRepository.save(messageId, version, "fr", "hash-restored",
                entry, future, 8, viewerId, 4L)).isTrue();
    }
}
