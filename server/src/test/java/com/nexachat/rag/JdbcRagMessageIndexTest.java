package com.nexachat.rag;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Unit regressions for JdbcRagMessageIndex vector save & exclusion filters (AI-2). */
class JdbcRagMessageIndexTest {

    @Test
    @SuppressWarnings("unchecked")
    void saveVectorsPreFiltersMissingPayloadsAndUsesAtomicEligibilitySql() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        RagMessage valid = new RagMessage(
                UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID(),
                "A", "valid message", Instant.now(), null, null);
        RagMessage missingVector = new RagMessage(
                UUID.randomUUID(), valid.conversationId(), 2L, valid.senderId(),
                "A", "missing vector", Instant.now(), null, null);

        // Should never throw when one element lacks a vector or hash.
        assertThatCode(() -> index.saveVectors(
                "model-a", 4, List.of(valid, missingVector),
                Map.of(valid.id(), new float[] {1f, 0f, 0f, 0f}),
                Map.of(valid.id(), "h1", missingVector.id(), "h2")))
                .doesNotThrowAnyException();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<RagMessage>> batchCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<ParameterizedPreparedStatementSetter<RagMessage>> setterCaptor =
                ArgumentCaptor.forClass(ParameterizedPreparedStatementSetter.class);
        verify(jdbc).batchUpdate(sqlCaptor.capture(), batchCaptor.capture(), anyInt(), setterCaptor.capture());

        assertThat(batchCaptor.getValue()).containsExactly(valid);
        assertThat(sqlCaptor.getValue())
                .contains("JOIN conversations c ON c.id = m.conversation_id")
                .contains("m.deleted_at IS NULL")
                .contains("m.encryption IS NULL")
                .contains("NOT c.e2ee_enabled")
                .contains("conversation_ai_opt_outs");

        PreparedStatement ps = mock(PreparedStatement.class);
        setterCaptor.getValue().setValues(ps, valid);
        verify(ps).setString(1, "model-a");
        verify(ps).setInt(2, 4);
        verify(ps).setString(4, "h1");
        verify(ps).setObject(5, valid.id());

        // When zero items have both vector and hash, batchUpdate is skipped completely.
        JdbcTemplate emptyJdbc = mock(JdbcTemplate.class);
        new JdbcRagMessageIndex(emptyJdbc).saveVectors(
                "model-a", 4, List.of(missingVector), Map.of(), Map.of());
        verify(emptyJdbc, never()).batchUpdate(anyString(), any(), anyInt(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void excludedEmbeddingMessageIdsChecksDeletedExpiredEncryptedE2eeAndOptOut() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);

        index.excludedEmbeddingMessageIds(List.of(UUID.randomUUID()));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sqlCaptor.capture(), any(PreparedStatementSetter.class), any(RowMapper.class));
        assertThat(sqlCaptor.getValue())
                .contains("JOIN conversations c ON c.id = m.conversation_id")
                .contains("m.peer_suppressed")
                .contains("m.deleted_at IS NOT NULL")
                .contains("m.expires_at <= now()")
                .contains("m.encryption IS NOT NULL")
                .contains("c.e2ee_enabled")
                .contains("conversation_ai_opt_outs");
    }
}
