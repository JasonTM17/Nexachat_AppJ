package com.nexachat.summary.support;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;
/** Call inside a transaction. A separate statement after the lock gets a fresh READ COMMITTED snapshot. */
public final class SafetyConsentLock {
    private SafetyConsentLock() {}

    private static String key(UUID conversationId, UUID senderId) {
        return "safety:" + conversationId + ":" + senderId;
    }

    public static void beforeConsentChange(JdbcTemplate jdbc, UUID conversationId, UUID senderId) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0)) IS NOT NULL",
                Boolean.class, key(conversationId, senderId));
    }

    /** Skip best-effort alerts if the member is changing their consent. Never delay the user. */
    public static boolean tryScan(JdbcTemplate jdbc, UUID conversationId, UUID senderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock_shared(hashtextextended(?, 0))",
                Boolean.class, key(conversationId, senderId)));
    }
}
