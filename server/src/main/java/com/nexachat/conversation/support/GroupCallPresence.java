package com.nexachat.conversation.support;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.UUID;
import com.nexachat.conversation.event.GroupCallStateEvent;
/**
 * Publishes the group-call occupancy transition caused by a membership removal.
 *
 * <p>{@code group_call_sessions} references {@code conversation_members} with
 * {@code ON DELETE CASCADE}, so a removed member's live seat disappears inside
 * the membership transaction. Without an explicit event that removal would be
 * the one occupancy change with no {@link GroupCallStateEvent}, leaving other
 * participants without the realtime room update and outside callers without
 * the ended push when the last live seat is removed.
 */
@Component
public class GroupCallPresence {

    private final JdbcTemplate db;
    private final ApplicationEventPublisher events;

    public GroupCallPresence(JdbcTemplate db, ApplicationEventPublisher events) {
        this.db = db;
        this.events = events;
    }

    /**
     * Must be called inside the membership-removal transaction before the member
     * row is deleted, so the member's session row is still observable; the
     * AFTER_COMMIT listeners then read the committed post-removal room. Members
     * without a live (unexpired, non-deleted, non-suspended) seat publish nothing.
     */
    public void memberRemoving(UUID conversationId, UUID memberId,
                               String memberDisplayName, String groupTitle) {
        if (conversationId == null || memberId == null) {
            return;
        }
        SeatImpact impact = db.query("""
                SELECT
                    EXISTS (
                        SELECT 1 FROM group_call_sessions s JOIN users u ON u.id = s.user_id
                        WHERE s.conversation_id = ? AND s.user_id = ? AND s.expires_at > now()
                          AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                    ) AS had_seat,
                    count(*) FILTER (WHERE s.user_id <> ?) AS remaining_participants,
                    COALESCE(bool_or(s.video) FILTER (WHERE s.user_id <> ?), false) AS remaining_video
                FROM group_call_sessions s JOIN users u ON u.id = s.user_id
                WHERE s.conversation_id = ? AND s.expires_at > now()
                  AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            return new SeatImpact(rs.getBoolean(1), rs.getInt(2), rs.getBoolean(3));
        }, conversationId, memberId, memberId, memberId, conversationId);
        if (impact == null || !impact.hadSeat()) {
            return;
        }
        int remaining = impact.remainingParticipants();
        boolean ended = remaining == 0;
        events.publishEvent(new GroupCallStateEvent(
                conversationId,
                groupTitle,
                memberId,
                memberDisplayName,
                false,
                ended,
                !ended && impact.remainingVideo(),
                Instant.now()));
    }

    private record SeatImpact(boolean hadSeat, int remainingParticipants, boolean remainingVideo) {
    }
}
