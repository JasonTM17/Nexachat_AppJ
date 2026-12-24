package com.nexachat.admin;

import com.nexachat.call.service.CallRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.AdminOverviewService;
public class AdminOverviewS3BytesTest {

    @Test
    public void reportsPersistedMediaBytesFromDatabaseWhenBackedByS3() {
        assertPersistedMediaBytesReportedForProvider("s3");
    }

    @Test
    public void reportsPersistedMediaBytesFromDatabaseWhenBackedByAzure() {
        assertPersistedMediaBytesReportedForProvider("azure");
    }

    private static void assertPersistedMediaBytesReportedForProvider(String provider) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            if (sql.contains("SUM(size_bytes) FROM message_attachments")) {
                return 42_000L;
            }
            return 1L;
        });
        when(jdbc.queryForList(anyString())).thenReturn(List.of());

        AdminOverviewService service = new AdminOverviewService(
                jdbc,
                mock(CallRegistry.class),
                new SimpleMeterRegistry(),
                null,
                new AdminProperties(null, null, null, null),
                "non-existent-local-uploads-dir",
                provider);

        AdminOverviewService.Overview overview = service.overview(7);
        assertThat(overview.kpis().uploadsBytes()).isEqualTo(42_000L);
    }
}
