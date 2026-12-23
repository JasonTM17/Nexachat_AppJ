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

class SocialModerationMigrationIT {
    @Test
    void upgradesV54PreservingNotesSocialSettingsAndReports() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("social-v55-upgrade")) {
            Flyway previous = Flyway.configure().dataSource(database.dataSource()).target("54").load();
            previous.migrate();
            assertThat(previous.info().current().getVersion().getVersion()).isEqualTo("54");
            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            UUID author = UUID.randomUUID();
            UUID note = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                    author, ItPhoneRanges.nextPhone(SocialModerationMigrationIT.class), "Migration QA");
            jdbc.update("""
                    INSERT INTO account_notes (id, author_id, body, audience, revision, created_at, expires_at)
                    VALUES (?, ?, 'Existing note', 'FRIENDS', 2, now(), now() + interval '1 day')
                    """, note, author);
            jdbc.update("""
                    UPDATE social_settings SET web_enabled = TRUE, video_uploads_enabled = TRUE,
                        revision = 7, draft_title_vi = 'VI', draft_body_vi = 'draft VI',
                        draft_title_en = 'EN', draft_body_en = 'draft EN'
                    WHERE id = 1
                    """);
            UUID clip = addVideoPost(jdbc, author, 90_000);
            UUID legacy = addVideoPost(jdbc, author, null);
            UUID comment = UUID.randomUUID();
            jdbc.update("INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body) VALUES (?, ?, ?, ?, 'Comment')",
                    comment, clip, author, UUID.randomUUID());
            UUID clipReport = addReport(jdbc, author, "POST", clip);
            UUID commentReport = addReport(jdbc, author, "COMMENT", comment);
            UUID legacyReport = addReport(jdbc, author, "POST", legacy);
            jdbc.update("UPDATE public_posts SET deleted_at = now() WHERE id = ?", clip);

            Flyway current = Flyway.configure().dataSource(database.dataSource()).target("55").load();
            assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
            current.validate();
            assertThat(jdbc.queryForMap("SELECT body, audience, revision, hidden_at FROM account_notes WHERE id = ?", note))
                    .containsEntry("body", "Existing note").containsEntry("audience", "FRIENDS")
                    .containsEntry("revision", 2).containsEntry("hidden_at", null);
            UUID originalVersion = jdbc.queryForObject("SELECT report_version FROM account_notes WHERE id = ?", UUID.class, note);
            jdbc.update("UPDATE account_notes SET body = 'Updated by V54', revision = 3 WHERE id = ?", note);
            assertThat(jdbc.queryForObject("SELECT report_version FROM account_notes WHERE id = ?", UUID.class, note))
                    .isNotNull().isNotEqualTo(originalVersion);
            assertThat(jdbc.queryForMap("SELECT * FROM social_settings WHERE id = 1"))
                    .containsEntry("web_enabled", true).containsEntry("video_uploads_enabled", true)
                    .containsEntry("short_videos_visible", true).containsEntry("revision", 7L)
                    .containsEntry("draft_body_vi", "draft VI").containsEntry("draft_body_en", "draft EN");
            for (UUID id : new UUID[]{clipReport, commentReport, legacyReport}) {
                assertThat(jdbc.queryForMap("SELECT status, short_video, assignee_id, assignment_revision FROM reports WHERE id = ?", id))
                        .containsEntry("status", "OPEN").containsEntry("short_video", !id.equals(legacyReport))
                        .containsEntry("assignee_id", null).containsEntry("assignment_revision", 0L);
            }
            // V54 DAO writes this shape if the outgoing instance still serves requests during rollout.
            jdbc.update("UPDATE reports SET status = 'REVIEWED'");
            UUID overlappingPost = addReport(jdbc, author, "POST", clip);
            UUID overlappingComment = addReport(jdbc, author, "COMMENT", comment);
            UUID overlappingLegacy = addReport(jdbc, author, "POST", legacy);
            for (UUID id : new UUID[]{overlappingPost, overlappingComment, overlappingLegacy}) {
                assertThat(jdbc.queryForObject("SELECT short_video FROM reports WHERE id = ?", Boolean.class, id))
                        .isEqualTo(!id.equals(overlappingLegacy));
            }
            assertThatThrownBy(() -> addReport(jdbc, author, "NOTE", note))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.update("""
                    INSERT INTO reports (reporter_id, target_type, target_id, reason, note_author_id, note_revision)
                    VALUES (?, 'NOTE', ?, 'OTHER', ?, 2)
                    """, author, note, author)).isEqualTo(1);
        }
    }

    private static UUID addVideoPost(JdbcTemplate jdbc, UUID author, Integer duration) {
        UUID media = UUID.randomUUID();
        UUID post = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes, video_duration_ms)
                VALUES (?, ?, ?, 'video/mp4', 500, ?)
                """, media, author, "feed/" + media + ".mp4", duration);
        jdbc.update("INSERT INTO public_posts (id, author_id, client_post_id, image_id) VALUES (?, ?, ?, ?)",
                post, author, UUID.randomUUID(), media);
        return post;
    }

    private static UUID addReport(JdbcTemplate jdbc, UUID author, String type, UUID target) {
        return jdbc.queryForObject("""
                INSERT INTO reports (reporter_id, target_type, target_id, reason)
                VALUES (?, ?, ?, 'OTHER') RETURNING id
                """, UUID.class, author, type, target);
    }
}
