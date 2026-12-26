package com.nexachat.rag.support;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.config.HardeningP8Properties;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagRetrievalService;
public class HybridRagRetrieverTest {

    @Test
    public void sanitizesTermsIntoOrTsQueryAndEnforcesEveryPrivacyPredicateInSqlCtes() {
        String tsQuery = HybridRagRetriever.buildSafeOrTsQuery(
                List.of("Kiểm-kê!", "phòng A302?", "kiểm kê", "budget's", "   "));
        assertThat(tsQuery).isEqualTo("kiem | ke | phong | a302 | budget | s");

        UUID convId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        HybridRagRetriever.SqlQuery sqlQuery = HybridRagRetriever.buildFtsSqlQuery(
                convId, viewerId, tsQuery, Instant.parse("2026-12-01T00:00:00Z"), senderId, 100);

        assertThat(sqlQuery.sql())
                .contains("admitted_scope AS NOT MATERIALIZED")
                .contains("JOIN messages linked_message ON linked_message.id = a.message_id")
                .contains("JOIN admitted_scope linked_scope")
                .doesNotContain("WHERE a.message_id IS NOT NULL")
                .contains("NOT c.e2ee_enabled")
                .contains("u.deleted_at IS NULL")
                .contains("NOT m.peer_suppressed")
                .contains("m.deleted_at IS NULL")
                .contains("m.expires_at IS NULL OR m.expires_at > now()")
                .contains("m.encryption IS NULL")
                .contains("conversation_ai_opt_outs")
                .contains("m.created_at >= s.member_joined_at")
                .contains("public.f_unaccent(m.content)")
                .contains("AND m.type = 'TEXT'")
                .contains("AND m.content IS NOT NULL")
                .contains("AND to_tsvector('simple', public.f_unaccent(m.content)) @@ q.query")
                .contains("fts_text AS")
                .contains("fts_media_indexed AS")
                .contains("fts_media_attached AS")
                .contains("m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')")
                .contains("m.content LIKE E'nexachat:contact:v1\\n%'")
                .contains("to_tsvector('simple', public.f_unaccent(att.media_search)) @@ q.query")
                .contains("UNION")
                .contains("ORDER BY fts_rank DESC, seq ASC");
        assertThat(sqlQuery.params()).contains(tsQuery, viewerId, convId, senderId, 100);
        assertThat(countPlaceholders(sqlQuery.sql())).isEqualTo(sqlQuery.params().size());
    }

    @Test
    public void ftsQueryBindsEveryBranchWhenViewerAdmissionAndSpeakerAreAbsent() {
        UUID convId = UUID.randomUUID();
        HybridRagRetriever.SqlQuery sqlQuery = HybridRagRetriever.buildFtsSqlQuery(
                convId, null, "kiem", null, null, 25);
        assertThat(sqlQuery.sql()).contains("CAST(NULL AS timestamptz) AS member_joined_at");
        assertThat(sqlQuery.params()).containsExactly("kiem", convId, 25);
        assertThat(countPlaceholders(sqlQuery.sql())).isEqualTo(sqlQuery.params().size());
    }

    private static int countPlaceholders(String sql) {
        int count = 0;
        for (int index = 0; index < sql.length(); index++) {
            if (sql.charAt(index) == '?') {
                count++;
            }
        }
        return count;
    }

    @Test
    public void rrfFusionWithK60RanksFtsAndVectorHitsDeterministicBySeq() {
        HardeningP8Properties props = new HardeningP8Properties();
        props.getHybridFts().setRrfK(60);
        HybridRagRetriever retriever = new HybridRagRetriever((org.springframework.jdbc.core.JdbcTemplate) null, props);

        UUID convId = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        RagMessage m1 = new RagMessage(UUID.randomUUID(), convId, 10, sender, "An", "Kiểm kê kho", Instant.EPOCH, null, null);
        RagMessage m2 = new RagMessage(UUID.randomUUID(), convId, 20, sender, "An", "Kho A302", Instant.EPOCH, null, null);
        RagMessage m3 = new RagMessage(UUID.randomUUID(), convId, 5, sender, "An", "Lịch kiểm kê", Instant.EPOCH, null, null);

        List<ScoredMessage> fused = retriever.fuseHybrid(
                List.of(new ScoredMessage(m1, 0.9), new ScoredMessage(m3, 0.5)),
                List.of(new ScoredMessage(m3, 0.4), new ScoredMessage(m2, 0.3)),
                List.of(new ScoredMessage(m1, 0.8), new ScoredMessage(m3, 0.7)));

        // m3 appears in all 3 lists; m1 appears in FTS(1) + Vector(1) -> exact k=60 weights
        assertThat(fused).hasSize(3);
        assertThat(fused.stream().map(s -> s.message().id())).containsExactly(m3.id(), m1.id(), m2.id());
        assertThat(fused.get(0).score()).isGreaterThan(fused.get(1).score());
        assertThat(fused.get(1).score()).isGreaterThan(fused.get(2).score());
    }

    @Test
    public void ragRetrievalServiceIncludesOldFtsHitBeyondRecencyWindow() {
        UUID convId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        RagMessage recentMsg = new RagMessage(UUID.randomUUID(), convId, 5100, senderId, "An",
                "Chào buổi sáng", Instant.parse("2026-12-10T01:00:00Z"), null, null);
        RagMessage oldFtsMsg = new RagMessage(UUID.randomUUID(), convId, 1, senderId, "An",
                "Lịch kiểm kê kho là ngày 22/12.", Instant.parse("2026-01-01T00:00:00Z"), null, null);

        RagMessageIndex index = mock(RagMessageIndex.class);
        when(index.recentMessages(eq(convId), anyInt(), any())).thenReturn(List.of(recentMsg));
        when(index.lexicalCandidates(eq(convId), any(), anyInt(), any())).thenReturn(List.of());

        HybridRagRetriever retriever = mock(HybridRagRetriever.class);
        when(retriever.isEnabled()).thenReturn(true);
        when(retriever.retrieveFtsCandidates(eq(convId), eq(userId), any(), any(), any()))
                .thenReturn(List.of(new ScoredMessage(oldFtsMsg, 0.85)));
        when(retriever.fuseHybrid(any(), any(), any()))
                .thenReturn(List.of(new ScoredMessage(oldFtsMsg, 0.85)));

        RagProperties ragProps = new RagProperties();
        RagEmbeddingService embeddings = mock(RagEmbeddingService.class);
        when(embeddings.embedForRetrieval(eq(userId), any(), any(), anyInt(), anyBoolean(), any()))
                .thenReturn(new RagEmbeddingService.RetrievalEmbeddings(
                        new float[]{1f, 0f}, java.util.Map.of(oldFtsMsg.id(), new float[]{1f, 0f}), "lexical-v1"));

        RagRetrievalService retrievalService = new RagRetrievalService(
                index, embeddings, ragProps, new HardeningP5Properties(), retriever);

        RetrievalResult result = retrievalService.retrieve(
                convId, userId, "Lịch kiểm kê kho ngày nào?", SummaryLanguage.VI, false, null, true);

        assertThat(result.ranked()).isNotEmpty();
        assertThat(result.messages()).containsKey(oldFtsMsg.id());
        verify(retriever).retrieveFtsCandidates(eq(convId), eq(userId), any(), any(), any());
    }
}
