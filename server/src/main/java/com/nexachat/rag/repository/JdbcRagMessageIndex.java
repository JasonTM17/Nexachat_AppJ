package com.nexachat.rag.repository;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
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
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.RagMessageText;
import com.nexachat.rag.support.VectorCodec;
@Repository
@Profile("!test")
public class JdbcRagMessageIndex implements RagMessageIndex {

    private static final String MESSAGE_COLUMNS = """
            m.id, m.conversation_id, m.seq, m.sender_id, u.display_name AS sender_name, m.type, m.content,
            m.created_at, m.edited_at, m.reply_to_id, att.att_names
            """;

    private static final String ATTACHMENT_LATERAL = """
            LEFT JOIN LATERAL (
                SELECT STRING_AGG(
                           CASE WHEN btrim(COALESCE(a.original_name, '')) <> '' THEN a.original_name ELSE a.mime_type END,
                           ', ' ORDER BY a.created_at ASC, a.id ASC
                       ) AS att_names
                FROM message_attachments a
                WHERE a.message_id = m.id
            ) att ON TRUE
            """;

    private static final String ELIGIBLE_TYPE_AND_PAYLOAD = """
              AND m.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
              AND NOT m.peer_suppressed
              AND m.deleted_at IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > now())
              AND m.encryption IS NULL
              AND (
                  (m.content IS NOT NULL AND btrim(m.content) <> '')
                  OR m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                  OR att.att_names IS NOT NULL
              )
            """;

    private static final String SEARCHABLE_MEDIA_SQL = """
            (
                CASE
                    WHEN m.type = 'IMAGE' THEN ' anh hinh photo image'
                    WHEN m.type = 'VIDEO' THEN ' video clip'
                    WHEN m.type = 'AUDIO' THEN ' ghi am thoai audio voice'
                    WHEN m.type = 'FILE' THEN ' tep file tai lieu'
                    ELSE ''
                END
                || CASE
                    WHEN m.content LIKE 'nexachat:sticker:v1 %' THEN ' nhan dan sticker'
                    WHEN m.content LIKE 'nexachat:loc:v1 %' THEN ' vi tri location dia diem'
                    WHEN m.content LIKE E'nexachat:contact:v1\\n%' THEN ' danh ba contact'
                    ELSE ''
                END
                || COALESCE(' ' || NULLIF(att.att_names, ''), '')
            )""";

    private static final String SEARCHABLE_TEXT_SQL =
            "(COALESCE(m.content, '') || " + SEARCHABLE_MEDIA_SQL + ")";

    private static final String ELIGIBLE_MESSAGE_FILTER = """
              AND u.deleted_at IS NULL
              AND m.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
              AND NOT m.peer_suppressed
              AND m.deleted_at IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > now())
              AND m.encryption IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM conversation_ai_opt_outs o
                  WHERE o.conversation_id = m.conversation_id
                    AND o.user_id = m.sender_id
              )
            """;

    private static final String RAG_MEDIA_SCOPE_PREDICATE = """
              AND m.deleted_at IS NULL
              AND m.encryption IS NULL
              AND (
                  m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                  OR m.content LIKE 'nexachat:sticker:v1 %'
                  OR m.content LIKE 'nexachat:loc:v1 %'
                  OR m.content LIKE E'nexachat:contact:v1\\n%'
              )
            """;

    private static final String MESSAGE_WHERE = """
            FROM messages m
            JOIN users u ON u.id = m.sender_id
            """ + ATTACHMENT_LATERAL + """
            WHERE m.conversation_id = ?
              AND u.deleted_at IS NULL
            """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
              AND NOT EXISTS (
                  SELECT 1 FROM conversation_ai_opt_outs o
                  WHERE o.conversation_id = m.conversation_id
                    AND o.user_id = m.sender_id
              )
            """;

    private static final String OPTED_OUT_MESSAGE_WHERE = """
            FROM messages m
            JOIN users u ON u.id = m.sender_id
            """ + ATTACHMENT_LATERAL + """
            WHERE m.conversation_id = ?
              AND u.deleted_at IS NULL
            """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
              AND EXISTS (
                  SELECT 1 FROM conversation_ai_opt_outs o
                  WHERE o.conversation_id = m.conversation_id
                    AND o.user_id = m.sender_id
              )
            """;

    private static final RowMapper<RagMessage> MESSAGE_MAPPER = (rs, rowNum) -> {
        Timestamp editedAt = rs.getTimestamp("edited_at");
        String formatted = RagMessageText.format(
                rs.getString("type"),
                rs.getString("content"),
                rs.getString("att_names"));
        return new RagMessage(
                rs.getObject("id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getLong("seq"),
                rs.getObject("sender_id", UUID.class),
                rs.getString("sender_name"),
                formatted,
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
        SqlQuery query = buildLexicalCandidatesQuery(conversationId, senderId, terms, limit, admittedFrom);
        return List.copyOf(jdbcTemplate.query(
                query.sql(), MESSAGE_MAPPER, query.params().toArray()));
    }

    /**
     * Builds the lexical candidate query. Terms longer than two characters are matched
     * against {@code public.f_unaccent(m.content)} in an index-aligned branch served by
     * the V8 composite trigram GIN index {@code idx_msg_conv_content_trgm}, and against
     * the media/attachment metadata in separate branches.
     *
     * <p>Short (&lt;= 2 chars) terms cannot use pg_trgm, so matching them in SQL requires
     * a word-boundary regex scan over every eligible message in the conversation. When at
     * least one longer term exists, those short tokens are left to the hybrid FTS query
     * (which indexes every term) and to the Java ranker, keeping the lexical candidate
     * query index-bounded. A query whose terms are all short (plus blank-term fallback)
     * still uses the regex/substring branch because it has no indexable term at all.
     */
    public static SqlQuery buildLexicalCandidatesQuery(
            UUID conversationId, UUID senderId, List<String> terms, int limit, Instant admittedFrom) {
        List<String> longTerms = new ArrayList<>();
        List<String> shortTerms = new ArrayList<>();
        List<String> blankTerms = new ArrayList<>();
        for (String term : terms) {
            String rawTerm = term == null ? "" : term.strip();
            if (rawTerm.isEmpty()) {
                blankTerms.add(term == null ? "" : term);
            } else if (rawTerm.length() <= 2) {
                shortTerms.add(rawTerm);
            } else {
                longTerms.add(term);
            }
        }

        List<Object> parameters = new ArrayList<>();
        StringBuilder sql = new StringBuilder("WITH candidates AS (\n");
        boolean hasBranch = false;
        if (!longTerms.isEmpty()) {
            // Content branch: expression matches idx_msg_conv_content_trgm exactly.
            sql.append("""
                    SELECT m.id, m.seq
                    FROM messages m
                    JOIN users u ON u.id = m.sender_id
                    """);
            appendScopeFilters(sql, parameters, conversationId, admittedFrom, senderId);
            sql.append(ELIGIBLE_MESSAGE_FILTER);
            sql.append("""
                      AND m.content IS NOT NULL
                      AND btrim(m.content) <> ''
                    """);
            appendLongTermPredicates(sql, parameters, "public.f_unaccent(m.content)", longTerms);
            hasBranch = true;

            // Media/structured branch: same predicate shape as idx_messages_rag_media_scope.
            sql.append("""
                    UNION
                    SELECT m.id, m.seq
                    FROM messages m
                    JOIN users u ON u.id = m.sender_id
                    """).append(ATTACHMENT_LATERAL);
            appendScopeFilters(sql, parameters, conversationId, admittedFrom, senderId);
            sql.append(RAG_MEDIA_SCOPE_PREDICATE);
            sql.append(ELIGIBLE_MESSAGE_FILTER);
            sql.append("""
                      AND (
                          (m.content IS NOT NULL AND btrim(m.content) <> '')
                          OR m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                          OR att.att_names IS NOT NULL
                      )
                    """);
            appendLongTermPredicates(sql, parameters, "public.f_unaccent(" + SEARCHABLE_MEDIA_SQL + ")", longTerms);

            // Attachment-bearing TEXT rows: scope messages to the conversation first so
            // the attachment lookup never scans every attachment in the database.
            sql.append("""
                    UNION
                    SELECT m.id, m.seq
                    FROM messages m
                    JOIN users u ON u.id = m.sender_id
                    """).append(ATTACHMENT_LATERAL);
            appendScopeFilters(sql, parameters, conversationId, admittedFrom, senderId);
            sql.append("""
                      AND m.type = 'TEXT'
                      AND EXISTS (
                          SELECT 1 FROM message_attachments linked
                          WHERE linked.message_id = m.id
                      )
                    """).append(ELIGIBLE_MESSAGE_FILTER);
            appendLongTermPredicates(sql, parameters, "public.f_unaccent(" + SEARCHABLE_MEDIA_SQL + ")", longTerms);
        }

        // Only pay for the unindexed short-term scan when no indexed long-term branch
        // exists. With long terms present, hybrid FTS still searches every term.
        List<String> scannedShortTerms = longTerms.isEmpty() ? shortTerms : List.of();
        if (!scannedShortTerms.isEmpty() || !blankTerms.isEmpty()) {
            if (hasBranch) {
                sql.append("UNION\n");
            }
            sql.append("""
                    SELECT m.id, m.seq
                    FROM messages m
                    JOIN users u ON u.id = m.sender_id
                    """).append(ATTACHMENT_LATERAL);
            appendScopeFilters(sql, parameters, conversationId, admittedFrom, senderId);
            sql.append(ELIGIBLE_MESSAGE_FILTER);
            sql.append("""
                      AND (
                          (m.content IS NOT NULL AND btrim(m.content) <> '')
                          OR m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                          OR att.att_names IS NOT NULL
                      )
                      AND (
                    """);
            boolean firstCondition = true;
            for (String shortTerm : scannedShortTerms) {
                if (!firstCondition) {
                    sql.append("      OR ");
                } else {
                    sql.append("      ");
                    firstCondition = false;
                }
                sql.append("public.f_unaccent(").append(SEARCHABLE_TEXT_SQL)
                        .append(") ~* ('\\y' || public.f_unaccent(?) || '\\y')\n");
                parameters.add(escapeRegex(shortTerm));
            }
            for (String blankTerm : blankTerms) {
                if (!firstCondition) {
                    sql.append("      OR ");
                } else {
                    sql.append("      ");
                    firstCondition = false;
                }
                sql.append("public.f_unaccent(").append(SEARCHABLE_TEXT_SQL)
                        .append(") ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)\n");
                parameters.add(escapeLike(blankTerm));
            }
            sql.append("  )\n");
            hasBranch = true;
        }

        if (!hasBranch) {
            // Defensive: terms was non-empty, so this is unreachable, but keep the SQL valid.
            sql.append("SELECT NULL::uuid AS id, NULL::bigint AS seq WHERE FALSE\n");
        }
        sql.append("""
                )
                SELECT m.id, m.conversation_id, m.seq, m.sender_id, u.display_name AS sender_name, m.type, m.content,
                       m.created_at, m.edited_at, m.reply_to_id, att.att_names
                FROM (
                    SELECT id, seq FROM candidates ORDER BY seq DESC LIMIT ?
                ) picked
                JOIN messages m ON m.id = picked.id
                JOIN users u ON u.id = m.sender_id
                """).append(ATTACHMENT_LATERAL).append("""
                ORDER BY picked.seq DESC
                """);
        parameters.add(Math.max(1, limit));
        return new SqlQuery(sql.toString(), List.copyOf(parameters));
    }

    private static void appendScopeFilters(
            StringBuilder sql, List<Object> parameters, UUID conversationId, Instant admittedFrom, UUID senderId) {
        sql.append("WHERE m.conversation_id = ?\n");
        parameters.add(conversationId);
        if (admittedFrom != null) {
            sql.append("  AND m.created_at >= ?\n");
            parameters.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        if (senderId != null) {
            sql.append("  AND m.sender_id = ?\n");
            parameters.add(senderId);
        }
    }

    private static void appendLongTermPredicates(
            StringBuilder sql, List<Object> parameters, String expression, List<String> terms) {
        sql.append("  AND (\n");
        for (int index = 0; index < terms.size(); index++) {
            sql.append(index == 0 ? "      " : "      OR ");
            sql.append(expression)
                    .append(" ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)\n");
            parameters.add(escapeLike(terms.get(index)));
        }
        sql.append("  )\n");
    }

    public record SqlQuery(String sql, List<Object> params) {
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
        // Limiting before partial-name matching can make two speakers appear unique.
        // Stop at the second match, when the caller already knows to ask for clarification.
        return jdbcTemplate.query(candidatesSql.toString(), rows -> {
            List<UUID> matched = new ArrayList<>(2);
            while (matched.size() < 2 && rows.next()) {
                if (AskSpeakerLookup.matchesSpeakerName(rows.getString(2), displayName)) {
                    matched.add(rows.getObject(1, UUID.class));
                }
            }
            return List.copyOf(matched);
        }, candidateParams.toArray());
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

    /**
     * Opt-out rows are keyed by conversation, so a conversation without any
     * {@code conversation_ai_opt_outs} row can never match the opted-out author
     * predicates. This primary-key prefix probe replaces a full message scan with
     * identical results.
     */
    private boolean hasConversationOptOuts(UUID conversationId) {
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM conversation_ai_opt_outs WHERE conversation_id = ?)",
                Boolean.class, conversationId);
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public boolean hasOptedOutLexicalCandidates(UUID conversationId, List<String> terms, Instant admittedFrom) {
        if (terms == null || terms.isEmpty()) {
            return false;
        }
        if (!hasConversationOptOuts(conversationId)) {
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
                sql.append("public.f_unaccent(").append(SEARCHABLE_TEXT_SQL).append(") ~* ('\\y' || public.f_unaccent(?) || '\\y')");
                parameters.add(escapeRegex(rawTerm));
            } else {
                sql.append("public.f_unaccent(").append(SEARCHABLE_TEXT_SQL).append(") ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)");
                parameters.add(escapeLike(terms.get(index)));
            }
        }
        sql.append("))");
        Boolean exists = jdbcTemplate.queryForObject(sql.toString(), Boolean.class, parameters.toArray());
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public boolean hasOptedOutMessages(UUID conversationId, Instant admittedFrom) {
        if (!hasConversationOptOuts(conversationId)) {
            return false;
        }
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
                       u.display_name AS sender_name, m.type, m.content,
                       m.created_at, m.edited_at, m.reply_to_id, att.att_names
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN message_embeddings e ON e.message_id = m.id AND e.model = ?
                """ + ATTACHMENT_LATERAL + """
                WHERE u.deleted_at IS NULL
                  AND NOT c.e2ee_enabled
                """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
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
                       u.display_name AS sender_name, m.type, m.content,
                       m.created_at, m.edited_at, m.reply_to_id, att.att_names
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN message_embeddings e ON e.message_id = m.id AND e.model = ?
                """ + ATTACHMENT_LATERAL + """
                WHERE u.deleted_at IS NULL
                  AND NOT c.e2ee_enabled
                """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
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
    public List<RagMessage> findUnindexedSince(
            String model, Instant floorCreatedAt, Instant cursorCreatedAt, UUID cursorId, int limit) {
        if (floorCreatedAt == null) {
            return List.of();
        }
        boolean hasCursor = cursorCreatedAt != null && cursorId != null;
        String sql = """
                SELECT m.id, m.conversation_id, m.seq, m.sender_id,
                       u.display_name AS sender_name, m.type, m.content,
                       m.created_at, m.edited_at, m.reply_to_id, att.att_names
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN message_embeddings e ON e.message_id = m.id AND e.model = ?
                """ + ATTACHMENT_LATERAL + """
                WHERE u.deleted_at IS NULL
                  AND NOT c.e2ee_enabled
                """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
                  AND e.message_id IS NULL
                  AND m.created_at >= ?
                """ + (hasCursor ? "  AND (m.created_at, m.id) < (?, ?)\n" : "") + """
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id
                        AND o.user_id = m.sender_id
                  )
                ORDER BY m.created_at DESC, m.id DESC
                LIMIT ?
                """;
        List<Object> parameters = new ArrayList<>();
        parameters.add(model);
        parameters.add(OffsetDateTime.ofInstant(floorCreatedAt, ZoneOffset.UTC));
        if (hasCursor) {
            parameters.add(OffsetDateTime.ofInstant(cursorCreatedAt, ZoneOffset.UTC));
            parameters.add(cursorId);
        }
        parameters.add(Math.max(1, limit));
        return List.copyOf(jdbcTemplate.query(sql, MESSAGE_MAPPER, parameters.toArray()));
    }

    @Override
    public List<RagMessage> findUnindexedEditedSince(
            String model, Instant floorEditedAt, Instant cursorEditedAt, UUID cursorId, int limit) {
        if (floorEditedAt == null) {
            return List.of();
        }
        boolean hasCursor = cursorEditedAt != null && cursorId != null;
        String sql = """
                SELECT m.id, m.conversation_id, m.seq, m.sender_id,
                       u.display_name AS sender_name, m.type, m.content,
                       m.created_at, m.edited_at, m.reply_to_id, att.att_names
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN message_embeddings e ON e.message_id = m.id AND e.model = ?
                """ + ATTACHMENT_LATERAL + """
                WHERE u.deleted_at IS NULL
                  AND NOT c.e2ee_enabled
                """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
                  AND e.message_id IS NULL
                  AND m.edited_at IS NOT NULL
                  AND m.edited_at >= ?
                """ + (hasCursor ? "  AND (m.edited_at, m.id) < (?, ?)\n" : "") + """
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id
                        AND o.user_id = m.sender_id
                  )
                ORDER BY m.edited_at DESC, m.id DESC
                LIMIT ?
                """;
        List<Object> parameters = new ArrayList<>();
        parameters.add(model);
        parameters.add(OffsetDateTime.ofInstant(floorEditedAt, ZoneOffset.UTC));
        if (hasCursor) {
            parameters.add(OffsetDateTime.ofInstant(cursorEditedAt, ZoneOffset.UTC));
            parameters.add(cursorId);
        }
        parameters.add(Math.max(1, limit));
        return List.copyOf(jdbcTemplate.query(sql, MESSAGE_MAPPER, parameters.toArray()));
    }

    @Override
    public RagBackfillState loadBackfillState(String model) {
        List<RagBackfillState> rows = jdbcTemplate.query("""
                SELECT active_kind, active_started_at, active_floor_at,
                       active_cursor_at, active_cursor_id,
                       high_water_at, edit_high_water_at, last_sweep_completed_at
                FROM rag_backfill_state
                WHERE model = ?
                """, (rs, rowNum) -> {
            String kind = rs.getString("active_kind");
            return new RagBackfillState(
                    kind == null ? null : RagBackfillState.Pass.valueOf(kind),
                    instantOrNull(rs.getTimestamp("active_started_at")),
                    instantOrNull(rs.getTimestamp("active_floor_at")),
                    instantOrNull(rs.getTimestamp("active_cursor_at")),
                    rs.getObject("active_cursor_id", UUID.class),
                    instantOrNull(rs.getTimestamp("high_water_at")),
                    instantOrNull(rs.getTimestamp("edit_high_water_at")),
                    instantOrNull(rs.getTimestamp("last_sweep_completed_at")));
        }, model);
        return rows.isEmpty() ? RagBackfillState.empty() : rows.getFirst();
    }

    @Override
    public void saveBackfillState(String model, RagBackfillState state) {
        RagBackfillState saved = state == null ? RagBackfillState.empty() : state;
        String sql = """
                INSERT INTO rag_backfill_state
                    (model, active_kind, active_started_at, active_floor_at,
                     active_cursor_at, active_cursor_id, high_water_at,
                     edit_high_water_at, last_sweep_completed_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now())
                ON CONFLICT (model) DO UPDATE SET
                    active_kind = EXCLUDED.active_kind,
                    active_started_at = EXCLUDED.active_started_at,
                    active_floor_at = EXCLUDED.active_floor_at,
                    active_cursor_at = EXCLUDED.active_cursor_at,
                    active_cursor_id = EXCLUDED.active_cursor_id,
                    high_water_at = EXCLUDED.high_water_at,
                    edit_high_water_at = EXCLUDED.edit_high_water_at,
                    last_sweep_completed_at = EXCLUDED.last_sweep_completed_at,
                    updated_at = now()
                """;
        jdbcTemplate.update(sql, statement -> {
            statement.setString(1, model);
            statement.setString(2, saved.activePass() == null ? null : saved.activePass().name());
            setInstant(statement, 3, saved.activeStartedAt());
            setInstant(statement, 4, saved.activeFloorAt());
            setInstant(statement, 5, saved.activeCursorAt());
            setUuid(statement, 6, saved.activeCursorId());
            setInstant(statement, 7, saved.highWaterAt());
            setInstant(statement, 8, saved.editHighWaterAt());
            setInstant(statement, 9, saved.lastSweepCompletedAt());
        });
    }

    private static void setInstant(PreparedStatement statement, int index, Instant instant)
            throws SQLException {
        if (instant == null) {
            statement.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE);
        } else {
            statement.setObject(index, OffsetDateTime.ofInstant(instant, ZoneOffset.UTC));
        }
    }

    private static void setUuid(PreparedStatement statement, int index, UUID value)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.OTHER);
        } else {
            statement.setObject(index, value);
        }
    }

    @Override
    public Map<UUID, String> loadMessageContentHashes(Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Map.of();
        }
        String sql = """
                SELECT m.id, m.type, m.content, m.edited_at, att.att_names FROM messages m
                JOIN users u ON u.id = m.sender_id
                """ + ATTACHMENT_LATERAL + """
                WHERE u.deleted_at IS NULL
                """ + ELIGIBLE_TYPE_AND_PAYLOAD + """
                  AND m.id = ANY(?)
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
                                        RagMessageText.format(
                                                rs.getString("type"),
                                                rs.getString("content"),
                                                rs.getString("att_names")))));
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
