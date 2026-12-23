package com.nexachat.migration;

import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotesMigrationIT {
    @Test
    void upgradesAnExistingV51SchemaAndEnforcesReciprocalSelection() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("notes-v52-upgrade")) {
            Flyway previous = Flyway.configure().dataSource(database.dataSource()).target("51").load();
            previous.migrate();
            assertThat(previous.info().current().getVersion().getVersion()).isEqualTo("51");

            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            UUID first = UUID.fromString("317503a1-dd06-4bea-9bfc-935b29002165");
            UUID second = UUID.fromString("7414daf1-d27d-4440-a5d0-9821f59c932b");
            String addAccount = """
                    INSERT INTO users (id, phone, password_hash, display_name)
                    VALUES (?, ?, repeat('x', 60), ?)
                    """;
            jdbc.update(addAccount, first, ItPhoneRanges.nextPhone(NotesMigrationIT.class), "First QA user");
            jdbc.update(addAccount, second, ItPhoneRanges.nextPhone(NotesMigrationIT.class), "Second QA user");
            String addContact = "INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?)";
            jdbc.update(addContact, first, second);
            jdbc.update(addContact, second, first);

            Flyway current = Flyway.configure().dataSource(database.dataSource()).target("52").load();
            assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
            current.validate();
            assertThat(current.info().current().getVersion().getVersion()).isEqualTo("52");
            assertThat(jdbc.queryForList("SELECT display_name FROM users ORDER BY id", String.class))
                    .containsExactly("First QA user", "Second QA user");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contacts", Integer.class)).isEqualTo(2);

            String selectBoth = """
                    INSERT INTO notes_close_friends (first_id, second_id, first_selected, second_selected)
                    VALUES (?, ?, true, true)
                    """;
            jdbc.update(selectBoth, first, second);
            jdbc.update("DELETE FROM contacts WHERE owner_id = ? AND contact_user_id = ?", second, first);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notes_close_friends", Integer.class)).isZero();
            assertThatThrownBy(() -> jdbc.update(selectBoth, first, second))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void addsEveryoneWithoutRewritingExistingCloseFriendsNotes() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("notes-v53-audience")) {
            Flyway.configure().dataSource(database.dataSource()).target("52").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            UUID author = UUID.randomUUID();
            UUID noteId = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                    author, ItPhoneRanges.nextPhone(NotesMigrationIT.class), "Audience QA user");
            jdbc.update("""
                    INSERT INTO account_notes(author_id, id, body, audience, created_at, expires_at)
                    VALUES (?, ?, 'Legacy note', 'CLOSE_FRIENDS', now(), now() + interval '24 hours')
                    """, author, noteId);
            Flyway migration = Flyway.configure().dataSource(database.dataSource()).target("53").load();
            assertThat(migration.migrate().migrationsExecuted).isEqualTo(1);
            migration.validate();
            assertThat(jdbc.queryForObject("SELECT audience FROM account_notes WHERE id = ?", String.class, noteId))
                    .isEqualTo("CLOSE_FRIENDS");
            assertThat(jdbc.update("UPDATE account_notes SET audience = 'EVERYONE' WHERE id = ?", noteId)).isEqualTo(1);
            assertThatThrownBy(() -> jdbc.update("UPDATE account_notes SET audience = 'UNRECOGNIZED' WHERE id = ?", noteId))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }
}
