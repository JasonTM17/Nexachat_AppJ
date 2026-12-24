package com.nexachat.rag.repository;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
@Repository
@Profile("!test")
public class RagRequestLimitRepository {

    /**
     * Atomically consumes the daily and minute ask buckets in one statement.
     * The minute row is only touched when the daily bucket admitted the request,
     * mirroring the previous DAY-then-MINUTE order. When the minute bucket is
     * exhausted the surrounding transaction still rolls back the daily increment
     * on the thrown RATE_LIMITED error, preserving the old transaction semantics.
     */
    private static final String CONSUME_BOTH_SQL = """
            WITH day AS (
                INSERT INTO rag_ask_request_limits (user_id, window_type, window_start, request_count)
                VALUES (?, 'DAY', ?, 1)
                ON CONFLICT (user_id, window_type, window_start)
                DO UPDATE SET request_count = rag_ask_request_limits.request_count + 1
                WHERE rag_ask_request_limits.request_count < ?
                RETURNING request_count
            ), minute AS (
                INSERT INTO rag_ask_request_limits (user_id, window_type, window_start, request_count)
                SELECT ?, 'MINUTE', ?, 1
                WHERE EXISTS (SELECT 1 FROM day)
                ON CONFLICT (user_id, window_type, window_start)
                DO UPDATE SET request_count = rag_ask_request_limits.request_count + 1
                WHERE rag_ask_request_limits.request_count < ?
                RETURNING request_count
            )
            SELECT (SELECT count(*) FROM day) AS day_consumed,
                   (SELECT count(*) FROM minute) AS minute_consumed
            """;

    private final JdbcTemplate jdbcTemplate;

    public RagRequestLimitRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public LimitDecision consume(
            UUID userId,
            Instant dayStart,
            int dayLimit,
            Instant minuteStart,
            int minuteLimit) {
        LimitDecision decision = jdbcTemplate.queryForObject(
                CONSUME_BOTH_SQL,
                (resultSet, rowNum) -> new LimitDecision(
                        resultSet.getInt("day_consumed") > 0,
                        resultSet.getInt("minute_consumed") > 0),
                userId,
                OffsetDateTime.ofInstant(dayStart, ZoneOffset.UTC),
                dayLimit,
                userId,
                OffsetDateTime.ofInstant(minuteStart, ZoneOffset.UTC),
                minuteLimit);
        return decision == null ? new LimitDecision(false, false) : decision;
    }

    public record LimitDecision(boolean dayAllowed, boolean minuteAllowed) {
    }
}
