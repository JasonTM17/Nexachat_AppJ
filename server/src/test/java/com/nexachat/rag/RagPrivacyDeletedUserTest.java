package com.nexachat.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.repository.SummaryWindowRepository;
import com.nexachat.translate.repository.TranslationContextRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.repository.JdbcRagMessageIndex;
import com.nexachat.rag.repository.RagQuestionCache;
public class RagPrivacyDeletedUserTest {

    @Test
    @SuppressWarnings("unchecked")
    public void ragIndexCacheSummaryAndTranslateQueriesAllExcludeDeletedUsers() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UUID conversationId = UUID.randomUUID();
        UUID msgId = UUID.randomUUID();

        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        index.recentMessages(conversationId, 10);
        index.lexicalCandidatesBySpeaker(conversationId, null, List.of("ai", "alpha"), 10, null);
        index.hasOptedOutMessages(conversationId, null);
        index.findUnindexed("lexical", 10);
        index.loadMessageContentHashes(List.of(msgId));
        index.excludedEmbeddingMessageIds(List.of(msgId));

        RagQuestionCache cache = new RagQuestionCache(
                jdbc, new ObjectMapper(), index, Clock.systemUTC(), new RagProperties());
        cache.contextSnapshot(conversationId);

        SummaryWindowRepository summaryRepo = new SummaryWindowRepository(jdbc);
        summaryRepo.findWindow(conversationId,
                new SummaryRequest(com.nexachat.summary.model.SummaryScope.LAST_N, 20,
                        com.nexachat.summary.model.SummaryLanguage.AUTO, false),
                null, null, null, Instant.EPOCH);

        TranslationContextRepository translateRepo = new TranslationContextRepository(jdbc);
        translateRepo.findContextBefore(conversationId, 50L, Instant.EPOCH, 10, 200);
        translateRepo.findTargets(conversationId, List.of(msgId));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.atLeast(6))
                .query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sqlCaptor.getAllValues())
                .allSatisfy(sql -> assertThat(sql).contains("u.deleted_at IS NULL"));

        ArgumentCaptor<String> psSqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.atLeast(1))
                .query(psSqlCaptor.capture(), any(PreparedStatementSetter.class), any(RowMapper.class));
        assertThat(psSqlCaptor.getAllValues())
                .anySatisfy(sql -> assertThat(sql).contains("u.deleted_at IS NOT NULL"));
    }
}
