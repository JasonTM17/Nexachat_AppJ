package com.nexachat.migration;

import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.PostgresTestDatabase;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeedVideoMigrationIT {
    @Test
    void preservesAnEarlierPostAndItsVideoWithoutGuessingItsDuration() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("feed-v54-upgrade")) {
            Flyway previous = Flyway.configure().dataSource(database.dataSource()).target("53").load();
            previous.migrate();
            assertThat(previous.info().current().getVersion().getVersion()).isEqualTo("53");
            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            UUID author = UUID.randomUUID();
            UUID asset = UUID.randomUUID();
            UUID post = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                    author, ItPhoneRanges.nextPhone(FeedVideoMigrationIT.class), "Video migration QA");
            jdbc.update("INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes) VALUES (?, ?, ?, ?, ?)",
                    asset, author, "feed/" + asset + ".mp4", "video/mp4", 500);
            jdbc.update("INSERT INTO public_posts (id, author_id, client_post_id, image_id) VALUES (?, ?, ?, ?)",
                    post, author, UUID.randomUUID(), asset);

            Flyway current = Flyway.configure().dataSource(database.dataSource()).target("54").load();
            assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
            current.validate();
            assertThat(jdbc.queryForObject("SELECT image_id FROM public_posts WHERE id = ?", UUID.class, post))
                    .isEqualTo(asset);
            assertThat(jdbc.queryForObject("SELECT video_duration_ms FROM public_images WHERE id = ?", Integer.class, asset))
                    .isNull();
            assertThatThrownBy(() -> jdbc.update("UPDATE public_images SET video_duration_ms = 0 WHERE id = ?", asset))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }
}
