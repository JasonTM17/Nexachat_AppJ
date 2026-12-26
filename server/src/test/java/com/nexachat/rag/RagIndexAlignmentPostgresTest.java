package com.nexachat.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.config.HardeningP8Properties;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.repository.JdbcRagMessageIndex;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.HybridRagRetriever;
import com.nexachat.summary.model.SummaryLanguage;
/**
 * Real-PostgreSQL evidence for the V82 RAG index/query alignment:
 * partial indexes exist, EXPLAIN uses the GIN/partial indexes on a large
 * conversation, and the rewritten FTS/lexical queries return exactly the same
 * rows (and FTS ranks) as the pre-rewrite reference SQL.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class RagIndexAlignmentPostgresTest {

    private PostgresTestDatabase database;
    private JdbcTemplate jdbc;

    private UUID viewerId;
    private UUID bobId;
    private UUID carolId;
    private UUID mainConversationId;
    private UUID cleanConversationId;
    private UUID expiryConversationId;

    private UUID contentEarlierId;
    private UUID contentLaterId;
    private UUID imageCaptionId;
    private UUID imageAttachmentOnlyId;
    private UUID imageNoAttachId;
    private UUID fileAttachmentId;
    private UUID videoCaptionId;
    private UUID stickerId;
    private UUID locationId;
    private UUID contactId;
    private UUID attachedTextId;
    private UUID deletedId;
    private UUID expiredInMainId;
    private UUID suppressedId;
    private UUID encryptedId;
    private UUID optedOutId;
    private UUID shortTermOnlyId;
    private Instant earliestEligibleExpiry;

    @BeforeAll
    public void setUpDatabase() {
        database = PostgresTestDatabase.create("rag-index-align");
        Flyway.configure()
                .dataSource(database.dataSource())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(database.dataSource());
        seed();
        jdbc.execute("ANALYZE users");
        jdbc.execute("ANALYZE conversations");
        jdbc.execute("ANALYZE conversation_members");
        // Flush the GIN pending lists created by the bulk synthetic seed (as autovacuum
        // does in production) so the planner cost model reflects a steady-state index.
        jdbc.execute("VACUUM (ANALYZE) messages");
        jdbc.execute("ANALYZE message_attachments");
        jdbc.execute("ANALYZE conversation_ai_opt_outs");
    }

    @AfterAll
    public void tearDownDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    public void v82IndexesExistAndRedundantTextOnlyExpiryIndexIsRemoved() {
        List<String> indexes = jdbc.queryForList("""
                SELECT indexname FROM pg_indexes
                WHERE schemaname = 'public' AND tablename = 'messages'
                  AND indexname IN (
                      'idx_messages_conv_expires_active',
                      'idx_messages_rag_media_scope',
                      'idx_messages_rag_fts_simple_unaccent',
                      'idx_msg_conv_content_trgm',
                      'idx_msg_ai_context_expiry'
                  )
                """, String.class);
        assertThat(indexes).containsExactlyInAnyOrder(
                "idx_messages_conv_expires_active",
                "idx_messages_rag_media_scope",
                "idx_messages_rag_fts_simple_unaccent",
                "idx_msg_conv_content_trgm");
    }

    @Test
    public void contextSnapshotUsesConversationExpiryIndexAndExcludesIneligibleRows() {
        RagQuestionCache cache = new RagQuestionCache(
                jdbc, new ObjectMapper(), new JdbcRagMessageIndex(jdbc), Clock.systemUTC(), new RagProperties());

        RagQuestionCache.ContextSnapshot snapshot = cache.contextSnapshot(expiryConversationId);
        assertThat(snapshot.expiresAt()).isEqualTo(earliestEligibleExpiry);
        assertThat(cache.contextSnapshot(cleanConversationId).expiresAt()).isNull();

        String plan = explain("EXPLAIN (ANALYZE, BUFFERS) " + RagQuestionCache.CONTEXT_SNAPSHOT_SQL,
                expiryConversationId);
        assertThat(plan).contains("idx_messages_conv_expires_active");
    }

    @Test
    public void ftsQueryUsesGinIndexesAndMatchesLegacyRowsRanksAndMediaMatches() {
        HybridRagRetriever retriever = new HybridRagRetriever(jdbc, new HardeningP8Properties());
        List<String> terms = List.of("kiểm", "kê", "kho", "hợp", "đồng");
        String tsQuery = HybridRagRetriever.buildSafeOrTsQuery(terms);

        HybridRagRetriever.SqlQuery query = HybridRagRetriever.buildFtsSqlQuery(
                mainConversationId, viewerId, tsQuery, null, null, 50);
        String plan = explain("EXPLAIN (ANALYZE, BUFFERS) " + query.sql(), query.params().toArray());
        assertThat(plan)
                .contains("idx_messages_rag_fts_simple_unaccent")
                .contains("idx_messages_rag_media_scope")
                .doesNotContain("Seq Scan on messages");

        List<ScoredMessage> actual = retriever.retrieveFtsCandidates(
                mainConversationId, viewerId, terms, null, null);
        List<LegacyFtsRow> legacy = legacyFts(tsQuery, 50);
        assertThat(actual).extracting(row -> row.message().id(), row -> row.score())
                .containsExactlyElementsOf(legacy.stream()
                        .map(row -> org.assertj.core.groups.Tuple.tuple(row.id(), row.rank()))
                        .toList());
        assertThat(actual).hasSize(legacy.size());
        assertThat(actual).extracting(row -> row.message().id())
                .contains(contentEarlierId, contentLaterId, imageCaptionId, imageAttachmentOnlyId,
                        imageNoAttachId, videoCaptionId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);

        // Media-only matches: attachment-name words (row content does not contain them).
        assertThat(ftsIds(retriever, List.of("bao")))
                .containsExactly(attachedTextId);
        assertThat(ftsIds(retriever, List.of("luong")))
                .contains(fileAttachmentId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);
        assertThat(ftsIds(retriever, List.of("image")))
                .contains(imageCaptionId, imageAttachmentOnlyId, imageNoAttachId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);
        assertThat(ftsIds(retriever, List.of("sticker")))
                .contains(stickerId);
        assertThat(ftsIds(retriever, List.of("vị trí", "location")))
                .contains(locationId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);
        assertThat(ftsIds(retriever, List.of("danh bạ", "contact")))
                .contains(contactId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);
    }

    @Test
    public void lexicalQueryUsesTrigramAndMediaIndexesAndMatchesLegacyRowsForLongShortAndMediaTerms() {
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        List<String> terms = List.of("kiem", "ke", "kho", "hop", "dong");

        // Short terms (<= 2 chars) keep the scan-based fallback only when no indexable
        // term exists. Prove the indexed plan with long-only terms and keep the legacy
        // equivalence checks for short-only, mixed, and media term variants.
        JdbcRagMessageIndex.SqlQuery query = JdbcRagMessageIndex.buildLexicalCandidatesQuery(
                mainConversationId, null, List.of("kiem", "kho", "hop", "dong"), 300, null);
        String plan = explain("EXPLAIN (ANALYZE, BUFFERS) " + query.sql(), query.params().toArray());
        assertThat(plan)
                .contains("idx_msg_conv_content_trgm")
                .contains("idx_messages_rag_media_scope");
        // On a small synthetic table PostgreSQL may seq-scan the final projection
        // join even though every candidate branch is indexed. Disable seq scans
        // for the plan probe to prove every message access has a usable index.
        String indexOnlyPlan = explainIndexOnly(query.sql(), query.params().toArray());
        assertThat(indexOnlyPlan)
                .contains("idx_msg_conv_content_trgm")
                .contains("idx_messages_rag_media_scope")
                .doesNotContain("Seq Scan on messages");

        List<UUID> actualIds = index.lexicalCandidates(mainConversationId, terms, 300).stream()
                .map(RagMessage::id).toList();
        assertThat(actualIds)
                .containsExactlyElementsOf(legacyLexicalIds(terms, 300))
                .contains(contentEarlierId, contentLaterId, imageCaptionId, imageAttachmentOnlyId,
                        imageNoAttachId, videoCaptionId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);

        for (List<String> variant : List.of(
                List.of("xlsx"),
                List.of("pdf"),
                List.of("image"),
                List.of("anh"),
                List.of("sticker"),
                List.of("vị trí", "location"),
                List.of("danh", "contact"),
                List.of("ke"),
                List.of("ai", "hopdong"))) {
            List<UUID> actual = index.lexicalCandidates(mainConversationId, variant, 300).stream()
                    .map(RagMessage::id).toList();
            assertThat(actual)
                    .as("lexical candidates for %s", variant)
                    .containsExactlyElementsOf(legacyLexicalIds(variant, 300));
        }
        assertThat(index.lexicalCandidates(mainConversationId, List.of("xlsx"), 10))
                .extracting(RagMessage::id)
                .containsExactly(fileAttachmentId);
        assertThat(index.lexicalCandidates(mainConversationId, List.of("pdf"), 10))
                .extracting(RagMessage::id)
                .contains(imageCaptionId, attachedTextId);
        assertThat(index.lexicalCandidates(mainConversationId, List.of("image"), 30))
                .extracting(RagMessage::id)
                .contains(imageCaptionId, imageAttachmentOnlyId, imageNoAttachId);
        assertThat(index.lexicalCandidates(mainConversationId, List.of("sticker"), 10))
                .extracting(RagMessage::id)
                .contains(stickerId);
        assertThat(index.lexicalCandidates(mainConversationId, List.of("danh", "contact"), 10))
                .extracting(RagMessage::id)
                .contains(contactId);
        assertThat(index.lexicalCandidates(mainConversationId, List.of("ke"), 300))
                .extracting(RagMessage::id)
                .contains(contentEarlierId, contentLaterId, imageAttachmentOnlyId)
                .doesNotContain(deletedId, expiredInMainId, suppressedId, encryptedId, optedOutId);

        JdbcRagMessageIndex.SqlQuery shortQuery = JdbcRagMessageIndex.buildLexicalCandidatesQuery(
                mainConversationId, null, List.of("ke"), 300, null);
        assertThat(shortQuery.sql())
                .contains("~*")
                .doesNotContain("public.f_unaccent(m.content) ILIKE");
    }

    @Test
    public void lexicalMixedTermsSkipShortTermScanWhileHybridFtsStillMatchesEveryTerm() {
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        HybridRagRetriever retriever = new HybridRagRetriever(jdbc, new HardeningP8Properties());

        // All-short query: regex fallback finds the row that only carries the 2-char token.
        assertThat(index.lexicalCandidates(mainConversationId, List.of("zu"), 300))
                .extracting(RagMessage::id)
                .contains(shortTermOnlyId);

        // Mixed query: the 2-char token is not evaluated by the SQL regex branch, so the
        // lexical candidate query stays index-aligned and does not scan the conversation.
        JdbcRagMessageIndex.SqlQuery mixed = JdbcRagMessageIndex.buildLexicalCandidatesQuery(
                mainConversationId, null, List.of("kiem", "zu"), 300, null);
        assertThat(mixed.sql()).doesNotContain("~*");
        List<UUID> lexicalIds = index.lexicalCandidates(mainConversationId, List.of("kiem", "zu"), 300)
                .stream().map(RagMessage::id).toList();
        assertThat(lexicalIds)
                .contains(contentEarlierId, contentLaterId)
                .doesNotContain(shortTermOnlyId);
        String plan = explain("EXPLAIN (ANALYZE, BUFFERS) " + mixed.sql(), mixed.params().toArray());
        assertThat(plan)
                .contains("idx_msg_conv_content_trgm")
                .doesNotContain("Seq Scan on messages m_");
        String indexOnlyPlan = explainIndexOnly(mixed.sql(), mixed.params().toArray());
        assertThat(indexOnlyPlan).doesNotContain("Seq Scan on messages m_");

        // Hybrid FTS searches every term (including <= 2 chars), so the same row remains
        // reachable as a retrieval candidate for the mixed question.
        assertThat(ftsIds(retriever, List.of("kiem", "zu")))
                .contains(shortTermOnlyId, contentEarlierId, contentLaterId);
    }

    @Test
    public void ftsMediaAttachedBranchScopesAttachmentsToTheAdmittedConversation() {
        HybridRagRetriever retriever = new HybridRagRetriever(jdbc, new HardeningP8Properties());
        // Same attachment-name keyword in two conversations: only the main conversation's
        // attachment-bearing TEXT row may be returned for the main conversation.
        UUID otherConversation = UUID.randomUUID();
        UUID otherMessage = UUID.randomUUID();
        UUID mainMessage = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO conversations (id, type, direct_key, created_by)
                VALUES (?, 'DIRECT', ?, ?)
                """, otherConversation, "w3-attached-other", viewerId);
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, created_at)
                VALUES (?, ?, ?, gen_random_uuid(), 'TEXT', 'Tài liệu ghi chú xa lạ', now())
                """, otherMessage, otherConversation, viewerId);
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, created_at)
                VALUES (?, ?, ?, gen_random_uuid(), 'TEXT', 'Tài liệu ghi chú gần', now())
                """, mainMessage, mainConversationId, viewerId);
        insertAttachment(otherMessage, viewerId, "w3/att-other", "unicorn attach.pdf",
                "application/pdf", "now()");
        insertAttachment(mainMessage, viewerId, "w3/att-main", "unicorn attach.pdf",
                "application/pdf", "now()");
        try {
            assertThat(ftsIds(retriever, List.of("unicorn")))
                    .containsExactly(mainMessage);
            assertThat(new JdbcRagMessageIndex(jdbc)
                    .lexicalCandidates(mainConversationId, List.of("unicorn"), 50))
                    .extracting(RagMessage::id)
                    .containsExactly(mainMessage);
            HybridRagRetriever.SqlQuery query = HybridRagRetriever.buildFtsSqlQuery(
                    mainConversationId, viewerId, "unicorn", null, null, 50);
            int attachmentsAt = query.sql().indexOf("FROM message_attachments a");
            int distinctAt = query.sql().indexOf("DISTINCT a.message_id");
            int scopeAt = query.sql().indexOf("JOIN admitted_scope linked_scope", distinctAt);
            assertThat(attachmentsAt).isPositive();
            assertThat(distinctAt).isGreaterThan(attachmentsAt);
            assertThat(scopeAt)
                    .as("attachment rows must be scoped to the admitted conversation before DISTINCT")
                    .isGreaterThan(distinctAt);
            String plan = explain("EXPLAIN (ANALYZE, BUFFERS) " + query.sql(), query.params().toArray());
            assertThat(plan)
                    .contains("idx_messages_rag_fts_simple_unaccent")
                    .contains("idx_messages_rag_media_scope");
        } finally {
            jdbc.update("DELETE FROM message_attachments WHERE message_id IN (?, ?)", otherMessage, mainMessage);
            jdbc.update("DELETE FROM messages WHERE id IN (?, ?)", otherMessage, mainMessage);
            jdbc.update("DELETE FROM conversations WHERE id = ?", otherConversation);
        }
    }

    @Test
    public void mixedQuestionStillRetrievesOldShortTermOnlyMessageThroughHybridFts() {
        JdbcRagMessageIndex jdbcIndex = new JdbcRagMessageIndex(jdbc);
        HybridRagRetriever retriever = new HybridRagRetriever(jdbc, new HardeningP8Properties());
        RagEmbeddingService embeddings = mock(RagEmbeddingService.class);
        when(embeddings.embedForRetrieval(any(), any(), any(), anyInt(), anyBoolean(), any()))
                .thenReturn(new RagEmbeddingService.RetrievalEmbeddings(
                        new float[] {1f, 0f}, Map.of(), "lexical-v1"));
        RagRetrievalService retrieval = new RagRetrievalService(
                jdbcIndex, embeddings, new RagProperties(), new HardeningP5Properties(), retriever);

        // "zu" (2 chars) appears only in an old message outside the 5,000-message recency
        // window. The lexical SQL branch skips short tokens when "kiem" exists, but hybrid
        // FTS still indexes and retrieves the short-term match for the real retrieval path.
        RetrievalResult result = retrieval.retrieve(mainConversationId, viewerId,
                "kiem zu", SummaryLanguage.VI, false, null, false);

        assertThat(result.messages()).containsKey(shortTermOnlyId);
        assertThat(result.ranked()).extracting(scored -> scored.message().id()).contains(shortTermOnlyId);
    }

    @Test
    public void optOutPrecheckMatchesTheFullEligibilityScan() {
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        // No opt-out rows: short-circuit false even when eligible matching messages exist.
        assertThat(index.hasOptedOutMessages(cleanConversationId, null)).isFalse();
        assertThat(index.hasOptedOutLexicalCandidates(cleanConversationId, List.of("thuong"), null)).isFalse();
        // Opt-out rows exist: the full eligibility query decides.
        assertThat(index.hasOptedOutMessages(mainConversationId, null)).isTrue();
        assertThat(index.hasOptedOutLexicalCandidates(mainConversationId, List.of("kiem"), null)).isTrue();
        assertThat(index.hasOptedOutLexicalCandidates(mainConversationId, List.of("khongtontai"), null)).isFalse();
    }

    private List<UUID> ftsIds(HybridRagRetriever retriever, List<String> terms) {
        return retriever.retrieveFtsCandidates(mainConversationId, viewerId, terms, null, null).stream()
                .map(row -> row.message().id()).toList();
    }

    private String explain(String sql, Object... params) {
        return String.join("\n", jdbc.queryForList(sql, String.class, params));
    }

    private String explainIndexOnly(String sql, Object... params) {
        try (java.sql.Connection connection = database.dataSource().getConnection();
             java.sql.Statement session = connection.createStatement()) {
            session.execute("SET enable_seqscan = off");
            try (java.sql.PreparedStatement statement =
                         connection.prepareStatement("EXPLAIN (ANALYZE, BUFFERS) " + sql)) {
                for (int i = 0; i < params.length; i++) {
                    statement.setObject(i + 1, params[i]);
                }
                List<String> lines = new ArrayList<>();
                try (java.sql.ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        lines.add(rows.getString(1));
                    }
                }
                return String.join("\n", lines);
            } finally {
                session.execute("RESET enable_seqscan");
            }
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException("index-only EXPLAIN failed", exception);
        }
    }

    private record LegacyFtsRow(UUID id, long seq, double rank) {
    }

    private List<LegacyFtsRow> legacyFts(String tsQuery, int limit) {
        String sql = """
                WITH q AS (
                    SELECT to_tsquery('simple', ?) AS query
                ),
                admitted_scope AS (
                    SELECT c.id AS conversation_id,
                           cm.joined_at AS member_joined_at
                    FROM conversations c
                    JOIN conversation_members cm ON cm.conversation_id = c.id AND cm.user_id = ?
                    WHERE c.id = ?
                      AND NOT c.e2ee_enabled
                ),
                fts_candidates AS (
                    SELECT m.id, m.seq,
                           ts_rank_cd(to_tsvector('simple', public.f_unaccent(
                               CASE WHEN m.type = 'TEXT' AND att.att_names IS NULL
                                    THEN COALESCE(m.content, '')
                                    ELSE COALESCE(m.content, '') || ' ' || att.media_search
                               END
                           )), q.query, 32) AS fts_rank
                    FROM messages m
                    JOIN admitted_scope s ON s.conversation_id = m.conversation_id
                    JOIN users u ON u.id = m.sender_id
                    CROSS JOIN q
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
                    ) att ON TRUE
                    WHERE u.deleted_at IS NULL
                      AND m.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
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
                      AND (s.member_joined_at IS NULL OR m.created_at >= s.member_joined_at)
                      AND NOT EXISTS (
                          SELECT 1 FROM conversation_ai_opt_outs o
                          WHERE o.conversation_id = m.conversation_id
                            AND o.user_id = m.sender_id
                      )
                    ORDER BY fts_rank DESC, m.seq DESC
                    LIMIT ?
                )
                SELECT id, seq, fts_rank
                FROM fts_candidates
                ORDER BY fts_rank DESC, seq ASC
                """;
        return jdbc.query(sql, (rs, rowNum) -> new LegacyFtsRow(
                rs.getObject("id", UUID.class), rs.getLong("seq"), rs.getDouble("fts_rank")),
                tsQuery, viewerId, mainConversationId, limit);
    }

    private static final String LEGACY_SEARCHABLE_TEXT_SQL = """
            (
                COALESCE(m.content, '')
                || CASE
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

    private List<UUID> legacyLexicalIds(List<String> terms, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT m.id
                FROM messages m
                JOIN users u ON u.id = m.sender_id
                LEFT JOIN LATERAL (
                    SELECT STRING_AGG(
                               CASE WHEN btrim(COALESCE(a.original_name, '')) <> '' THEN a.original_name ELSE a.mime_type END,
                               ', ' ORDER BY a.created_at ASC, a.id ASC
                           ) AS att_names
                    FROM message_attachments a
                    WHERE a.message_id = m.id
                ) att ON TRUE
                WHERE m.conversation_id = ?
                  AND u.deleted_at IS NULL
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
                  AND NOT EXISTS (
                      SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id AND o.user_id = m.sender_id
                  )
                  AND (
                """);
        List<Object> params = new ArrayList<>();
        params.add(mainConversationId);
        for (int index = 0; index < terms.size(); index++) {
            if (index > 0) {
                sql.append(" OR ");
            }
            String rawTerm = terms.get(index) == null ? "" : terms.get(index).strip();
            if (!rawTerm.isEmpty() && rawTerm.length() <= 2) {
                sql.append("public.f_unaccent(").append(LEGACY_SEARCHABLE_TEXT_SQL)
                        .append(") ~* ('\\y' || public.f_unaccent(?) || '\\y')");
                params.add(escapeRegex(rawTerm));
            } else {
                sql.append("public.f_unaccent(").append(LEGACY_SEARCHABLE_TEXT_SQL)
                        .append(") ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)");
                params.add(escapeLike(terms.get(index)));
            }
        }
        sql.append(") ORDER BY m.seq DESC LIMIT ?");
        params.add(Math.max(1, limit));
        return jdbc.queryForList(sql.toString(), UUID.class, params.toArray());
    }

    private static String escapeLike(String term) {
        if (term == null) {
            return "";
        }
        return term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String escapeRegex(String term) {
        StringBuilder out = new StringBuilder(term.length() + 4);
        for (int index = 0; index < term.length(); index++) {
            char current = term.charAt(index);
            if (".^$*+?()[]{}|\\".indexOf(current) >= 0) {
                out.append('\\');
            }
            out.append(current);
        }
        return out.toString();
    }

    private void seed() {
        viewerId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        bobId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        carolId = UUID.fromString("33333333-3333-3333-3333-333333333333");
        mainConversationId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        cleanConversationId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        expiryConversationId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");

        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                viewerId, "+84900000101", "Viewer W3");
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                bobId, "+84900000102", "Bob W3");
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, repeat('x', 60), ?)",
                carolId, "+84900000103", "Carol W3");

        jdbc.update("""
                INSERT INTO conversations (id, type, direct_key, created_by, ai_context_version, ai_context_seq)
                VALUES (?, 'DIRECT', 'w3-main', ?, 7, 11)
                """, mainConversationId, viewerId);
        jdbc.update("""
                INSERT INTO conversations (id, type, direct_key, created_by, ai_context_version, ai_context_seq)
                VALUES (?, 'DIRECT', 'w3-clean', ?, 3, 4)
                """, cleanConversationId, viewerId);
        jdbc.update("""
                INSERT INTO conversations (id, type, direct_key, created_by, ai_context_version, ai_context_seq)
                VALUES (?, 'DIRECT', 'w3-expiry', ?, 5, 6)
                """, expiryConversationId, viewerId);
        jdbc.update("""
                INSERT INTO conversation_members (conversation_id, user_id, joined_at) VALUES
                    (?, ?, now() - interval '30 days'),
                    (?, ?, now() - interval '30 days'),
                    (?, ?, now() - interval '30 days'),
                    (?, ?, now() - interval '30 days'),
                    (?, ?, now() - interval '30 days'),
                    (?, ?, now() - interval '30 days')
                """,
                mainConversationId, viewerId, mainConversationId, bobId, mainConversationId, carolId,
                cleanConversationId, viewerId, expiryConversationId, viewerId, expiryConversationId, carolId);

        jdbc.execute("ALTER TABLE messages DISABLE TRIGGER messages_ai_context_changed");
        try {
            // Two otherwise-empty conversations keep message ids stable for clean/expiry snapshots.
            jdbc.update("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content, created_at)
                    VALUES (?, ?, gen_random_uuid(), 'TEXT', 'Tin nhắn thường không hết hạn.', now() - interval '2 days')
                    """, cleanConversationId, viewerId);

            Instant baseExpiry = jdbc.queryForObject(
                    "SELECT date_trunc('second', now()) + interval '5 minutes'", OffsetDateTime.class)
                    .toInstant();
            earliestEligibleExpiry = baseExpiry;
            jdbc.update("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content, created_at, expires_at)
                    SELECT ?, ?, gen_random_uuid(), 'TEXT', 'Tin nhắn tự hủy ' || g,
                           now() - interval '1 hour', ? + (g || ' minutes')::interval
                    FROM generate_series(1, 30) g
                    """, expiryConversationId, viewerId,
                    OffsetDateTime.ofInstant(baseExpiry.minusSeconds(60), ZoneOffset.UTC));
            // Earlier-expiring rows that the snapshot must ignore.
            jdbc.update("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content,
                                          created_at, expires_at, deleted_at)
                    VALUES (?, ?, gen_random_uuid(), 'TEXT', 'Tin nhắn đã xóa', now(), ?, now())
                    """, expiryConversationId, viewerId,
                    OffsetDateTime.ofInstant(baseExpiry.minusSeconds(180), ZoneOffset.UTC));
            jdbc.update("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content,
                                          created_at, expires_at, peer_suppressed)
                    VALUES (?, ?, gen_random_uuid(), 'TEXT', 'Tin nhắn bị ẩn', now(), ?, true)
                    """, expiryConversationId, viewerId,
                    OffsetDateTime.ofInstant(baseExpiry.minusSeconds(150), ZoneOffset.UTC));
            jdbc.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                    expiryConversationId, carolId);
            jdbc.update("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content,
                                          created_at, expires_at)
                    VALUES (?, ?, gen_random_uuid(), 'TEXT', 'Tin nhắn opt-out', now(), ?)
                    """, expiryConversationId, carolId,
                    OffsetDateTime.ofInstant(baseExpiry.minusSeconds(120), ZoneOffset.UTC));

            // Other conversations with many expiring messages so idx_messages_expires_at would scan globally.
            for (int conversationIndex = 0; conversationIndex < 5; conversationIndex++) {
                UUID otherConversation = UUID.randomUUID();
                jdbc.update("""
                        INSERT INTO conversations (id, type, direct_key, created_by)
                        VALUES (?, 'DIRECT', ?, ?)
                        """, otherConversation, "w3-other-" + conversationIndex, viewerId);
                jdbc.update("""
                        INSERT INTO conversation_members (conversation_id, user_id, joined_at)
                        VALUES (?, ?, now() - interval '30 days')
                        """, otherConversation, viewerId);
                jdbc.update("""
                        INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content,
                                              created_at, expires_at)
                        SELECT ?, ?, gen_random_uuid(), 'TEXT', 'Tin nhắn khác ' || g,
                               now() - interval '1 hour', now() + ((g % 600) + 1 || ' minutes')::interval
                        FROM generate_series(1, 600) g
                        """, otherConversation, viewerId);
            }

            jdbc.update("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content, created_at)
                    SELECT ?, CASE WHEN g % 3 = 0 THEN ?::uuid ELSE ?::uuid END,
                           gen_random_uuid(), 'TEXT',
                           CASE
                               WHEN g = 300 THEN 'Nhắc lại: kiểm kê kho cần hoàn tất trước thứ Sáu.'
                               WHEN g = 12345 THEN 'Lịch kiểm kê kho tháng Mười Hai diễn ra ngày 22/12 tại hội trường A302.'
                               WHEN g % 500 = 0 THEN 'Chào bạn, tin nhắn số ' || g || ' có nhắc tới hopdong thang 12.'
                               ELSE 'Chào bạn, tin nhắn số ' || g || ' nội dung thông thường về công việc hàng ngày.'
                           END,
                           now() - (30000 - g) * interval '1 minute'
                    FROM generate_series(1, 20000) g
                    """, mainConversationId, bobId, viewerId);

            contentEarlierId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Nhắc lại lần hai: kiểm kê kho chiều nay.", "now() - interval '10 days'");
            contentLaterId = insertMessage(mainConversationId, bobId, "TEXT",
                    "Lịch kiểm kê kho đã chốt.", "now() - interval '9 days'");
            imageCaptionId = insertMessage(mainConversationId, viewerId, "IMAGE",
                    "Ảnh chụp hợp đồng thuê văn phòng", "now() - interval '5 days'");
            imageAttachmentOnlyId = insertMessage(mainConversationId, viewerId, "IMAGE", "",
                    "now() - interval '4 days'");
            imageNoAttachId = insertMessage(mainConversationId, viewerId, "IMAGE",
                    "Ảnh chụp hợp đồng", "now() - interval '4 days' + interval '1 minute'");
            fileAttachmentId = insertMessage(mainConversationId, bobId, "FILE", "",
                    "now() - interval '3 days'");
            videoCaptionId = insertMessage(mainConversationId, bobId, "VIDEO",
                    "Video quay cảnh kiểm kê kho", "now() - interval '3 days' + interval '1 minute'");
            stickerId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "nexachat:sticker:v1 gc-meo-may/hi", "now() - interval '2 days'");
            locationId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "nexachat:loc:v1 10.7769,106.7009 Văn phòng Quận 1", "now() - interval '2 days' + interval '1 minute'");
            contactId = insertMessage(mainConversationId, bobId, "TEXT",
                    "nexachat:contact:v1\nNguyễn Văn B\n+84900000999", "now() - interval '2 days' + interval '2 minutes'");
            attachedTextId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Tài liệu gửi kèm", "now() - interval '12 hours'");
            deletedId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Tin nhắn đã xóa về kiểm kê kho", "now() - interval '1 day'");
            expiredInMainId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Tin nhắn hết hạn kiểm kê kho", "now() - interval '1 day'");
            suppressedId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Tin nhắn bị ẩn kiểm kê kho", "now() - interval '1 day'");
            encryptedId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Tin nhắn mã hóa kiểm kê kho", "now() - interval '1 day'");
            optedOutId = insertMessage(mainConversationId, carolId, "TEXT",
                    "Tin nhắn opt-out kiểm kê kho", "now() - interval '1 day'");
            shortTermOnlyId = insertMessage(mainConversationId, viewerId, "TEXT",
                    "Ghi chú riêng: mã zu.", "now() - interval '6 days'");

            jdbc.update("UPDATE messages SET deleted_at = now() WHERE id = ?", deletedId);
            jdbc.update("UPDATE messages SET expires_at = now() - interval '1 hour' WHERE id = ?", expiredInMainId);
            jdbc.update("UPDATE messages SET peer_suppressed = true WHERE id = ?", suppressedId);
            jdbc.update("""
                    UPDATE messages SET encryption = 'E2EE_V1', e2ee_envelopes = '{}'::jsonb WHERE id = ?
                    """, encryptedId);
            jdbc.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                    mainConversationId, carolId);

            insertAttachment(imageCaptionId, viewerId, "w3/att-1", "hopdong-thue-van-phong-2026.pdf",
                    "application/pdf", "now() - interval '5 days'");
            insertAttachment(imageAttachmentOnlyId, viewerId, "w3/att-2", "hop dong kiem ke.pdf",
                    "image/png", "now() - interval '4 days'");
            insertAttachment(fileAttachmentId, bobId, "w3/att-3", "bang luong thang 12.xlsx",
                    "application/vnd.ms-excel", "now() - interval '3 days'");
            insertAttachment(attachedTextId, viewerId, "w3/att-4", "bao cao dinh kem.pdf",
                    "application/pdf", "now() - interval '12 hours'");
        } finally {
            jdbc.execute("ALTER TABLE messages ENABLE TRIGGER messages_ai_context_changed");
        }
    }

    private UUID insertMessage(UUID conversationId, UUID senderId, String type, String content, String createdAtSql) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, created_at)
                VALUES (?, ?, ?, gen_random_uuid(), ?, ?, %s)
                """.formatted(createdAtSql), id, conversationId, senderId, type, content);
        return id;
    }

    private void insertAttachment(UUID messageId, UUID ownerId, String key, String name, String mime, String createdAtSql) {
        jdbc.update("""
                INSERT INTO message_attachments
                    (message_id, storage_key, original_name, mime_type, size_bytes, owner_id, created_at)
                VALUES (?, ?, ?, ?, 1000, ?, %s)
                """.formatted(createdAtSql), messageId, key, name, mime, ownerId);
    }
}
