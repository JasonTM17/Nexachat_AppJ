package com.nexachat.rag;

import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.repository.JdbcRagMessageIndex;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
public class RagBackfillTerminationTest {

    @Test
    @SuppressWarnings("unchecked")
    public void findUnindexedSqlSkipsEncryptedConversationsAndDeletedSenders() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);

        index.findUnindexed("lexical", 25);
        index.findUnindexedNext("lexical", Instant.now(), UUID.randomUUID(), 25);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2))
                .query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sqlCaptor.getAllValues().get(0))
                .contains("JOIN conversations c ON c.id = m.conversation_id")
                .contains("NOT c.e2ee_enabled")
                .contains("u.deleted_at IS NULL");
        assertThat(sqlCaptor.getAllValues().get(1))
                .contains("(m.created_at, m.id) < (?, ?)")
                .contains("NOT c.e2ee_enabled")
                .contains("u.deleted_at IS NULL");
    }

    @Test
    public void backfillAdvancesKeysetAndTerminatesWhenBatchCannotPersist() {
        InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        UUID conversationId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        Instant base = Instant.parse("2026-12-09T01:00:00Z");

        for (int i = 1; i <= 15; i++) {
            RagMessage msg = new RagMessage(
                    UUID.randomUUID(), conversationId, i, senderId,
                    "An", "Message content #" + i + " with searchable text.",
                    base.plusSeconds(i), null, null);
            index.add(msg);
            if (i > 5) {
                // Simulate messages filtered during save eligibility: cursor must still advance past them.
                index.optOutMessage(msg.id());
            }
        }

        RagProperties props = new RagProperties();
        props.setEnabled(true);
        props.getIndex().setBackfillEnabled(true);
        props.getIndex().setBackfillRatePerMinute(20);
        props.getEmbedding().setBatchSize(5);

        RagEmbeddingService embeddings = new RagEmbeddingService(
                new RagEmbeddingProviders(props), index, new VectorCache(128),
                props, new RagStats(), new Redactor());

        int indexed = embeddings.backfill();
        assertThat(indexed).isEqualTo(5);
        assertThat(embeddings.backfill()).isZero();
    }
}
