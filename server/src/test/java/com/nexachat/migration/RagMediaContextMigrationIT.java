package com.nexachat.migration;

import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V79 repairs the conversations whose RAG-indexed media rows were inserted
 * before the context trigger tracked anything except TEXT. The migration must
 * bump only conversations that currently hold eligible media, once, and the
 * bumped watermark must retire cache rows keyed to the pre-migration epoch.
 */
class RagMediaContextMigrationIT {

    @Test
    void bumpsOnlyConversationsWithEligibleMediaAndRetiresTheirOldAskCacheKey() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("rag-v79-media-context")) {
            Flyway toV78 = Flyway.configure().dataSource(database.dataSource()).target("78").load();
            toV78.migrate();
            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());

            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            insertUser(jdbc, alice, ItPhoneRanges.nextPhone(RagMediaContextMigrationIT.class), "Migration Alice");
            insertUser(jdbc, bob, ItPhoneRanges.nextPhone(RagMediaContextMigrationIT.class), "Migration Bob");

            UUID mediaConversation = conversation(jdbc, alice, "v79-media");
            UUID textConversation = conversation(jdbc, alice, "v79-text");
            UUID suppressedConversation = conversation(jdbc, alice, "v79-suppressed");
            UUID deletedConversation = conversation(jdbc, alice, "v79-deleted");
            UUID expiredConversation = conversation(jdbc, alice, "v79-expired");

            addText(jdbc, textConversation, alice, "Budget review is on Friday.");
            addMedia(jdbc, mediaConversation, alice, "IMAGE", "receipt.png", false);
            addMedia(jdbc, suppressedConversation, alice, "IMAGE", "hidden.png", true);
            UUID deletedId = addMedia(jdbc, deletedConversation, alice, "VIDEO", "gone.mp4", false);
            jdbc.update("UPDATE messages SET deleted_at = now() WHERE id = ?", deletedId);
            UUID expiredId = addMedia(jdbc, expiredConversation, alice, "AUDIO", "old.m4a", false);
            jdbc.update("UPDATE messages SET expires_at = now() - interval '1 minute' WHERE id = ?", expiredId);

            // A cache row written after the media insert but before V79 carries the
            // then-current (version=0, seq=0) watermark.
            jdbc.update("""
                    INSERT INTO rag_ask_cache
                        (conversation_id, model, question_hash, question_vector, language, payload_json,
                         cited_message_ids, cited_content_hash, expires_at)
                    VALUES (?, ?, repeat('a', 64), decode('00', 'hex'), 'EN', '{}'::jsonb,
                            '{}'::uuid[], repeat('b', 64), now() + interval '1 day')
                    """, mediaConversation, "rag-media-migration-fixture");
            assertThat(matchingCacheRows(jdbc, mediaConversation)).isEqualTo(1);

            Flyway toV79 = Flyway.configure().dataSource(database.dataSource()).target("79").load();
            assertThat(toV79.migrate().migrationsExecuted).isEqualTo(1);
            toV79.validate();

            assertThat(version(jdbc, mediaConversation)).isEqualTo(1);
            assertThat(sequence(jdbc, mediaConversation)).isEqualTo(1);
            assertThat(version(jdbc, textConversation)).isZero();
            assertThat(sequence(jdbc, textConversation)).isEqualTo(1);
            assertThat(version(jdbc, suppressedConversation)).isZero();
            assertThat(version(jdbc, deletedConversation)).isZero();
            assertThat(version(jdbc, expiredConversation)).isZero();

            assertThat(matchingCacheRows(jdbc, mediaConversation))
                    .as("the pre-V79 cache row must no longer match the bumped watermark")
                    .isZero();
        }
    }

    private static void insertUser(JdbcTemplate jdbc, UUID id, String phone, String name) {
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                id, phone, name);
    }

    private static UUID conversation(JdbcTemplate jdbc, UUID owner, String key) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO conversations (id, type, direct_key, created_by) VALUES (?, 'DIRECT', ?, ?)",
                id, key + "-" + id, owner);
        return id;
    }

    private static UUID addText(JdbcTemplate jdbc, UUID conversation, UUID sender, String content) {
        return addMessage(jdbc, conversation, sender, "TEXT", content, false);
    }

    private static UUID addMedia(JdbcTemplate jdbc, UUID conversation, UUID sender, String type,
                                 String content, boolean suppressed) {
        return addMessage(jdbc, conversation, sender, type, content, suppressed);
    }

    private static UUID addMessage(JdbcTemplate jdbc, UUID conversation, UUID sender, String type,
                                   String content, boolean suppressed) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, peer_suppressed)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, conversation, sender, UUID.randomUUID(), type, content, suppressed);
        return id;
    }

    private static int version(JdbcTemplate jdbc, UUID conversation) {
        Integer value = jdbc.queryForObject(
                "SELECT ai_context_version FROM conversations WHERE id = ?", Integer.class, conversation);
        return value == null ? -1 : value;
    }

    private static int sequence(JdbcTemplate jdbc, UUID conversation) {
        Integer value = jdbc.queryForObject(
                "SELECT ai_context_seq FROM conversations WHERE id = ?", Integer.class, conversation);
        return value == null ? -1 : value;
    }

    private static int matchingCacheRows(JdbcTemplate jdbc, UUID conversation) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*)
                FROM rag_ask_cache a
                JOIN conversations c ON c.id = a.conversation_id
                WHERE a.conversation_id = ?
                  AND a.context_version = c.ai_context_version
                  AND a.context_seq = c.ai_context_seq
                """, Integer.class, conversation);
        return count == null ? -1 : count;
    }
}
