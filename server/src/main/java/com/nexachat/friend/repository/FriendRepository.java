package com.nexachat.friend.repository;

import com.nexachat.friend.dto.FriendOverview.Person;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class FriendRepository {
    private static final RowMapper<Person> PERSON = (rs, row) ->
            new Person(rs.getObject("id", UUID.class), rs.getString("display_name"), rs.getString("avatar_url"));

    private static final String VISIBLE = """
            u.id <> :me AND u.deleted_at IS NULL AND u.suspended_at IS NULL
            AND NOT EXISTS (SELECT 1 FROM user_blocks b
                WHERE (b.blocker_id = :me AND b.blocked_id = u.id)
                   OR (b.blocker_id = u.id AND b.blocked_id = :me))
            """;
    private static final String MUTUAL = """
            SELECT 1 FROM contacts mine JOIN contacts theirs
              ON theirs.owner_id = mine.contact_user_id AND theirs.contact_user_id = mine.owner_id
            WHERE mine.owner_id = :me AND mine.contact_user_id = u.id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public FriendRepository(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    public List<Person> friends(UUID me) {
        return jdbc.query("""
                SELECT u.id, COALESCE(NULLIF(btrim(viewer_contact.alias_name), ''), u.display_name) AS display_name,
                       u.avatar_url
                FROM users u
                LEFT JOIN contacts viewer_contact
                  ON viewer_contact.owner_id = :me AND viewer_contact.contact_user_id = u.id
                WHERE
                """ + VISIBLE + " AND EXISTS (" + MUTUAL + ") ORDER BY u.display_name, u.id LIMIT 500",
                Map.of("me", me), PERSON);
    }

    public List<Person> presenceCandidates(UUID me) {
        return jdbc.query("""
                SELECT u.id, COALESCE(NULLIF(btrim(viewer_contact.alias_name), ''), u.display_name) AS display_name,
                       u.avatar_url
                FROM users u
                LEFT JOIN contacts viewer_contact
                  ON viewer_contact.owner_id = :me AND viewer_contact.contact_user_id = u.id
                WHERE u.show_presence AND
                """ + VISIBLE + " AND EXISTS (" + MUTUAL + ") ORDER BY u.display_name, u.id LIMIT 500",
                Map.of("me", me), PERSON);
    }

    public List<Person> incoming(UUID me) {
        return jdbc.query("""
                SELECT u.id, u.display_name, u.avatar_url FROM friend_requests r JOIN users u ON r.sender_id = u.id
                WHERE r.recipient_id = :me AND r.closed_at IS NULL AND
                """ + VISIBLE + " AND NOT EXISTS (" + MUTUAL + ") ORDER BY r.created_at DESC, u.id LIMIT 100",
                Map.of("me", me), PERSON);
    }

    public List<Person> outgoing(UUID me) {
        return jdbc.query("""
                SELECT u.id, u.display_name, u.avatar_url FROM friend_requests r JOIN users u ON r.recipient_id = u.id
                WHERE r.sender_id = :me AND r.closed_at IS NULL AND
                """ + VISIBLE + " AND NOT EXISTS (" + MUTUAL + ") ORDER BY r.created_at DESC, u.id LIMIT 100",
                Map.of("me", me), PERSON);
    }

    /**
     * List every eligible active account, with the viewer's existing one-way contacts first.
     * The owner intentionally exposes the whole directory because the network is small; there
     * is no UUID-neighbourhood sampling or row cap. Do not rank by the other person's address
     * book or last-seen time.
     */
    public List<Person> suggestions(UUID me) {
        return jdbc.query("""
                SELECT u.id, COALESCE(NULLIF(btrim(mine.alias_name), ''), u.display_name) AS display_name,
                       u.avatar_url
                FROM users u
                LEFT JOIN contacts mine ON mine.owner_id = :me AND mine.contact_user_id = u.id
                WHERE
                """ + VISIBLE + " AND u.role = 'USER' AND NOT EXISTS (" + MUTUAL + ") " + """
                AND NOT EXISTS (SELECT 1 FROM hidden_friend_suggestions h WHERE h.viewer_id = :me AND h.peer_id = u.id)
                AND NOT EXISTS (
                    SELECT 1 FROM friend_requests r
                    WHERE ((r.sender_id = :me AND r.recipient_id = u.id) OR (r.sender_id = u.id AND r.recipient_id = :me))
                      AND (r.closed_at IS NULL OR r.closed_at > now() - interval '24 hours'))
                ORDER BY mine.owner_id IS NULL, u.display_name, u.id
                """, Map.of("me", me), PERSON);
    }

    // Explicit FOR UPDATE conflicts with the sorted FOR KEY SHARE used by UserBlockService.
    // Lock first, then read block edges in a fresh READ COMMITTED statement.
    public boolean lockActivePair(UUID me, UUID peer) {
        return jdbc.queryForList("""
                SELECT id FROM users WHERE id IN (:me, :peer) AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY id FOR UPDATE
                """, pair(me, peer), UUID.class).size() == 2;
    }

    public boolean mutual(UUID me, UUID peer) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users u WHERE u.id = :peer AND EXISTS (" + MUTUAL + "))",
                pair(me, peer), Boolean.class));
    }

    public enum State { AVAILABLE, SENT, RECEIVED, COOLDOWN }

    public State state(UUID me, UUID peer) {
        List<State> rows = jdbc.query("""
                SELECT CASE WHEN closed_at IS NOT NULL THEN 'COOLDOWN'
                            WHEN sender_id = :me THEN 'SENT' ELSE 'RECEIVED' END AS state
                FROM friend_requests
                WHERE ((sender_id = :me AND recipient_id = :peer) OR (sender_id = :peer AND recipient_id = :me))
                  AND (closed_at IS NULL OR closed_at > now() - interval '24 hours')
                """, pair(me, peer), (rs, row) -> State.valueOf(rs.getString("state")));
        return rows.isEmpty() ? State.AVAILABLE : rows.getFirst();
    }

    public boolean hasCapacity(UUID me) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE created_at > now() - interval '24 hours') < 20
                   AND count(*) FILTER (WHERE closed_at IS NULL) < 100
                FROM friend_requests WHERE sender_id = :me
                """, Map.of("me", me), Boolean.class));
    }

    public void send(UUID sender, UUID recipient) {
        jdbc.update("""
                INSERT INTO friend_requests (sender_id, recipient_id) VALUES (:me, :peer)
                ON CONFLICT ((least(sender_id, recipient_id)), (greatest(sender_id, recipient_id)))
                DO UPDATE SET sender_id = excluded.sender_id, recipient_id = excluded.recipient_id,
                              created_at = now(), closed_at = NULL
                """, pair(sender, recipient));
    }

    public boolean close(UUID sender, UUID recipient) {
        return jdbc.update("""
                UPDATE friend_requests SET closed_at = now()
                WHERE sender_id = :me AND recipient_id = :peer AND closed_at IS NULL
                """, pair(sender, recipient)) == 1;
    }

    /**
     * True when a request in this direction exists and is already closed. Combined
     * with {@link #close}, this makes decline/cancel retry-safe: the first call closes
     * the pending row, a replay observes the closed row and answers 204 instead of 404.
     */
    public boolean closed(UUID sender, UUID recipient) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM friend_requests
                WHERE sender_id = :me AND recipient_id = :peer AND closed_at IS NOT NULL)
                """, pair(sender, recipient), Boolean.class));
    }

    /** Seconds until the 24-hour cooldown after a closed request allows a new send. */
    public long cooldownRetryAfterSeconds(UUID me, UUID peer) {
        Long seconds = jdbc.query("""
                SELECT GREATEST(1, CEIL(EXTRACT(EPOCH FROM (closed_at + interval '24 hours' - now()))))::bigint
                FROM friend_requests
                WHERE ((sender_id = :me AND recipient_id = :peer) OR (sender_id = :peer AND recipient_id = :me))
                  AND closed_at IS NOT NULL AND closed_at > now() - interval '24 hours'
                ORDER BY closed_at DESC LIMIT 1
                """, pair(me, peer), rs -> rs.next() ? rs.getLong(1) : 1L);
        return seconds == null ? 1L : Math.max(1L, seconds);
    }

    /**
     * Seconds until the next send slot. The rolling 24-hour quota (20/day) frees up
     * when the oldest counted request leaves the window. The 100-outstanding cap frees
     * up only when a peer or the sender closes one, so the full day is returned as a
     * conservative hint for that case.
     */
    public long capacityRetryAfterSeconds(UUID me) {
        Boolean outstandingFull = jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE closed_at IS NULL) >= 100
                FROM friend_requests WHERE sender_id = :me
                """, Map.of("me", me), Boolean.class);
        if (Boolean.TRUE.equals(outstandingFull)) return 86_400L;
        Long seconds = jdbc.query("""
                SELECT GREATEST(1, CEIL(EXTRACT(EPOCH FROM (min(created_at) + interval '24 hours' - now()))))::bigint
                FROM friend_requests WHERE sender_id = :me AND created_at > now() - interval '24 hours'
                """, Map.of("me", me), rs -> rs.next() ? rs.getLong(1) : 1L);
        return seconds == null ? 1L : Math.max(1L, seconds);
    }

    public void connect(UUID me, UUID peer) {
        jdbc.update("""
                INSERT INTO contacts (owner_id, contact_user_id) VALUES (:me, :peer), (:peer, :me)
                ON CONFLICT (owner_id, contact_user_id) DO NOTHING
                """, pair(me, peer));
    }

    public void hide(UUID me, UUID peer) {
        jdbc.update("""
                INSERT INTO hidden_friend_suggestions (viewer_id, peer_id) VALUES (:me, :peer)
                ON CONFLICT DO NOTHING
                """, pair(me, peer));
    }

    private static Map<String, UUID> pair(UUID me, UUID peer) {
        return Map.of("me", me, "peer", peer);
    }
}
