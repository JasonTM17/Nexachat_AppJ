package com.nexachat.admin;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
/**
 * In-memory stand-in for the {@code admin_runtime_settings} table backed by a
 * mocked JdbcTemplate, so service tests exercise SQL revision guards without a
 * PostgreSQL instance.
 */
public final class AdminRuntimeSettingsFixture {

    public record Row(String valueJson, long revision, UUID updatedBy, Instant updatedAt) {
    }

    public final Map<String, Row> rows = new ConcurrentHashMap<>();
    public final JdbcTemplate jdbc;

    private AdminRuntimeSettingsFixture(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static AdminRuntimeSettingsFixture create() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminRuntimeSettingsFixture fixture = new AdminRuntimeSettingsFixture(jdbc);
        when(jdbc.query(anyString(), any(RowMapper.class), any())).thenAnswer(inv -> {
            String key = inv.getArgument(2);
            Row row = fixture.rows.get(key);
            if (row == null) {
                return List.of();
            }
            RowMapper<?> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString("value")).thenReturn(row.valueJson());
            when(rs.getLong("revision")).thenReturn(row.revision());
            when(rs.getObject("updated_by", UUID.class)).thenReturn(row.updatedBy());
            when(rs.getTimestamp("updated_at")).thenReturn(
                    row.updatedAt() == null ? null : Timestamp.from(row.updatedAt()));
            return List.of(mapper.mapRow(rs, 0));
        });
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            Object[] args = inv.getArguments();
            String sql = (String) args[0];
            if (sql.contains("DELETE FROM admin_runtime_settings")) {
                String key = (String) args[1];
                long expectedRevision = ((Number) args[2]).longValue();
                Row existing = fixture.rows.get(key);
                if (existing != null && existing.revision() == expectedRevision) {
                    fixture.rows.remove(key);
                    return 1;
                }
                return 0;
            }
            if (sql.contains("INSERT INTO admin_runtime_settings")) {
                String key = (String) args[1];
                String json = (String) args[2];
                UUID actor = (UUID) args[3];
                Instant at = toInstant(args[4]);
                if (fixture.rows.containsKey(key)) {
                    return 0;
                }
                fixture.rows.put(key, new Row(json, 1L, actor, at));
                return 1;
            }
            if (sql.contains("UPDATE admin_runtime_settings")) {
                String json = (String) args[1];
                UUID actor = (UUID) args[2];
                Instant at = toInstant(args[3]);
                String key = (String) args[4];
                long expectedRevision = ((Number) args[5]).longValue();
                Row existing = fixture.rows.get(key);
                if (existing == null || existing.revision() != expectedRevision) {
                    return 0;
                }
                fixture.rows.put(key, new Row(json, existing.revision() + 1, actor, at));
                return 1;
            }
            return 0;
        });
        // AdminLiveRole.requireActiveAdmin: treat the requested actor as an
        // active ADMIN by default; individual tests can override this stub.
        when(jdbc.queryForList(anyString(), eq(UUID.class), any())).thenAnswer(inv -> {
            Object[] args = inv.getArguments();
            String sql = (String) args[0];
            if (sql != null && sql.contains("role = 'ADMIN'")) {
                Object raw = args.length > 2 ? args[2] : null;
                Object actor = raw instanceof Object[] array && array.length > 0
                        ? array[0] : raw;
                return List.of((UUID) actor);
            }
            return List.of();
        });
        return fixture;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        return null;
    }

    public void put(String key, String valueJson, long revision) {
        rows.put(key, new Row(valueJson, revision, null, Instant.parse("2026-12-22T00:00:00Z")));
    }
}
