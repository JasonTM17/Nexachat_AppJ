package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminAuditServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService service = new AdminAuditService(jdbc, new ObjectMapper());

    @Test
    @SuppressWarnings("unchecked")
    void searchAppliesIpFilterJoinsActorNameAndMapsEntries() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Instant created = Instant.parse("2026-12-22T10:00:00Z");
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<AdminAuditService.Entry> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(7L);
            when(rs.getObject("actor_id", UUID.class)).thenReturn(actorId);
            when(rs.getString("actor_name")).thenReturn("Root Admin");
            when(rs.getString("actor_role")).thenReturn("ADMIN");
            when(rs.getString("action")).thenReturn("USER_SUSPEND");
            when(rs.getString("target_type")).thenReturn("user");
            when(rs.getString("target_id")).thenReturn(targetId.toString());
            when(rs.getString("reason")).thenReturn("spam farm");
            when(rs.getString("detail")).thenReturn("{\"phone\":\"***1234\"}");
            when(rs.getString("ip")).thenReturn("203.0.113.7");
            when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(created));
            return List.of(mapper.mapRow(rs, 0));
        });

        AdminAuditService.Page<AdminAuditService.Entry> page = service.search(
                actorId, "USER_SUSPEND", "USER", targetId.toString(), "203.0.113.7",
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-31T00:00:00Z"), 0, 25);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sqlCaptor.getValue())
                .contains("LEFT JOIN users u ON u.id = a.actor_id")
                .contains("a.ip = ?")
                .contains("ORDER BY a.id DESC");
        assertThat(page.total()).isEqualTo(1L);
        AdminAuditService.Entry entry = page.items().getFirst();
        assertThat(entry.id()).isEqualTo(7L);
        assertThat(entry.actorName()).isEqualTo("Root Admin");
        assertThat(entry.action()).isEqualTo("USER_SUSPEND");
        assertThat(entry.ip()).isEqualTo("203.0.113.7");
        assertThat(entry.createdAt()).isEqualTo(created);
        assertThat(entry.detail()).containsEntry("phone", "***1234");
    }
}
