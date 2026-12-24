package com.nexachat.call.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.UUID;
/**
 * Reads the group-call lease table for direct-call admission control.
 *
 * <p>{@code group_call_sessions} is the shared source of truth for group-call
 * presence (V70). A direct invitation/acceptance and a group-call seat are mutually
 * exclusive for a user, so {@link CallService} consults this service before ringing
 * or answering. {@code GroupCallController.join} keeps the symmetric check against
 * {@link CallRegistry} for direct calls.
 */
@Service
public class GroupCallLeaseService {

    private final JdbcTemplate db;

    public GroupCallLeaseService(JdbcTemplate db) {
        this.db = db;
    }

    /** True when the account currently holds an unexpired group-call session. */
    public boolean hasActiveLease(UUID userId) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM group_call_sessions
                               WHERE user_id=? AND expires_at>now())
                """, Boolean.class, userId));
    }
}
