package com.nexachat.rag.repository;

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
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.model.RagMessage;
/** Unit regressions for JdbcRagMessageIndex vector save & exclusion filters (AI-2). */
public class JdbcRagMessageIndexTest {

    @Test
    @SuppressWarnings("unchecked")
    public void saveVectorsPreFiltersMissingPayloadsAndUsesAtomicEligibilitySql() throws Exception {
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
    public void lexicalCandidatesQueryAlignsLongTermsWithTrigramAndSkipsShortTermsWhenIndexedTermsExist() {
        UUID conversationId = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        Instant admittedFrom = Instant.parse("2026-12-01T00:00:00Z");

        JdbcRagMessageIndex.SqlQuery mixed = JdbcRagMessageIndex.buildLexicalCandidatesQuery(
                conversationId, senderId, List.of("kiem", "ke", "xlsx"), 50, admittedFrom);
        String sql = mixed.sql();
        assertThat(sql)
                .contains("WITH candidates AS")
                .contains("public.f_unaccent(m.content) ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)")
                .contains("public.f_unaccent(")
                .contains("m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')")
                .contains("m.content LIKE E'nexachat:contact:v1\\n%'")
                .doesNotContain("SELECT DISTINCT a.message_id")
                .contains("EXISTS (")
                .contains("FROM message_attachments linked")
                .doesNotContain("~* ('\\y' || public.f_unaccent(?) || '\\y')")
                .contains("ORDER BY picked.seq DESC");
        assertThat(countPlaceholders(sql)).isEqualTo(mixed.params().size());
        assertThat(mixed.params())
                .contains(conversationId, senderId,
                        java.time.OffsetDateTime.ofInstant(admittedFrom, java.time.ZoneOffset.UTC),
                        "kiem", "xlsx")
                .doesNotContain("ke");
        assertThat(mixed.params().getLast()).isEqualTo(50);
        // Three indexed branches, each binding conversation + admission + sender + two long terms.
        assertThat(mixed.params()).hasSize(3 * 5 + 1);

        JdbcRagMessageIndex.SqlQuery longOnly = JdbcRagMessageIndex.buildLexicalCandidatesQuery(
                conversationId, null, List.of("kiem", "hopdong"), 300, null);
        assertThat(longOnly.sql())
                .contains("public.f_unaccent(m.content) ILIKE")
                .contains("EXISTS (")
                .contains("FROM message_attachments linked")
                .doesNotContain("SELECT DISTINCT a.message_id")
                .doesNotContain("~*");
        // Each UNION branch binds the conversation scope plus its own term predicates.
        assertThat(longOnly.params()).hasSize(3 * 3 + 1);
        assertThat(longOnly.params().getFirst()).isEqualTo(conversationId);
        assertThat(longOnly.params().getLast()).isEqualTo(300);
        assertThat(longOnly.params().stream().filter("kiem"::equals).count()).isEqualTo(3);
        assertThat(countPlaceholders(longOnly.sql())).isEqualTo(longOnly.params().size());

        // A query with only short terms has no indexable branch and keeps the regex fallback.
        JdbcRagMessageIndex.SqlQuery shortOnly = JdbcRagMessageIndex.buildLexicalCandidatesQuery(
                conversationId, null, List.of("ke", "ai"), 25, null);
        assertThat(shortOnly.sql())
                .contains("~* ('\\y' || public.f_unaccent(?) || '\\y')")
                .doesNotContain("FROM message_attachments linked")
                .doesNotContain("public.f_unaccent(m.content) ILIKE '%' || public.f_unaccent(?) || '%' ESCAPE chr(92)");
        assertThat(shortOnly.params()).containsExactly(conversationId, "ke", "ai", 25);
        assertThat(countPlaceholders(shortOnly.sql())).isEqualTo(shortOnly.params().size());
    }

    @Test
    public void optOutChecksShortCircuitWhenConversationHasNoOptOutRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        UUID conversationId = UUID.randomUUID();
        when(jdbc.queryForObject(contains("FROM conversation_ai_opt_outs"), eq(Boolean.class), eq(conversationId)))
                .thenReturn(false);

        assertThat(index.hasOptedOutMessages(conversationId, null)).isFalse();
        assertThat(index.hasOptedOutLexicalCandidates(conversationId, List.of("kiem", "ke"), null)).isFalse();

        verify(jdbc, times(2)).queryForObject(
                contains("SELECT EXISTS (SELECT 1 FROM conversation_ai_opt_outs WHERE conversation_id = ?)"),
                eq(Boolean.class), eq(conversationId));
        verify(jdbc, never()).queryForObject(contains("FROM messages m"), eq(Boolean.class), any(Object[].class));
    }

    @Test
    public void optOutChecksStillRunTheFullEligibilityQueryWhenOptOutRowsExist() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        UUID conversationId = UUID.randomUUID();
        when(jdbc.queryForObject(contains("FROM conversation_ai_opt_outs"), eq(Boolean.class), eq(conversationId)))
                .thenReturn(true);
        when(jdbc.queryForObject(contains("FROM messages m"), eq(Boolean.class), any(Object[].class)))
                .thenReturn(true);

        assertThat(index.hasOptedOutMessages(conversationId, null)).isTrue();
        assertThat(index.hasOptedOutLexicalCandidates(conversationId, List.of("kiem"), null)).isTrue();

        verify(jdbc, times(2)).queryForObject(contains("FROM messages m"), eq(Boolean.class), any(Object[].class));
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
    @SuppressWarnings("unchecked")
    public void excludedEmbeddingMessageIdsChecksDeletedExpiredEncryptedE2eeAndOptOut() {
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
