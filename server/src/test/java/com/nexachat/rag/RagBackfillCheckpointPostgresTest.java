package com.nexachat.rag;

import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.repository.JdbcRagMessageIndex;
import com.nexachat.rag.support.LocalLexicalEmbedding;
/**
 * Real-PostgreSQL evidence for the V86 backfill checkpoint table, state
 * round-trip, and bounded created/edited queries on the real schema.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RagBackfillCheckpointPostgresTest {

    private static final String MODEL = LocalLexicalEmbedding.ID;

    private PostgresTestDatabase database;
    private JdbcTemplate jdbc;
    private JdbcRagMessageIndex index;
    private UUID conversationId;
    private UUID senderId;
    private UUID oldMessageId;
    private UUID newMessageId;
    private UUID editedMessageId;

    @BeforeAll
    void setUpDatabase() {
        database = PostgresTestDatabase.create("rag-backfill-checkpoint");
        Flyway.configure()
                .dataSource(database.dataSource())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(database.dataSource());
        index = new JdbcRagMessageIndex(jdbc);

        senderId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name)"
                        + " VALUES (?, ?, 'x', 'Backfill Fixture')",
                senderId, "+8491" + String.format("%07d", (int) (Math.random() * 10_000_000)));
        jdbc.update("INSERT INTO conversations (id, type, direct_key, created_by)"
                        + " VALUES (?, 'DIRECT', ?, ?)",
                conversationId, "backfill-" + conversationId, senderId);
        jdbc.update("INSERT INTO conversation_members (conversation_id, user_id) VALUES (?, ?)",
                conversationId, senderId);

        Instant base = Instant.parse("2026-12-22T10:00:00Z");
        oldMessageId = insertMessage(base.minusSeconds(86_400), null, "Old message");
        newMessageId = insertMessage(base.plusSeconds(10), null, "New message");
        editedMessageId = insertMessage(base.minusSeconds(80_000), base.plusSeconds(20), "Edited old message");
    }

    @AfterAll
    void tearDownDatabase() {
        if (database != null) {
            database.close();
        }
    }

    private UUID insertMessage(Instant createdAt, Instant editedAt, String content) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id,
                                      type, content, created_at, edited_at)
                VALUES (?, ?, ?, ?, 'TEXT', ?, ?, ?)
                """,
                id, conversationId, senderId, UUID.randomUUID(), content,
                OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                editedAt == null ? null : OffsetDateTime.ofInstant(editedAt, ZoneOffset.UTC));
        return id;
    }

    @Test
    void migrationCreatesCheckpointTableAndEditedIndex() {
        assertThat(jdbc.queryForObject(
                "SELECT to_regclass('public.rag_backfill_state') IS NOT NULL", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT to_regclass('public.idx_messages_edited_at_id') IS NOT NULL", Boolean.class)).isTrue();
    }

    @Test
    void checkpointRoundTripsActiveAndCompletedStates() {
        assertThat(index.loadBackfillState(MODEL)).isEqualTo(RagBackfillState.empty());

        Instant started = Instant.parse("2026-12-22T10:00:00.123456Z");
        Instant cursorAt = Instant.parse("2026-12-22T09:58:00.654321Z");
        UUID cursorId = UUID.randomUUID();
        RagBackfillState active = new RagBackfillState(
                RagBackfillState.Pass.SWEEP, started, null, cursorAt, cursorId,
                null, null, null);
        index.saveBackfillState(MODEL, active);
        assertThat(index.loadBackfillState(MODEL)).isEqualTo(active);

        RagBackfillState completed = new RagBackfillState(
                null, null, null, null, null,
                started, cursorAt, started);
        index.saveBackfillState(MODEL, completed);
        assertThat(index.loadBackfillState(MODEL)).isEqualTo(completed);
    }

    @Test
    void boundedQueriesReturnOnlyNewerOrEditedUnindexedMessages() {
        Instant base = Instant.parse("2026-12-22T10:00:00Z");

        List<UUID> created = index.findUnindexedSince(MODEL, base, null, null, 10)
                .stream().map(RagMessage::id).toList();
        assertThat(created).containsExactly(newMessageId);

        Instant newCreatedAt = Instant.parse("2026-12-22T10:00:10Z");
        assertThat(index.findUnindexedSince(MODEL, base, newCreatedAt, newMessageId, 10)).isEmpty();

        List<UUID> older = index.findUnindexedSince(
                        MODEL, base.minusSeconds(90_000), newCreatedAt, newMessageId, 10)
                .stream().map(RagMessage::id).toList();
        assertThat(older).containsExactlyInAnyOrder(oldMessageId, editedMessageId);

        List<UUID> edited = index.findUnindexedEditedSince(MODEL, base, null, null, 10)
                .stream().map(RagMessage::id).toList();
        assertThat(edited).containsExactly(editedMessageId);
        assertThat(index.findUnindexedEditedSince(MODEL, base.plusSeconds(30), null, null, 10)).isEmpty();
    }
}
