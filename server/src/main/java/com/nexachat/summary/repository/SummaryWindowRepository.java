package com.nexachat.summary.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.model.SummaryReadContext;
import com.nexachat.summary.model.SummaryWindow;
@Repository
@Profile("!test")
public class SummaryWindowRepository {

    private static final int MAX_MESSAGES = 500;
    private static final int MAX_MESSAGE_CHARACTERS = 1_000;

    private static final String SELECT_MESSAGES = """
            SELECT m.id, m.seq, m.sender_id, u.display_name AS sender_name,
                   m.content, m.created_at, m.edited_at
            FROM messages m
            JOIN users u ON u.id = m.sender_id
            WHERE m.conversation_id = ?
              AND u.deleted_at IS NULL
              AND m.type = 'TEXT'
              AND NOT m.peer_suppressed
              AND m.deleted_at IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > statement_timestamp())
              AND m.encryption IS NULL
              AND m.content IS NOT NULL
              AND btrim(m.content) <> ''
              AND NOT EXISTS (
                  SELECT 1 FROM message_attachments a WHERE a.message_id = m.id
              )
            """;

    private static final RowMapper<SummaryMessage> MESSAGE_MAPPER = (rs, rowNum) -> {
        Timestamp editedAt = rs.getTimestamp("edited_at");
        return new SummaryMessage(
                rs.getObject("id", UUID.class),
                rs.getLong("seq"),
                rs.getObject("sender_id", UUID.class),
                rs.getString("sender_name"),
                truncate(rs.getString("content")),
                rs.getTimestamp("created_at").toInstant(),
                editedAt == null ? null : editedAt.toInstant());
    };

    private final JdbcTemplate jdbcTemplate;

    public SummaryWindowRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean lockConversation(UUID conversationId) {
        return !jdbcTemplate.queryForList("SELECT id FROM conversations WHERE id = ? FOR SHARE",
                UUID.class, conversationId).isEmpty();
    }

    public boolean requesterIsActive(UUID userId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE id = ? AND deleted_at IS NULL)",
                Boolean.class, userId));
    }

    public Optional<WindowAccess> currentAccess(UUID conversationId, UUID userId, boolean lockMembership) {
        String sql = """
                SELECT member.joined_at, conversation.e2ee_enabled
                FROM conversation_members member
                JOIN conversations conversation ON conversation.id = member.conversation_id
                JOIN users requester ON requester.id = member.user_id AND requester.deleted_at IS NULL
                WHERE member.conversation_id = ? AND member.user_id = ?
                """ + (lockMembership ? " FOR SHARE OF member" : "");
        return jdbcTemplate.query(sql, (rs, rowNum) -> new WindowAccess(
                rs.getTimestamp("joined_at").toInstant(), rs.getBoolean("e2ee_enabled")),
                conversationId, userId).stream().findFirst();
    }

    public boolean sourcesUnchanged(UUID userId, SummaryReadContext context) {
        SummaryWindow window = context.window();
        List<SummaryMessage> input = window.messages();
        if (input.isEmpty()) {
            return true;
        }
        String placeholders = String.join(", ", Collections.nCopies(input.size(), "?"));
        String sql = SELECT_MESSAGES + " AND m.id IN (" + placeholders + ")" + """
                AND m.created_at >= ?
                AND EXISTS (
                    SELECT 1
                    FROM conversation_members member
                    JOIN conversations conversation ON conversation.id = member.conversation_id
                    JOIN users requester ON requester.id = member.user_id AND requester.deleted_at IS NULL
                    WHERE member.conversation_id = m.conversation_id AND member.user_id = ?
                      AND member.joined_at = ? AND NOT conversation.e2ee_enabled
                )
                ORDER BY m.seq
                """;
        OffsetDateTime admittedFrom = OffsetDateTime.ofInstant(context.admittedFrom(), ZoneOffset.UTC);
        List<Object> args = new ArrayList<>();
        args.add(window.conversationId());
        input.forEach(message -> args.add(message.id()));
        args.add(admittedFrom);
        args.add(userId);
        args.add(admittedFrom);
        return jdbcTemplate.query(sql, MESSAGE_MAPPER, args.toArray()).equals(input);
    }

    public record WindowAccess(Instant admittedFrom, boolean e2eeEnabled) {
    }

    public List<SummaryMessage> findWindow(
            UUID conversationId,
            SummaryRequest request,
            Long afterSeq,
            Instant fromInclusive,
            Instant toExclusive,
            Instant admittedFrom) {
        StringBuilder sql = new StringBuilder(SELECT_MESSAGES);
        List<Object> parameters = new ArrayList<>();
        parameters.add(conversationId);
        // A member summarises only what they could read: nothing from before their admission.
        sql.append(" AND m.created_at >= ?");
        parameters.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        if (afterSeq != null) {
            sql.append(" AND m.seq > ?");
            parameters.add(afterSeq);
        }
        if (fromInclusive != null) {
            sql.append(" AND m.created_at >= ? AND m.created_at < ?");
            parameters.add(OffsetDateTime.ofInstant(fromInclusive, ZoneOffset.UTC));
            parameters.add(OffsetDateTime.ofInstant(toExclusive, ZoneOffset.UTC));
        }
        sql.append(" ORDER BY m.seq DESC LIMIT ?");
        parameters.add(limit(request));

        List<SummaryMessage> newestFirst = jdbcTemplate.query(
                sql.toString(), MESSAGE_MAPPER, parameters.toArray());
        Collections.reverse(newestFirst);
        return List.copyOf(newestFirst);
    }

    private static int limit(SummaryRequest request) {
        return switch (request.scope()) {
            case LAST_N -> Math.min(request.limit(), MAX_MESSAGES);
            case UNREAD, TODAY -> MAX_MESSAGES;
        };
    }

    private static String truncate(String text) {
        int codePoints = text.codePointCount(0, text.length());
        if (codePoints <= MAX_MESSAGE_CHARACTERS) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, MAX_MESSAGE_CHARACTERS));
    }
}
