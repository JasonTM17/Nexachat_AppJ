package com.nexachat.rag;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
@Profile("!test")
public class JdbcRagMessageIndex implements RagMessageIndex {

    private static final String MESSAGE_COLUMNS = """
            m.id, m.conversation_id, m.seq, m.sender_id, u.display_name AS sender_name, m.content,
            m.created_at, m.edited_at, m.reply_to_id
            """;

    private static final String MESSAGE_WHERE = """
            FROM messages m
            JOIN users u ON u.id = m.sender_id
            WHERE m.conversation_id = ?
              AND u.deleted_at IS NULL
              AND m.type = 'TEXT'
              AND NOT m.peer_suppressed
              AND m.deleted_at IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > now())
              AND m.content IS NOT NULL
              AND btrim(m.content) <> ''
              AND m.encryption IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM conversation_ai_opt_outs o
                  WHERE o.conversation_id = m.conversation_id
                    AND o.user_id = m.sender_id
              )
            """;

    private static final String OPTED_OUT_MESSAGE_WHERE = """
            FROM messages m
            JOIN users u ON u.id = m.sender_id
            WHERE m.conversation_id = ?
              AND u.deleted_at IS NULL
              AND m.type = 'TEXT'
              AND NOT m.peer_suppressed
              AND m.deleted_at IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > now())
              AND m.content IS NOT NULL
              AND btrim(m.content) <> ''
              AND m.encryption IS NULL
              AND EXISTS (
                  SELECT 1 FROM conversation_ai_opt_outs o
                  WHERE o.conversation_id = m.conversation_id
                    AND o.user_id = m.sender_id
              )
            """;

    private static final RowMapper<RagMessage> MESSAGE_MAPPER = (rs, rowNum) -> {
        Timestamp editedAt = rs.getTimestamp("edited_at");
        return new RagMessage(
                rs.getObject("id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getLong("seq"),
                rs.getObject("sender_id", UUID.class),
                rs.getString("sender_name"),
                rs.getString("content"),
                rs.getTimestamp("created_at").toInstant(),
                editedAt == null ? null : editedAt.toInstant(),
                rs.getObject("reply_to_id", UUID.class));
    };

    private final JdbcTemplate jdbcTemplate;

    public JdbcRagMessageIndex(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<RagMessage> recentMessages(UUID conversationId, int limit) {
        return recentMessagesBySpeaker(conversationId, null, limit, null);
    }

    @Override
    public List<RagMessage> recentMessagesBySpeaker(UUID conversationId, UUID senderId, int limit, Instant admittedFrom) {
        StringBuilder sql = new StringBuilder("SELECT " + MESSAGE_COLUMNS + MESSAGE_WHERE);
        List<Object> parameters = scopedMessageParameters(sql, conversationId, admittedFrom, senderId);
        sql.append(" ORDER BY m.seq DESC LIMIT ?");
        parameters.add(Math.max(1, limit));
        List<RagMessage> newestFirst = jdbcTemplate.query(sql.toString(), MESSAGE_MAPPER, parameters.toArray());
        List<RagMessage> ordered = new ArrayList<>(newestFirst);
        java.util.Collections.reverse(ordered);
        return List.copyOf(ordered);
    }

    @Override
    public List<RagMessage> lexicalCandidates(UUID conversationId, List<String> terms, int limit) {
        return lexicalCandidates(conversationId, terms, limit, null);
    }

    @Override
    public List<RagMessage> lexicalCandidates(
            UUID conversationId, List<String> terms, int limit, Instant admittedFrom) {
        return lexicalCandidatesBySpeaker(conversationId, null, terms, limit, admittedFrom);
    }

    @Override
    public List<RagMessage> lexicalCandidatesBySpeaker(
            UUID conversationId, UUID senderId, List<String> terms, int limit, Instant admittedFrom) {
        if (terms == null || terms.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("SELECT " + MESSAGE_COLUMNS + MESSAGE_WHERE);
        List<Object> parameters = scopedMessageParameters(sql, conversationId, admittedFrom, senderId);
        sql.append(" AND (");
        for (int index = 0; index < terms.size(); index++) {
            if (index > 0) {
                sql.append(" OR ");
            }
            String rawTerm = terms.get(index) == null ? "" : terms.get(index).strip();
            if (!rawTerm.isEmpty() && rawTerm.length() <= 2) {
                sql.append("public.f_unaccent(m.content) ~* ('\\y' || public.f_unaccent(?) || '\\y')");
                parameters.add(escapeRegex(rawTerm));
            } else {
                sql.append("public.f_unaccent(m.content) ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)");
                parameters.add(escapeLike(terms.get(index)));
            }
        }
        sql.append(") ORDER BY m.seq DESC LIMIT ?");
        parameters.add(Math.max(1, limit));
        return List.copyOf(jdbcTemplate.query(sql.toString(), MESSAGE_MAPPER, parameters.toArray()));
    }

    @Override
    public List<UUID> findEligibleSpeakerIds(UUID conversationId, Instant admittedFrom, String displayName) {
        StringBuilder sql = new StringBuilder("SELECT DISTINCT m.sender_id " + MESSAGE_WHERE);
        List<Object> parameters = scopedMessageParameters(sql, conversationId, admittedFrom, null);
        sql.append(" AND normalize(lower(btrim(u.display_name)), NFC) = normalize(lower(btrim(?)), NFC) LIMIT 2");
        parameters.add(displayName);
        List<UUID> exact = jdbcTemplate.query(
                sql.toString(), (row, number) -> row.getObject(1, UUID.class), parameters.toArray());
        if (!exact.isEmpty() || displayName == null || displayName.trim().length() < 2) {
            return exact;
        }
        StringBuilder candidatesSql = new StringBuilder("SELECT DISTINCT m.sender_id, u.display_name " + MESSAGE_WHERE);
        List<Object> candidateParams = scopedMessageParameters(candidatesSql, conversationId, admittedFrom, null);
        candidatesSql.append(" LIMIT 50");
        List<Map.Entry<UUID, String>> speakers = jdbcTemplate.query(
                candidatesSql.toString(),
                (row, number) -> Map.entry(row.getObject(1, UUID.class), row.getString(2)),
                candidateParams.toArray());
        List<UUID> matched = new ArrayList<>(2);
        for (Map.Entry<UUID, String> entry : speakers) {
            if (AskSpeakerLookup.matchesSpeakerName(entry.getValue(), displayName)) {
                matched.add(entry.getKey());
                if (matched.size() >= 2) {
                    break;
                }
            }
        }
        return List.copyOf(matched);
    }

    private static List<Object> scopedMessageParameters(
            StringBuilder sql, UUID conversationId, Instant admittedFrom, UUID senderId) {
        List<Object> parameters = new ArrayList<>();
        parameters.add(conversationId);
        if (admittedFrom != null) {
            sql.append(" AND m.created_at >= ?");
            parameters.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        if (senderId != null) {
            sql.append(" AND m.sender_id = ?");
            parameters.add(senderId);
        }
        return parameters;
    }

    @Override
    public List<RagMessage> messagesAroundSeq(
            UUID conversationId, long centerSeq, int radius, Instant admittedFrom) {
        int boundedRadius = Math.clamp(radius, 0, 20);
        StringBuilder beforeSql = new StringBuilder("SELECT " + MESSAGE_COLUMNS + MESSAGE_WHERE)
                .append(" AND m.seq <= ?");
        List<Object> beforeParams = new ArrayList<>();
        beforeParams.add(conversationId);
        beforeParams.add(centerSeq);
        if (admittedFrom != null) {
            beforeSql.append(" AND m.created_at >= ?");
            beforeParams.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        beforeSql.append(" ORDER BY m.seq DESC LIMIT ?");
        beforeParams.add(boundedRadius + 1);

        StringBuilder afterSql = new StringBuilder("SELECT " + MESSAGE_COLUMNS + MESSAGE_WHERE)
                .append(" AND m.seq > ?");
        List<Object> afterParams = new ArrayList<>();
        afterParams.add(conversationId);
        afterParams.add(centerSeq);
        if (admittedFrom != null) {
            afterSql.append(" AND m.created_at >= ?");
            afterParams.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        afterSql.append(" ORDER BY m.seq ASC LIMIT ?");
        afterParams.add(boundedRadius);

        String combinedSql = "SELECT * FROM ((" + beforeSql + ") UNION ALL (" + afterSql + ")) window_msgs ORDER BY seq ASC";
        List<Object> allParams = new ArrayList<>(beforeParams.size() + afterParams.size());
        allParams.addAll(beforeParams);
        allParams.addAll(afterParams);
        return List.copyOf(jdbcTemplate.query(combinedSql, MESSAGE_MAPPER, allParams.toArray()));
    }

    @Override
    public boolean hasOptedOutLexicalCandidates(UUID conversationId, List<String> terms, Instant admittedFrom) {
        if (terms == null || terms.isEmpty()) {
            return false;
        }
        StringBuilder sql = new StringBuilder("SELECT EXISTS (SELECT 1 " + OPTED_OUT_MESSAGE_WHERE);
        List<Object> parameters = new ArrayList<>();
        parameters.add(conversationId);
        if (admittedFrom != null) {
            sql.append(" AND m.created_at >= ?");
            parameters.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        sql.append(" AND (");
        for (int index = 0; index < terms.size(); index++) {
            if (index > 0) {
                sql.append(" OR ");
            }
            String rawTerm = terms.get(index) == null ? "" : terms.get(index).strip();
            if (!rawTerm.isEmpty() && rawTerm.length() <= 2) {
                sql.append("public.f_unaccent(m.content) ~* ('\\y' || public.f_unaccent(?) || '\\y')");
                parameters.add(escapeRegex(rawTerm));
            } else {
                sql.append("public.f_unaccent(m.content) ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)");
                parameters.add(escapeLike(terms.get(index)));
            }
        }
        sql.append("))");
        Boolean exists = jdbcTemplate.queryForObject(sql.toString(), Boolean.class, parameters.toArray());
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public boolean hasOptedOutMessages(UUID conversationId, Instant admittedFrom) {
        StringBuilder sql = new StringBuilder("SELECT EXISTS (SELECT 1 " + OPTED_OUT_MESSAGE_WHERE);
        List<Object> parameters = new ArrayList<>();
        parameters.add(conversationId);
        if (admittedFrom != null) {
            sql.append(" AND m.created_at >= ?");
            parameters.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        sql.append(")");
        Boolean exists = jdbcTemplate.queryForObject(sql.toString(), Boolean.class, parameters.toArray());
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public Map<UUID, float[]> loadVectors(String model, Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Map.of();
        }
        String sql = "SELECT message_id, vector, dim FROM message_embeddings"
                + " WHERE model = ? AND message_id = ANY(?)";
        Map<UUID, float[]> vectors = new HashMap<>();
        jdbcTemplate.query(sql, statement -> {
            statement.setString(1, model);
            statement.setArray(2, uuidArray(statement, messageIds));
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            UUID messageId = rs.getObject("message_id", UUID.class);
            int dim = rs.getInt("dim");
            vectors.put(messageId, VectorCodec.decode(rs.getBytes("vector"), dim));
        });
        return vectors;
    }

    @Override
    public Map<UUID, String> loadContentHashes(String model, Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Map.of();
        }
        String sql = "SELECT message_id, content_hash FROM message_embeddings"
                + " WHERE model = ? AND message_id = ANY(?)";
        Map<UUID, String> hashes = new HashMap<>();
        jdbcTemplate.query(sql, statement -> {
            statement.setString(1, model);
            statement.setArray(2, uuidArray(statement, messageIds));
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                hashes.put(rs.getObject("message_id", UUID.class), rs.getString("content_hash")));
        return hashes;
    }

    @Override
    public void saveVectors(String model, int dim, List<RagMessage> messages,
                            Map<UUID, float[]> vectors, Map<UUID, String> contentHashes) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        List<RagMessage> valid = messages.stream()
                .filter(m -> m != null && vectors.get(m.id()) != null && contentHashes.get(m.id()) != null)
                .toList();
        if (valid.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO message_embeddings
                    (message_id, conversation_id, model, dim, vector, content_hash, created_at)
                SELECT m.id, m.conversation_id, ?, ?, ?, ?, now()
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                WHERE m.id = ?
                  AND u.deleted_at IS NULL
                  AND m.deleted_at IS NULL
                  AND (m.expires_at IS NULL OR m.expires_at > now())
                  AND NOT m.peer_suppressed
                  AND m.encryption IS NULL
                  AND NOT c.e2ee_enabled
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id
                        AND o.user_id = m.sender_id
                  )
                ON CONFLICT (message_id, model) DO UPDATE SET
                    conversation_id = EXCLUDED.conversation_id,
                    model = EXCLUDED.model,
                    dim = EXCLUDED.dim,
                    vector = EXCLUDED.vector,
                    content_hash = EXCLUDED.content_hash,
                    created_at = EXCLUDED.created_at
                """;
        jdbcTemplate.batchUpdate(sql, valid, valid.size(), (statement, message) -> {
            float[] vector = vectors.get(message.id());
            String hash = contentHashes.get(message.id());
            statement.setString(1, model);
            statement.setInt(2, dim);
            statement.setBytes(3, VectorCodec.encode(vector));
            statement.setString(4, hash);
            statement.setObject(5, message.id());
        });
    }

    @Override
    public List<RagMessage> findUnindexed(String model, int limit) {
        String sql = """
                SELECT m.id, m.conversation_id, m.seq, m.sender_id,
                       u.display_name AS sender_name, m.content,
                       m.created_at, m.edited_at, m.reply_to_id
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN message_embeddings e ON e.message_id = m.id AND e.model = ?
                WHERE m.type = 'TEXT'
                  AND u.deleted_at IS NULL
                  AND NOT c.e2ee_enabled
                  AND NOT m.peer_suppressed
                  AND m.deleted_at IS NULL
                  AND (m.expires_at IS NULL OR m.expires_at > now())
                  AND m.content IS NOT NULL
                  AND btrim(m.content) <> ''
                  AND m.encryption IS NULL
                  AND e.message_id IS NULL
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id
                        AND o.user_id = m.sender_id
                  )
                ORDER BY m.created_at DESC, m.id DESC
                LIMIT ?
                """;
        return List.copyOf(jdbcTemplate.query(sql, MESSAGE_MAPPER, model, Math.max(1, limit)));
    }

    @Override
    public List<RagMessage> findUnindexedNext(
            String model, Instant cursorCreatedAt, UUID cursorId, int limit) {
        if (cursorCreatedAt == null || cursorId == null) {
            return findUnindexed(model, limit);
        }
        String sql = """
                SELECT m.id, m.conversation_id, m.seq, m.sender_id,
                       u.display_name AS sender_name, m.content,
                       m.created_at, m.edited_at, m.reply_to_id
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN message_embeddings e ON e.message_id = m.id AND e.model = ?
                WHERE m.type = 'TEXT'
                  AND u.deleted_at IS NULL
                  AND NOT c.e2ee_enabled
                  AND NOT m.peer_suppressed
                  AND m.deleted_at IS NULL
                  AND (m.expires_at IS NULL OR m.expires_at > now())
                  AND m.content IS NOT NULL
                  AND btrim(m.content) <> ''
                  AND m.encryption IS NULL
                  AND e.message_id IS NULL
                  AND (m.created_at, m.id) < (?, ?)
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id
                        AND o.user_id = m.sender_id
                  )
                ORDER BY m.created_at DESC, m.id DESC
                LIMIT ?
                """;
        return List.copyOf(jdbcTemplate.query(sql, MESSAGE_MAPPER, model,
                OffsetDateTime.ofInstant(cursorCreatedAt, ZoneOffset.UTC), cursorId, Math.max(1, limit)));
    }

    @Override
    public Map<UUID, String> loadMessageContentHashes(Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Map.of();
        }
        String sql = """
                SELECT m.id, m.content, m.edited_at FROM messages m
                JOIN users u ON u.id = m.sender_id
                WHERE u.deleted_at IS NULL
                  AND m.deleted_at IS NULL AND m.content IS NOT NULL
                  AND NOT m.peer_suppressed
                  AND (m.expires_at IS NULL OR m.expires_at > now())
                  AND m.encryption IS NULL AND m.id = ANY(?)
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id
                        AND o.user_id = m.sender_id
                  )
                """;
        Map<UUID, String> hashes = new HashMap<>();
        jdbcTemplate.query(sql, statement -> statement.setArray(1, uuidArray(statement, messageIds)),
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        hashes.put(rs.getObject("id", UUID.class),
                                RagHashes.messageContentHash(
                                        rs.getObject("id", UUID.class),
                                        instantOrNull(rs.getTimestamp("edited_at")),
                                        rs.getString("content"))));
        return hashes;
    }

    private static Instant instantOrNull(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    @Override
    public Set<UUID> excludedEmbeddingMessageIds(Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Set.of();
        }
        String sql = """
                SELECT m.id FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                WHERE m.id = ANY(?)
                  AND (
                      u.deleted_at IS NOT NULL
                      OR m.peer_suppressed
                      OR m.deleted_at IS NOT NULL
                      OR (m.expires_at IS NOT NULL AND m.expires_at <= now())
                      OR m.encryption IS NOT NULL
                      OR c.e2ee_enabled
                      OR EXISTS (
                          SELECT 1 FROM conversation_ai_opt_outs o
                          WHERE o.conversation_id = m.conversation_id
                            AND o.user_id = m.sender_id
                      )
                  )
                """;
        List<UUID> ids = jdbcTemplate.query(sql,
                statement -> statement.setArray(1, uuidArray(statement, messageIds)),
                (rs, rowNum) -> rs.getObject("id", UUID.class));
        return Set.copyOf(ids);
    }

    @Override
    public boolean hasMessagesBefore(UUID conversationId, Instant instant) {
        if (instant == null) {
            return false;
        }
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM messages WHERE conversation_id = ? AND created_at < ?)",
                Boolean.class, conversationId, OffsetDateTime.ofInstant(instant, ZoneOffset.UTC));
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public RagMessage findMessage(UUID conversationId, UUID messageId) {
        String sql = "SELECT " + MESSAGE_COLUMNS + MESSAGE_WHERE + " AND m.id = ?";
        List<RagMessage> messages = jdbcTemplate.query(
                sql, MESSAGE_MAPPER, conversationId, messageId);
        return messages.stream().findFirst().orElse(null);
    }

    @Override
    public void deleteEmbeddingsForMessage(UUID messageId) {
        if (messageId == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM message_embeddings WHERE message_id = ?", messageId);
    }

    private static java.sql.Array uuidArray(PreparedStatement statement, Collection<UUID> ids)
            throws SQLException {
        return statement.getConnection().createArrayOf("uuid", ids.toArray(UUID[]::new));
    }

    private static String escapeLike(String term) {
        return term.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private static String escapeRegex(String term) {
        StringBuilder out = new StringBuilder(term.length() + 4);
        for (int i = 0; i < term.length(); i++) {
            char c = term.charAt(i);
            if (".^$*+?()[]{}|\\".indexOf(c) >= 0) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }
}
