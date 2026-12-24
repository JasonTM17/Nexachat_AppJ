package com.nexachat.notes.repository;

import com.nexachat.notes.dto.NotesModels.Audience;
import com.nexachat.notes.dto.NotesModels.CloseFriend;
import com.nexachat.notes.dto.NotesModels.Note;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Repository
public class NotesRepository {
    private static final String FRIEND_JOINS = """
            FROM contacts outgoing
            JOIN contacts incoming ON incoming.owner_id = outgoing.contact_user_id
                                  AND incoming.contact_user_id = outgoing.owner_id
            JOIN users friend ON friend.id = outgoing.contact_user_id
            """;
    private static final String VISIBLE_AUTHOR = """
            friend.deleted_at IS NULL AND friend.suspended_at IS NULL
            AND NOT EXISTS (
                SELECT 1 FROM user_blocks block
                WHERE (block.blocker_id = :viewer AND block.blocked_id = friend.id)
                   OR (block.blocker_id = friend.id AND block.blocked_id = :viewer)
            )
            """;
    private static final String ELIGIBLE_FRIEND = "outgoing.owner_id = :viewer AND " + VISIBLE_AUTHOR;
    private static final String CLOSE_PAIR_JOIN = """
            LEFT JOIN notes_close_friends close_pair
                   ON close_pair.first_id = LEAST(:viewer, friend.id)
                  AND close_pair.second_id = GREATEST(:viewer, friend.id)
            """;
    private static final String MUTUAL_CONTACT = "(outgoing.owner_id IS NOT NULL AND incoming.owner_id IS NOT NULL)";
    private static final String VISIBLE_NOTES = """
            SELECT note.id, note.author_id, friend.display_name, friend.avatar_url,
                   note.body, note.expires_at, NULL AS audience, note.revision AS revision_ver,
                   NULL::integer AS revision, %s AS can_reply, NULL::boolean AS moderation_hidden,
                   note.report_version, note.image_key
            FROM account_notes note
            JOIN users friend ON friend.id = note.author_id
            JOIN users viewer_account ON viewer_account.id = :viewer
                                   AND viewer_account.deleted_at IS NULL AND viewer_account.suspended_at IS NULL
            LEFT JOIN contacts outgoing ON outgoing.owner_id = :viewer AND outgoing.contact_user_id = friend.id
            LEFT JOIN contacts incoming ON incoming.owner_id = friend.id AND incoming.contact_user_id = :viewer
            %s
            WHERE %s
              AND note.author_id <> :viewer AND note.expires_at > :now AND note.hidden_at IS NULL
              AND (note.audience = 'EVERYONE'
                   OR (%s AND (note.audience = 'FRIENDS'
                       OR (note.audience = 'CLOSE_FRIENDS'
                           AND CASE WHEN close_pair.first_id = friend.id THEN close_pair.first_selected
                                    ELSE close_pair.second_selected END))))
            """.formatted(MUTUAL_CONTACT, CLOSE_PAIR_JOIN, VISIBLE_AUTHOR, MUTUAL_CONTACT);

    private final ObjectProvider<JdbcClient> jdbcProvider;

    public NotesRepository(ObjectProvider<JdbcClient> jdbcProvider) {
        this.jdbcProvider = jdbcProvider;
    }

    private JdbcClient jdbc() {
        return jdbcProvider.getObject();
    }

    public Optional<Note> own(UUID viewer, Instant now) {
        return jdbc().sql("""
                SELECT note.id, note.author_id, author.display_name, author.avatar_url,
                       note.body, note.expires_at, note.audience, note.revision AS revision_ver,
                       note.revision, FALSE AS can_reply,
                       note.hidden_at IS NOT NULL AS moderation_hidden, NULL::uuid AS report_version,
                       note.image_key
                FROM account_notes note JOIN users author ON author.id = note.author_id
                WHERE note.author_id = :viewer AND note.expires_at > :now
                  AND author.deleted_at IS NULL AND author.suspended_at IS NULL
                """)
                .param("viewer", viewer).param("now", now.atOffset(ZoneOffset.UTC))
                .query(NotesRepository::mapNote).optional();
    }

    public List<Note> feed(UUID viewer, Instant now) {
        return jdbc().sql(VISIBLE_NOTES + " ORDER BY note.created_at DESC, note.id LIMIT 50")
                .param("viewer", viewer).param("now", now.atOffset(ZoneOffset.UTC))
                .query(NotesRepository::mapNote).list();
    }

    public Optional<Note> visible(UUID viewer, UUID noteId, Instant now, boolean lock) {
        return jdbc().sql(VISIBLE_NOTES + " AND note.id = :noteId" + (lock ? " FOR SHARE OF note" : ""))
                .param("viewer", viewer).param("noteId", noteId).param("now", now.atOffset(ZoneOffset.UTC))
                .query(NotesRepository::mapNote).optional();
    }

    public int revision(UUID noteId) {
        return jdbc().sql("SELECT revision FROM account_notes WHERE id = :noteId")
                .param("noteId", noteId).query(Integer.class).single();
    }

    public int lockActiveUsers(UUID first, UUID second) {
        return jdbc().sql("""
                SELECT id FROM users WHERE id IN (:first, :second)
                  AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY id FOR UPDATE
                """)
                .param("first", first).param("second", second).query(UUID.class).list().size();
    }

    public boolean lockReciprocalContacts(UUID first, UUID second) {
        return jdbc().sql("""
                SELECT owner_id FROM contacts
                WHERE (owner_id = :first AND contact_user_id = :second)
                   OR (owner_id = :second AND contact_user_id = :first)
                ORDER BY owner_id FOR KEY SHARE
                """)
                .param("first", first).param("second", second).query(UUID.class).list().size() == 2;
    }

    public int create(UUID viewer, UUID id, String text, Audience audience, Instant now, Instant expires) {
        return jdbc().sql("""
                INSERT INTO account_notes (author_id, id, body, audience, image_key, created_at, expires_at)
                VALUES (:viewer, :id, :body, :audience, NULL, :now, :expires)
                ON CONFLICT (author_id) DO UPDATE SET id = EXCLUDED.id, body = EXCLUDED.body,
                    audience = EXCLUDED.audience, image_key = NULL, revision = 1, hidden_at = NULL,
                    created_at = EXCLUDED.created_at, expires_at = EXCLUDED.expires_at
                WHERE account_notes.expires_at <= EXCLUDED.created_at
                """)
                .param("viewer", viewer).param("id", id).param("body", text).param("audience", audience.name())
                .param("now", now.atOffset(ZoneOffset.UTC)).param("expires", expires.atOffset(ZoneOffset.UTC)).update();
    }

    public Optional<String> ownImageKey(UUID viewer, Instant now) {
        return jdbc().sql("""
                SELECT image_key FROM account_notes
                WHERE author_id = :viewer AND expires_at > :now AND hidden_at IS NULL
                """)
                .param("viewer", viewer).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> rs.getString("image_key")).optional();
    }

    public int updateImageKey(UUID viewer, String imageKey, Instant now) {
        return jdbc().sql("""
                UPDATE account_notes SET image_key = :imageKey, revision = revision + 1
                WHERE author_id = :viewer AND expires_at > :now AND hidden_at IS NULL
                """)
                .param("viewer", viewer).param("imageKey", imageKey)
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    public Optional<String> visibleImageKey(UUID viewer, UUID noteId, Instant now) {
        Optional<String> own = jdbc().sql("""
                SELECT note.image_key FROM account_notes note
                JOIN users author ON author.id = note.author_id
                WHERE note.id = :noteId AND note.author_id = :viewer
                  AND note.expires_at > :now AND note.hidden_at IS NULL
                  AND author.deleted_at IS NULL AND author.suspended_at IS NULL
                  AND note.image_key IS NOT NULL
                """)
                .param("viewer", viewer).param("noteId", noteId).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> rs.getString("image_key")).optional();
        if (own.isPresent()) {
            return own;
        }
        return jdbc().sql("SELECT visible.image_key FROM (" + VISIBLE_NOTES + ") visible WHERE visible.id = :noteId AND visible.image_key IS NOT NULL")
                .param("viewer", viewer).param("noteId", noteId).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> rs.getString("image_key")).optional();
    }

    public int edit(UUID viewer, UUID id, int expectedRevision, String text, Audience audience, Instant now) {
        return jdbc().sql("""
                UPDATE account_notes SET body = :body, audience = :audience, revision = revision + 1
                WHERE author_id = :viewer AND id = :id AND revision = :revision
                  AND expires_at > :now AND hidden_at IS NULL
                """)
                .param("viewer", viewer).param("id", id).param("body", text).param("audience", audience.name())
                .param("revision", expectedRevision)
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    public int delete(UUID viewer, UUID id, Instant now) {
        return jdbc().sql("DELETE FROM account_notes WHERE author_id = :viewer AND id = :id AND expires_at > :now")
                .param("viewer", viewer).param("id", id).param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    /** Result of {@link #deleteReturningImageKey}: whether the row was deleted, and its stored image key (may be null). */
    public record DeletedNote(boolean deleted, String imageKey) {
    }

    /**
     * Deletes one of the viewer's own notes and returns the stored
     * {@code image_key} in the same statement. Unlike {@link #ownImageKey},
     * the key is read WITHOUT the {@code hidden_at IS NULL} filter, so deleting
     * a moderation-hidden note still registers the image for post-commit
     * deletion instead of leaking the stored file.
     */
    public Optional<DeletedNote> deleteReturningImageKey(UUID viewer, UUID id, Instant now) {
        List<DeletedNote> rows = jdbc().sql("""
                DELETE FROM account_notes
                WHERE author_id = :viewer AND id = :id AND expires_at > :now
                RETURNING image_key
                """)
                .param("viewer", viewer).param("id", id).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> new DeletedNote(true, rs.getString("image_key"))).list();
        return rows.stream().findFirst();
    }

    public List<CloseFriend> closeFriends(UUID viewer) {
        return jdbc().sql("""
                SELECT friend.id, friend.display_name, COALESCE(
                    CASE WHEN close_pair.first_id = :viewer THEN close_pair.first_selected
                         ELSE close_pair.second_selected END, FALSE) AS selected
                """ + FRIEND_JOINS + CLOSE_PAIR_JOIN + "WHERE " + ELIGIBLE_FRIEND + """
                ORDER BY selected DESC, friend.display_name, friend.id LIMIT 500
                """)
                .param("viewer", viewer)
                .query((rs, row) -> new CloseFriend(rs.getObject("id", UUID.class),
                        rs.getString("display_name"), rs.getBoolean("selected"))).list();
    }

    public boolean eligibleFriend(UUID viewer, UUID other) {
        return jdbc().sql("SELECT EXISTS (SELECT 1 " + FRIEND_JOINS + "WHERE " + ELIGIBLE_FRIEND
                        + " AND friend.id = :other)")
                .param("viewer", viewer).param("other", other).query(Boolean.class).single();
    }

    public boolean isCloseFriend(UUID viewer, UUID other) {
        return Boolean.TRUE.equals(jdbc().sql("""
                SELECT EXISTS (
                    SELECT 1 FROM notes_close_friends
                    WHERE first_id = LEAST(:viewer, :other) AND second_id = GREATEST(:viewer, :other)
                      AND ((first_id = :viewer AND first_selected) OR (second_id = :viewer AND second_selected))
                )
                """).param("viewer", viewer).param("other", other).query(Boolean.class).single());
    }

    public void selectCloseFriend(UUID viewer, UUID other) {
        jdbc().sql("""
                INSERT INTO notes_close_friends (first_id, second_id, first_selected, second_selected)
                VALUES (LEAST(:viewer, :other), GREATEST(:viewer, :other), :viewer < :other, :viewer > :other)
                ON CONFLICT (first_id, second_id) DO UPDATE SET
                    first_selected = notes_close_friends.first_selected OR EXCLUDED.first_selected,
                    second_selected = notes_close_friends.second_selected OR EXCLUDED.second_selected
                """).param("viewer", viewer).param("other", other).update();
    }

    public void deselectCloseFriend(UUID viewer, UUID other) {
        String pair = " WHERE first_id = LEAST(:viewer, :other) AND second_id = GREATEST(:viewer, :other)";
        jdbc().sql("""
                UPDATE notes_close_friends
                SET first_selected = first_selected AND first_id <> :viewer,
                    second_selected = second_selected AND second_id <> :viewer
                """ + pair).param("viewer", viewer).param("other", other).update();
        jdbc().sql("DELETE FROM notes_close_friends" + pair + " AND NOT first_selected AND NOT second_selected")
                .param("viewer", viewer).param("other", other).update();
    }

    public int purgeExpired(Instant now) {
        return purgeExpiredReturningImageKeys(now).size();
    }

    public List<String> purgeExpiredReturningImageKeys(Instant now) {
        return jdbc().sql("""
                DELETE FROM account_notes WHERE author_id IN (
                    SELECT author_id FROM account_notes WHERE expires_at <= :now
                    ORDER BY expires_at, author_id LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                RETURNING image_key
                """).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> rs.getString("image_key")).list();
    }

    public Optional<String> anyImageKey(UUID viewer) {
        return jdbc().sql("SELECT image_key FROM account_notes WHERE author_id = :viewer AND image_key IS NOT NULL")
                .param("viewer", viewer)
                .query((rs, row) -> rs.getString("image_key")).optional();
    }

    private static Note mapNote(ResultSet rs, int row) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String audience = rs.getString("audience");
        Integer revisionVer = rs.getObject("revision_ver", Integer.class);
        String imageKey = rs.getString("image_key");
        String imageUrl = imageKey == null || imageKey.isBlank()
                ? null
                : "/api/v1/notes/" + id + "/image?v=" + (revisionVer == null ? 1 : revisionVer);
        return new Note(id, rs.getObject("author_id", UUID.class),
                rs.getString("display_name"), rs.getString("avatar_url"), rs.getString("body"),
                rs.getTimestamp("expires_at").toInstant(), audience == null ? null : Audience.valueOf(audience),
                rs.getObject("revision", Integer.class), rs.getBoolean("can_reply"),
                rs.getObject("moderation_hidden", Boolean.class), rs.getObject("report_version", UUID.class),
                imageUrl);
    }
}
