package com.nexachat.migration;

import com.nexachat.activity.repository.ActivityRepository;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.PostgresTestDatabase;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
class ActivityHistoryMigrationIT {
    @Test
    void preservesHistoryAndOnlyRefreshesTheNewestNotification() {
        try (var db = PostgresTestDatabase.create("activity-history")) {
            Flyway.configure().dataSource(db.dataSource()).target("73").load().migrate();
            var jdbc = new JdbcTemplate(db.dataSource());
            UUID recipient = user(jdbc), actor = user(jdbc), note = UUID.randomUUID();
            var kinds = new String[] {"POST_REACTION", "USER_FOLLOWED", "NOTE_REPLY"};
            for (String kind : kinds) {
                jdbc.update("""
                        INSERT INTO activity_notifications
                            (id, recipient_id, actor_id, kind, target_id, secondary_id, snippet, created_at, read_at)
                        VALUES (?, ?, ?, ?, ?, ?, 'older', '2026-01-01', '2026-01-02'),
                               (?, ?, ?, ?, ?, ?, 'newer', '2026-01-03', NULL)
                        """, UUID.randomUUID(), recipient, actor, kind, actor, kind.equals("NOTE_REPLY") ? note : null,
                        UUID.randomUUID(), recipient, actor, kind, actor, kind.equals("NOTE_REPLY") ? UUID.randomUUID() : null);
            }
            String fields = "SELECT id, recipient_id, actor_id, kind, target_id, secondary_id, snippet, "
                    + "created_at, read_at FROM activity_notifications";
            var before = jdbc.queryForList(fields + " ORDER BY id");
            var upgrade = Flyway.configure().dataSource(db.dataSource()).target("74").load();
            assertThat(upgrade.migrate().migrationsExecuted).isOne();
            upgrade.validate();
            assertThat(jdbc.queryForList(fields + " ORDER BY id")).isEqualTo(before);

            var beans = new DefaultListableBeanFactory();
            beans.registerSingleton("jdbc", new NamedParameterJdbcTemplate(jdbc));
            var repository = new ActivityRepository(beans.getBeanProvider(NamedParameterJdbcTemplate.class));
            Instant now = Instant.parse("2026-01-05T00:00:00Z");
            Instant cutoff = now.minusSeconds(60);
            // Even an ID collision with a legacy message must not merge unrelated records.
            UUID first = repository.upsertNoteReply(UUID.randomUUID(), recipient, actor, actor,
                    note, "first", now, cutoff).id();
            assertThat(repository.upsertNoteReply(UUID.randomUUID(), recipient, actor, actor,
                    note, "new", now, cutoff).id()).isEqualTo(first);
            assertThat(jdbc.queryForList(fields + " WHERE kind = 'NOTE_REPLY' AND superseded ORDER BY id"))
                    .isEqualTo(before.stream().filter(row -> "NOTE_REPLY".equals(row.get("kind"))).toList());
            var updated = java.util.List.of(
                    repository.upsertReaction(UUID.randomUUID(), recipient, actor, actor, "new", now, cutoff),
                    repository.upsertFollow(UUID.randomUUID(), recipient, actor, now, cutoff));
            assertThat(updated).extracting(ActivityRepository.Recorded::id)
                    .containsExactlyInAnyOrderElementsOf(before.stream().filter(row -> !"NOTE_REPLY".equals(row.get("kind")))
                            .filter(row -> "newer".equals(row.get("snippet")))
                            .map(row -> (UUID) row.get("id")).toList());
            assertThat(jdbc.queryForList(fields + " WHERE snippet = 'older' ORDER BY id"))
                    .isEqualTo(before.stream().filter(row -> "older".equals(row.get("snippet"))).toList());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM activity_notifications", Integer.class)).isEqualTo(7);
        }
    }

    private UUID user(JdbcTemplate jdbc) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                id, ItPhoneRanges.nextPhone(getClass()), "Activity migration QA");
        return id;
    }
}
