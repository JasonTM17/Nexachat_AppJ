package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.nexachat.rag.config.HardeningP8Properties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.ScoredMessage;
/**
 * Conversation-wide Postgres full-text search (GIN unaccent simple tsvector) +
 * vector Reciprocal Rank Fusion ({@code k = 60}) retriever for Phase 8.
 * Every CTE enforces E2EE, deleted-user, deleted/expired/suppressed message,
 * AI opt-out, and admission watermark isolation.
 */
@Component
public class HybridRagRetriever {

    private final JdbcTemplate jdbcTemplate;
    private final HardeningP8Properties properties;

    public HybridRagRetriever(JdbcTemplate jdbcTemplate, HardeningP8Properties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties == null ? new HardeningP8Properties() : properties;
    }

    @Autowired
    public HybridRagRetriever(
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            ObjectProvider<HardeningP8Properties> propertiesProvider) {
        this(
                jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null,
                propertiesProvider != null ? propertiesProvider.getIfAvailable(HardeningP8Properties::new)
                        : new HardeningP8Properties());
    }

    public boolean isEnabled() {
        return properties.getHybridFts().isEnabled();
    }

    /**
     * Queries Postgres FTS over all admitted, non-opted-out plain-text messages in
     * the conversation beyond the fixed 5,000-message recency window.
     */
    public List<ScoredMessage> retrieveFtsCandidates(
            UUID conversationId,
            UUID viewerId,
            List<String> terms,
            Instant admittedFrom,
            UUID senderId) {
        if (!isEnabled() || jdbcTemplate == null || conversationId == null) {
            return List.of();
        }
        String orTsQuery = buildSafeOrTsQuery(terms);
        if (orTsQuery.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(1, properties.getHybridFts().getCandidateLimit());
        SqlQuery query = buildFtsSqlQuery(conversationId, viewerId, orTsQuery, admittedFrom, senderId, limit);
        return List.copyOf(jdbcTemplate.query(
                query.sql(),
                (rs, rowNum) -> {
                    Timestamp editedAt = rs.getTimestamp("edited_at");
                    String formatted = RagMessageText.format(
                            rs.getString("type"),
                            rs.getString("content"),
                            rs.getString("att_names"));
                    RagMessage message = new RagMessage(
                            rs.getObject("id", UUID.class),
                            rs.getObject("conversation_id", UUID.class),
                            rs.getLong("seq"),
                            rs.getObject("sender_id", UUID.class),
                            rs.getString("sender_name"),
                            formatted,
                            rs.getTimestamp("created_at").toInstant(),
                            editedAt == null ? null : editedAt.toInstant(),
                            rs.getObject("reply_to_id", UUID.class));
                    double rankScore = Math.max(0.0, rs.getDouble("fts_rank"));
                    return new ScoredMessage(message, rankScore);
                },
                query.params().toArray()));
    }

    /**
     * Builds a sanitized {@code 't1 | t2 | ...'} Postgres tsquery expression from extracted terms.
     */
    public static String buildSafeOrTsQuery(List<String> terms) {
        if (terms == null || terms.isEmpty()) {
            return "";
        }
        Set<String> tokens = new LinkedHashSet<>();
        for (String term : terms) {
            if (term == null || term.isBlank()) {
                continue;
            }
            String folded = Normalizer.normalize(term, Normalizer.Form.NFD)
                    .replaceAll("\\p{M}+", "")
                    .replace('đ', 'd')
                    .replace('Đ', 'D')
                    .toLowerCase(Locale.ROOT);
            for (String piece : folded.split("[^\\p{L}\\p{N}]+")) {
                if (!piece.isBlank() && piece.length() <= 64) {
                    tokens.add(piece);
                }
            }
            if (tokens.size() >= 16) {
                break;
            }
        }
        return String.join(" | ", tokens);
    }

    private static final String FTS_SELECT_COLUMNS = """
            m.id, m.conversation_id, m.seq, m.sender_id,
            u.display_name AS sender_name, m.type, m.content, att.att_names,
            m.created_at, m.edited_at, m.reply_to_id""";

    private static final String FTS_RANK_SQL = """
            ts_rank_cd(to_tsvector('simple', public.f_unaccent(
                CASE WHEN m.type = 'TEXT' AND att.att_names IS NULL
                     THEN COALESCE(m.content, '')
                     ELSE COALESCE(m.content, '') || ' ' || att.media_search
                END
            )), q.query, 32) AS fts_rank""";

    private static final String FTS_MEDIA_LATERAL = """
            LEFT JOIN LATERAL (
                SELECT STRING_AGG(
                           CASE WHEN btrim(COALESCE(a.original_name, '')) <> '' THEN a.original_name ELSE a.mime_type END,
                           ', ' ORDER BY a.created_at ASC, a.id ASC
                       ) AS att_names,
                       (CASE
                           WHEN m.type = 'IMAGE' THEN 'anh hinh photo image'
                           WHEN m.type = 'VIDEO' THEN 'video clip'
                           WHEN m.type = 'AUDIO' THEN 'ghi am thoai audio voice'
                           WHEN m.type = 'FILE' THEN 'tep file tai lieu'
                           WHEN m.content LIKE 'nexachat:sticker:v1 %' THEN 'nhan dan sticker'
                           WHEN m.content LIKE 'nexachat:loc:v1 %' THEN 'vi tri location dia diem'
                           WHEN m.content LIKE E'nexachat:contact:v1\\n%' THEN 'danh ba contact'
                           ELSE ''
                       END || COALESCE(' ' || STRING_AGG(
                           CASE WHEN btrim(COALESCE(a.original_name, '')) <> '' THEN a.original_name ELSE a.mime_type END,
                           ' ' ORDER BY a.created_at ASC, a.id ASC
                       ), '')) AS media_search
                FROM message_attachments a
                WHERE a.message_id = m.id
            ) att ON TRUE""";

    private static final String FTS_ELIGIBILITY_TAIL = """
              AND (s.member_joined_at IS NULL OR m.created_at >= s.member_joined_at)
              AND NOT EXISTS (
                  SELECT 1 FROM conversation_ai_opt_outs o
                  WHERE o.conversation_id = m.conversation_id
                    AND o.user_id = m.sender_id
              )
            """;

    public static SqlQuery buildFtsSqlQuery(
            UUID conversationId,
            UUID viewerId,
            String tsQueryText,
            Instant admittedFrom,
            UUID senderId,
            int limit) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder();
        sql.append("""
                WITH q AS (
                    SELECT to_tsquery('simple', ?) AS query
                ),
                admitted_scope AS NOT MATERIALIZED (
                    SELECT c.id AS conversation_id,
                """);
        params.add(tsQueryText);
        if (viewerId != null) {
            sql.append("""
                           cm.joined_at AS member_joined_at
                    FROM conversations c
                    JOIN conversation_members cm ON cm.conversation_id = c.id AND cm.user_id = ?
                    WHERE c.id = ?
                      AND NOT c.e2ee_enabled
                """);
            params.add(viewerId);
            params.add(conversationId);
        } else {
            sql.append("""
                           CAST(NULL AS timestamptz) AS member_joined_at
                    FROM conversations c
                    WHERE c.id = ?
                      AND NOT c.e2ee_enabled
                """);
            params.add(conversationId);
        }
        // Content branch: the predicate matches the V61 partial GIN index expression
        // exactly (type = 'TEXT', content IS NOT NULL, deleted_at/encryption NULL), so
        // the planner can serve plain-text matches from idx_messages_rag_fts_simple_unaccent.
        sql.append("),\nfts_text AS (\n    SELECT ").append(FTS_SELECT_COLUMNS).append(",\n    ")
                .append(FTS_RANK_SQL).append("\n").append("""
                    FROM messages m
                    JOIN admitted_scope s ON s.conversation_id = m.conversation_id
                    JOIN users u ON u.id = m.sender_id
                    CROSS JOIN q
                """).append(FTS_MEDIA_LATERAL).append("\n").append("""
                    WHERE u.deleted_at IS NULL
                      AND m.type = 'TEXT'
                      AND NOT m.peer_suppressed
                      AND m.deleted_at IS NULL
                      AND (m.expires_at IS NULL OR m.expires_at > now())
                      AND m.encryption IS NULL
                      AND m.content IS NOT NULL
                      AND btrim(m.content) <> ''
                      AND to_tsvector('simple', public.f_unaccent(m.content)) @@ q.query
                """).append(FTS_ELIGIBILITY_TAIL);
        appendFtsBranchFilters(sql, params, admittedFrom, senderId);
        // Media/structured branch: non-TEXT rows and structured TEXT rows, restricted
        // by the same predicate shape as the V82 partial index idx_messages_rag_media_scope.
        // Attachment names still come from the lateral aggregate and are evaluated only
        // for rows that index returns.
        sql.append("),\nfts_media_indexed AS (\n    SELECT ").append(FTS_SELECT_COLUMNS).append(",\n    ")
                .append(FTS_RANK_SQL).append("\n").append("""
                    FROM messages m
                    JOIN admitted_scope s ON s.conversation_id = m.conversation_id
                    JOIN users u ON u.id = m.sender_id
                    CROSS JOIN q
                """).append(FTS_MEDIA_LATERAL).append("\n").append("""
                    WHERE u.deleted_at IS NULL
                      AND m.deleted_at IS NULL
                      AND m.encryption IS NULL
                      AND (
                          m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                          OR m.content LIKE 'nexachat:sticker:v1 %'
                          OR m.content LIKE 'nexachat:loc:v1 %'
                          OR m.content LIKE E'nexachat:contact:v1\\n%'
                      )
                      AND m.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                      AND NOT m.peer_suppressed
                      AND (m.expires_at IS NULL OR m.expires_at > now())
                      AND (
                          (m.content IS NOT NULL AND btrim(m.content) <> ''
                              AND to_tsvector('simple', public.f_unaccent(m.content)) @@ q.query)
                          OR (
                              att.media_search <> ''
                              AND to_tsvector('simple', public.f_unaccent(att.media_search)) @@ q.query
                          )
                      )
                """).append(FTS_ELIGIBILITY_TAIL);
        appendFtsBranchFilters(sql, params, admittedFrom, senderId);
        // Attachment-bearing TEXT rows (the existing GIN index covers TEXT content, while
        // attachment names/media keywords live in the lateral aggregate). The distinct
        // attachment message ids are scoped to the admitted conversation before the
        // DISTINCT so attachments of every other conversation are filtered out early.
        sql.append("),\nfts_media_attached AS (\n    SELECT ").append(FTS_SELECT_COLUMNS).append(",\n    ")
                .append(FTS_RANK_SQL).append("\n").append("""
                    FROM (
                        SELECT DISTINCT a.message_id
                        FROM message_attachments a
                        JOIN messages linked_message ON linked_message.id = a.message_id
                        JOIN admitted_scope linked_scope
                          ON linked_scope.conversation_id = linked_message.conversation_id
                    ) linked
                    JOIN messages m ON m.id = linked.message_id
                    JOIN admitted_scope s ON s.conversation_id = m.conversation_id
                    JOIN users u ON u.id = m.sender_id
                    CROSS JOIN q
                """).append(FTS_MEDIA_LATERAL).append("\n").append("""
                    WHERE m.type = 'TEXT'
                      AND u.deleted_at IS NULL
                      AND NOT m.peer_suppressed
                      AND m.deleted_at IS NULL
                      AND (m.expires_at IS NULL OR m.expires_at > now())
                      AND m.encryption IS NULL
                      AND (
                          (m.content IS NOT NULL AND btrim(m.content) <> ''
                              AND to_tsvector('simple', public.f_unaccent(m.content)) @@ q.query)
                          OR (
                              att.media_search <> ''
                              AND to_tsvector('simple', public.f_unaccent(att.media_search)) @@ q.query
                          )
                      )
                """).append(FTS_ELIGIBILITY_TAIL);
        appendFtsBranchFilters(sql, params, admittedFrom, senderId);
        sql.append("""
                ),
                fts_candidates AS (
                    SELECT * FROM (
                        SELECT * FROM fts_text
                        UNION
                        SELECT * FROM fts_media_indexed
                        UNION
                        SELECT * FROM fts_media_attached
                    ) unified_hits
                    ORDER BY fts_rank DESC, seq DESC
                    LIMIT ?
                )
                SELECT id, conversation_id, seq, sender_id, sender_name, type, content, att_names,
                       created_at, edited_at, reply_to_id, fts_rank
                FROM fts_candidates
                ORDER BY fts_rank DESC, seq ASC
                """);
        params.add(Math.max(1, limit));
        return new SqlQuery(sql.toString(), List.copyOf(params));
    }

    private static void appendFtsBranchFilters(
            StringBuilder sql, List<Object> params, Instant admittedFrom, UUID senderId) {
        if (admittedFrom != null) {
            sql.append("      AND m.created_at >= ?\n");
            params.add(OffsetDateTime.ofInstant(admittedFrom, ZoneOffset.UTC));
        }
        if (senderId != null) {
            sql.append("      AND m.sender_id = ?\n");
            params.add(senderId);
        }
    }

    /**
     * Fuses FTS candidates with existing lexical and vector rankings using Reciprocal
     * Rank Fusion ({@code 1 / (k + rank)}, normalized by max possible contribution).
     */
    public List<ScoredMessage> fuseHybrid(
            List<ScoredMessage> ftsRanked,
            List<ScoredMessage> lexicalRanked,
            List<ScoredMessage> vectorRanked) {
        List<ScoredMessage> activeFts = ftsRanked == null ? List.of() : ftsRanked;
        List<ScoredMessage> activeLex = lexicalRanked == null ? List.of() : lexicalRanked;
        List<ScoredMessage> activeVec = vectorRanked == null ? List.of() : vectorRanked;
        if (activeFts.isEmpty()) {
            return RagScorer.fuse(activeLex, activeVec, properties.getHybridFts().getRrfK());
        }
        // Merge FTS + trigram lexical rankings into one text signal (preserving best text rank)
        // when fused with vector similarity so exact keyword hits beyond 5k still compete fairly.
        Map<UUID, ScoredMessage> positiveTextMap = new LinkedHashMap<>();
        List<ScoredMessage> positiveFts = activeFts.stream().filter(s -> s.score() > 0.0).toList();
        List<ScoredMessage> positiveLex = activeLex.stream().filter(s -> s.score() > 0.0).toList();
        List<ScoredMessage> positiveVec = activeVec.stream().filter(s -> s.score() > 0.05).toList();

        positiveLex.forEach(s -> positiveTextMap.putIfAbsent(s.message().id(), s));
        positiveFts.forEach(s -> positiveTextMap.putIfAbsent(s.message().id(), s));
        positiveVec.forEach(s -> positiveTextMap.putIfAbsent(s.message().id(), s));
        if (positiveTextMap.isEmpty()) {
            return List.of();
        }

        int k = Math.max(1, properties.getHybridFts().getRrfK());
        int activeLists = (positiveFts.isEmpty() ? 0 : 1)
                + (positiveLex.isEmpty() ? 0 : 1)
                + (positiveVec.isEmpty() ? 0 : 1);
        double maxPossible = Math.max(1, Math.min(2, activeLists)) / (k + 1.0);
        if (activeLists == 3) {
            maxPossible = 3.0 / (k + 1.0);
        }

        Map<UUID, Integer> ftsRank = ranks(positiveFts);
        Map<UUID, Integer> lexRank = ranks(positiveLex);
        Map<UUID, Integer> vecRank = ranks(positiveVec);

        List<ScoredMessage> fused = new ArrayList<>(positiveTextMap.size());
        for (Map.Entry<UUID, ScoredMessage> entry : positiveTextMap.entrySet()) {
            UUID id = entry.getKey();
            double rrf = 0.0;
            Integer fRank = ftsRank.get(id);
            if (fRank != null) {
                rrf += 1.0 / (k + fRank);
            }
            Integer lRank = lexRank.get(id);
            if (lRank != null) {
                rrf += 1.0 / (k + lRank);
            }
            Integer vRank = vecRank.get(id);
            if (vRank != null) {
                rrf += 1.0 / (k + vRank);
            }
            if (rrf <= 0.0) {
                continue;
            }
            double normalized = Math.min(1.0, rrf / maxPossible);
            fused.add(new ScoredMessage(entry.getValue().message(), normalized));
        }
        fused.sort(Comparator.comparingDouble(ScoredMessage::score).reversed()
                .thenComparingLong(s -> s.message().seq()));
        return List.copyOf(fused);
    }

    private static Map<UUID, Integer> ranks(List<ScoredMessage> scored) {
        Map<UUID, Integer> ranks = new HashMap<>();
        for (int index = 0; index < scored.size(); index++) {
            ranks.putIfAbsent(scored.get(index).message().id(), index + 1);
        }
        return ranks;
    }

    public record SqlQuery(String sql, List<Object> params) {
    }
}
