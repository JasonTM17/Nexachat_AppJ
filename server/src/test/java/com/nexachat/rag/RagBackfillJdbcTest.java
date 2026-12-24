package com.nexachat.rag;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.repository.JdbcRagMessageIndex;
/** Unit regressions for checkpointed backfill SQL and state persistence (audit M3). */
class RagBackfillJdbcTest {

    @Test
    @SuppressWarnings("unchecked")
    void boundedBackfillQueriesScopeEligibilityAndKeysetParameters() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        Instant floor = Instant.parse("2026-12-22T10:00:00Z");
        Instant cursor = Instant.parse("2026-12-22T09:59:00Z");
        UUID cursorId = UUID.randomUUID();

        index.findUnindexedSince("lexical", floor, cursor, cursorId, 25);
        index.findUnindexedSince("lexical", floor, null, null, 10);
        index.findUnindexedEditedSince("lexical", floor, cursor, cursorId, 25);
        index.findUnindexedEditedSince("lexical", floor, null, null, 10);
        assertThat(index.findUnindexedSince("lexical", null, cursor, cursorId, 25)).isEmpty();
        assertThat(index.findUnindexedEditedSince("lexical", null, cursor, cursorId, 25)).isEmpty();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(4)).query(sqlCaptor.capture(), any(RowMapper.class), paramsCaptor.capture());
        List<String> sqls = sqlCaptor.getAllValues();
        List<Object[]> params = paramsCaptor.getAllValues();

        assertThat(sqls.get(0))
                .contains("m.created_at >= ?")
                .contains("(m.created_at, m.id) < (?, ?)")
                .contains("e.message_id IS NULL")
                .contains("NOT c.e2ee_enabled")
                .contains("u.deleted_at IS NULL")
                .contains("conversation_ai_opt_outs")
                .contains("ORDER BY m.created_at DESC, m.id DESC");
        assertThat(params.get(0)).containsExactly("lexical",
                OffsetDateTime.ofInstant(floor, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(cursor, ZoneOffset.UTC), cursorId, 25);

        assertThat(sqls.get(1))
                .contains("m.created_at >= ?")
                .doesNotContain("(m.created_at, m.id) < (?, ?)");
        assertThat(params.get(1)).containsExactly("lexical",
                OffsetDateTime.ofInstant(floor, ZoneOffset.UTC), 10);

        assertThat(sqls.get(2))
                .contains("m.edited_at IS NOT NULL")
                .contains("m.edited_at >= ?")
                .contains("(m.edited_at, m.id) < (?, ?)")
                .contains("e.message_id IS NULL")
                .contains("NOT c.e2ee_enabled")
                .contains("u.deleted_at IS NULL")
                .contains("ORDER BY m.edited_at DESC, m.id DESC");
        assertThat(params.get(2)).containsExactly("lexical",
                OffsetDateTime.ofInstant(floor, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(cursor, ZoneOffset.UTC), cursorId, 25);

        assertThat(sqls.get(3))
                .contains("m.edited_at IS NOT NULL")
                .doesNotContain("(m.edited_at, m.id) < (?, ?)");
        assertThat(params.get(3)).containsExactly("lexical",
                OffsetDateTime.ofInstant(floor, ZoneOffset.UTC), 10);
    }

    @Test
    @SuppressWarnings("unchecked")
    void backfillStateLoadsAndPersistsCheckpointColumns() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcRagMessageIndex index = new JdbcRagMessageIndex(jdbc);
        Instant started = Instant.parse("2026-12-22T10:00:00Z");
        Instant cursorAt = Instant.parse("2026-12-22T09:58:00Z");
        UUID cursorId = UUID.randomUUID();

        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<RagBackfillState> mapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getString("active_kind")).thenReturn("SWEEP");
                    when(rs.getTimestamp("active_started_at")).thenReturn(Timestamp.from(started));
                    when(rs.getTimestamp("active_floor_at")).thenReturn(null);
                    when(rs.getTimestamp("active_cursor_at")).thenReturn(Timestamp.from(cursorAt));
                    when(rs.getObject("active_cursor_id", UUID.class)).thenReturn(cursorId);
                    when(rs.getTimestamp("high_water_at")).thenReturn(Timestamp.from(started));
                    when(rs.getTimestamp("edit_high_water_at")).thenReturn(null);
                    when(rs.getTimestamp("last_sweep_completed_at")).thenReturn(null);
                    return List.of(mapper.mapRow(rs, 0));
                });

        RagBackfillState loaded = index.loadBackfillState("lexical");
        assertThat(loaded).isEqualTo(new RagBackfillState(
                RagBackfillState.Pass.SWEEP, started, null, cursorAt, cursorId,
                started, null, null));
        ArgumentCaptor<String> loadSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(loadSql.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(loadSql.getValue())
                .contains("FROM rag_backfill_state")
                .contains("WHERE model = ?");

        index.saveBackfillState("lexical", loaded);
        ArgumentCaptor<String> saveSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<PreparedStatementSetter> setterCaptor =
                ArgumentCaptor.forClass(PreparedStatementSetter.class);
        verify(jdbc).update(saveSql.capture(), setterCaptor.capture());
        assertThat(saveSql.getValue())
                .contains("INSERT INTO rag_backfill_state")
                .contains("ON CONFLICT (model) DO UPDATE")
                .contains("active_cursor_id = EXCLUDED.active_cursor_id")
                .contains("updated_at = now()");

        PreparedStatement statement = mock(PreparedStatement.class);
        setterCaptor.getValue().setValues(statement);
        verify(statement).setString(1, "lexical");
        verify(statement).setString(2, "SWEEP");
        verify(statement).setObject(3, OffsetDateTime.ofInstant(started, ZoneOffset.UTC));
        verify(statement).setNull(4, Types.TIMESTAMP_WITH_TIMEZONE);
        verify(statement).setObject(5, OffsetDateTime.ofInstant(cursorAt, ZoneOffset.UTC));
        verify(statement).setObject(6, cursorId);
        verify(statement).setObject(7, OffsetDateTime.ofInstant(started, ZoneOffset.UTC));
        verify(statement).setNull(8, Types.TIMESTAMP_WITH_TIMEZONE);
        verify(statement).setNull(9, Types.TIMESTAMP_WITH_TIMEZONE);
    }
}
