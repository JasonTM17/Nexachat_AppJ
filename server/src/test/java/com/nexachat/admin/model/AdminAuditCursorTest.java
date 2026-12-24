package com.nexachat.admin.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminAuditService;
/** Pure/unit coverage for audit cursors, filter validation and read throttling. */
class AdminAuditCursorTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService service = new AdminAuditService(jdbc, new ObjectMapper());

    @Test
    void cursorRoundTripsAndRejectsNonCanonicalOrMalformedValues() {
        String encoded = AdminAuditCursor.encode(42L);
        assertThat(AdminAuditCursor.decode(encoded)).isEqualTo(42L);
        assertThat(encoded).doesNotContain("42");
        assertThatThrownBy(() -> AdminAuditCursor.decode("not-a-cursor"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AdminAuditCursor.decode(encoded + "="))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AdminAuditCursor.decode("djE6MDA0Mg"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AdminAuditCursor.encode(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void filtersNormalizeValidateAndRoundTripThroughJson() throws Exception {
        UUID actor = UUID.randomUUID();
        AdminAuditFilters filters = AdminAuditFilters.parseMap(Map.of(
                "actorId", actor.toString(),
                "action", "  USER_SUSPEND  ",
                "targetType", "USER",
                "from", "2026-12-01T00:00:00Z",
                "to", "2026-12-31T23:59:59Z"));
        assertThat(filters.actorId()).isEqualTo(actor);
        assertThat(filters.action()).isEqualTo("USER_SUSPEND");
        Map<String, Object> map = filters.toMap();
        ObjectMapper mapper = new ObjectMapper();
        AdminAuditFilters reparsed = AdminAuditFilters.parseJson(mapper.writeValueAsString(map), mapper);
        assertThat(reparsed).isEqualTo(filters);
        assertThat(filters.signature()).contains("USER_SUSPEND").contains(actor.toString());

        ApiException unknown = catchThrowableOfType(
                () -> AdminAuditFilters.parseMap(Map.of("bogus", "x")), ApiException.class);
        ApiException badActor = catchThrowableOfType(
                () -> AdminAuditFilters.parseMap(Map.of("actorId", "not-a-uuid")), ApiException.class);
        ApiException badRange = catchThrowableOfType(
                () -> AdminAuditFilters.parseMap(Map.of(
                        "from", "2026-12-31T00:00:00Z", "to", "2026-12-01T00:00:00Z")),
                ApiException.class);
        ApiException tooLong = catchThrowableOfType(
                () -> AdminAuditFilters.parseMap(Map.of("action", "x".repeat(51))), ApiException.class);
        ApiException badInstant = catchThrowableOfType(
                () -> AdminAuditFilters.parseMap(Map.of("from", "yesterday")), ApiException.class);
        for (ApiException ex : List.of(unknown, badActor, badRange, tooLong, badInstant)) {
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void keysetSearchUsesIdLessThanWithoutOffsetAndEmitsNextCursor() throws Exception {
        Instant created = Instant.parse("2026-12-22T10:00:00Z");
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(5L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<AdminAuditService.Entry> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(entryRow(10L, created), 0),
                    mapper.mapRow(entryRow(9L, created), 1),
                    mapper.mapRow(entryRow(8L, created), 2));
        });

        AdminAuditService.AuditPage page = service.searchCursor(null, "USER_SUSPEND", "user", null,
                null, null, null, 0, 2, 8L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> params = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), params.capture());
        assertThat(sql.getValue())
                .contains("a.id < ?")
                .contains("ORDER BY a.id DESC LIMIT ?")
                .doesNotContain("OFFSET");
        assertThat(params.getValue()).containsExactly("USER_SUSPEND", "user", 8L, 3);
        assertThat(page.items()).extracting(AdminAuditService.Entry::id).containsExactly(10L, 9L);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.total()).isEqualTo(5L);
        assertThat(page.nextAfterId()).isEqualTo(9L);
        assertThat(AdminAuditCursor.decode(page.nextCursor())).isEqualTo(9L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void offsetSearchStillWorksAndDerivesCursorForMigration() throws Exception {
        Instant created = Instant.parse("2026-12-22T10:00:00Z");
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(5L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<AdminAuditService.Entry> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(entryRow(10L, created), 0),
                    mapper.mapRow(entryRow(9L, created), 1));
        });

        AdminAuditService.AuditPage page = service.searchCursor(null, null, null, null, null,
                null, null, 0, 2, null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sql.getValue()).contains("LIMIT ? OFFSET ?");
        assertThat(page.hasMore()).isTrue();
        assertThat(page.page()).isZero();
        assertThat(page.nextAfterId()).isEqualTo(9L);
        assertThat(AdminAuditCursor.decode(page.nextCursor())).isEqualTo(9L);
    }

    @Test
    void readAuditThrottleKeepsOneRowPerKeyPerWindow() {
        assertThat(service.claimReadAudit("actor|purpose|filter")).isTrue();
        assertThat(service.claimReadAudit("actor|purpose|filter")).isFalse();
        assertThat(service.claimReadAudit("actor|purpose|other-filter")).isTrue();
    }

    private static ResultSet entryRow(long id, Instant created) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(id);
        when(rs.getObject("actor_id", UUID.class)).thenReturn(UUID.randomUUID());
        when(rs.getString("actor_name")).thenReturn("Root Admin");
        when(rs.getString("actor_role")).thenReturn("ADMIN");
        when(rs.getString("action")).thenReturn("USER_SUSPEND");
        when(rs.getString("target_type")).thenReturn("user");
        when(rs.getString("target_id")).thenReturn(UUID.randomUUID().toString());
        when(rs.getString("reason")).thenReturn("spam");
        when(rs.getString("detail")).thenReturn(null);
        when(rs.getString("ip")).thenReturn("203.0.113.7");
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(created));
        return rs;
    }
}
