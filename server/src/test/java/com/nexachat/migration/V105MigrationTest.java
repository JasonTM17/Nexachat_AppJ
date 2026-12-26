package com.nexachat.migration;

import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves V105 drops the nine redundant indexes from a database that applied
 * V1..V104, keeps every wider/unique index or constraint that covers them, and
 * keeps {@code idx_user_device_tokens_token} (not redundant).
 */
class V105MigrationTest {

    private static final List<String> DROPPED = List.of(
            "idx_att_msg",
            "idx_members_user",
            "message_alerts_created_idx",
            "idx_group_invite_links_token_hash",
            "idx_public_post_images_image",
            "idx_public_comments_author",
            "idx_rag_ask_cache_conversation",
            "idx_user_identities_user",
            "idx_bots_username_id");

    private static final List<String> KEPT_INDEXES = List.of(
            "idx_att_msg_id",
            "idx_conversation_members_inbox",
            "idx_message_alerts_created_id",
            "idx_bots_active_username_id",
            "idx_user_device_tokens_token");

    private static final List<String[]> KEPT_UNIQUE_CONSTRAINTS = List.of(
            new String[]{"group_invite_links", "UNIQUE (token_hash)"},
            new String[]{"public_post_images", "UNIQUE (image_id)"},
            new String[]{"public_comments", "UNIQUE (author_id, client_comment_id)"},
            new String[]{"rag_ask_cache", "UNIQUE (conversation_id, model, question_hash)"},
            new String[]{"user_identities", "UNIQUE (user_id, provider)"},
            new String[]{"bots", "UNIQUE (username)"});

    @Test
    void dropsRedundantIndexesAndKeepsCoveringIndexesAndConstraints() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("v105-drop-redundant")) {
            Flyway.configure()
                    .dataSource(database.jdbcUrl(), database.username(), database.password())
                    .target("104")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            for (String index : DROPPED) {
                assertThat(indexExists(jdbc, index))
                        .as("index %s exists before V105", index)
                        .isTrue();
            }

            Flyway.configure()
                    .dataSource(database.jdbcUrl(), database.username(), database.password())
                    .load()
                    .migrate();

            for (String index : DROPPED) {
                assertThat(indexExists(jdbc, index))
                        .as("redundant index %s is dropped by V105", index)
                        .isFalse();
            }
            for (String index : KEPT_INDEXES) {
                assertThat(indexExists(jdbc, index))
                        .as("covering index %s remains", index)
                        .isTrue();
            }
            for (String[] constraint : KEPT_UNIQUE_CONSTRAINTS) {
                assertThat(hasUniqueConstraint(jdbc, constraint[0], constraint[1]))
                        .as("unique constraint %s on %s remains", constraint[1], constraint[0])
                        .isTrue();
            }
        }
    }

    private static boolean indexExists(JdbcTemplate jdbc, String index) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname = ?",
                Integer.class, index);
        return count != null && count > 0;
    }

    private static boolean hasUniqueConstraint(JdbcTemplate jdbc, String table, String definition) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*)
                FROM pg_constraint c
                JOIN pg_class t ON t.oid = c.conrelid
                JOIN pg_namespace n ON n.oid = t.relnamespace
                WHERE n.nspname = 'public'
                  AND t.relname = ?
                  AND c.contype = 'u'
                  AND pg_get_constraintdef(c.oid) = ?
                """, Integer.class, table, definition);
        return count != null && count > 0;
    }
}
