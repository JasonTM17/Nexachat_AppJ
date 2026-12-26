package com.nexachat.admin.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.admin.config.AdminAuditProperties;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.ops.support.ScheduledAdvisoryLock;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Behavior coverage for the audit export worker that does not need a Spring
 * context: per-poll job cap, UTF-8 byte accounting, and the clean content-size
 * failure path.
 */
class AdminAuditExportJobIT {

    private static PostgresTestDatabase database;
    private static JdbcTemplate jdbc;
    private static ObjectMapper objectMapper;
    private static AdminAuditService audit;
    private static ScheduledAdvisoryLock advisoryLock;

    @BeforeAll
    static void migrateDatabase() {
        database = PostgresTestDatabase.create("admin-audit-export-job");
        Flyway.configure()
                .dataSource(database.jdbcUrl(), database.username(), database.password())
                .load()
                .migrate();
        jdbc = new JdbcTemplate(database.dataSource());
        objectMapper = new ObjectMapper();
        audit = new AdminAuditService(jdbc, objectMapper);
        advisoryLock = new ScheduledAdvisoryLock(jdbc);
    }

    @AfterAll
    static void dropDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @BeforeEach
    void clearExports() {
        jdbc.update("DELETE FROM admin_audit_exports");
    }

    @Test
    void drainQueueProcessesAtMostTenJobsPerCallAndContinuesOnTheNextCall() {
        String action = uniqueAction("QUEUE");
        for (int i = 0; i < 12; i++) {
            insertExportJob(Map.of("action", action), 1);
        }
        AdminAuditExportJob job = newJob(defaultProperties());

        assertThat(job.drainQueue()).isEqualTo(10);
        assertThat(countByStatus("READY")).isEqualTo(10);
        assertThat(countByStatus("QUEUED")).isEqualTo(2);

        assertThat(job.drainQueue()).isEqualTo(2);
        assertThat(countByStatus("READY")).isEqualTo(12);
        assertThat(countByStatus("QUEUED")).isZero();
    }

    @Test
    void exportBindsUtf8ContentOnceAndReportsExactByteSize() {
        String action = uniqueAction("UTF8");
        String reason = "Xin chào thế giới — kiểm duyệt \uD83D\uDE00";
        insertAuditRow(action, reason);
        UUID exportId = insertExportJob(Map.of("action", action), 10);
        AdminAuditExportJob job = newJob(defaultProperties());

        assertThat(job.drainQueue()).isEqualTo(1);

        Map<String, Object> row = exportRow(exportId);
        String content = (String) row.get("content");
        long byteSize = ((Number) row.get("byte_size")).longValue();
        assertThat(row.get("status")).isEqualTo("READY");
        assertThat(row.get("error")).isNull();
        assertThat((Integer) row.get("row_count")).isEqualTo(1);
        assertThat(content)
                .startsWith("id,createdAt,actorId,actorName,actorRole,action,targetType,targetId,reason,ip,detail\r\n")
                .contains(reason)
                .endsWith("\r\n");
        assertThat(byteSize)
                .as("byte_size equals the UTF-8 encoding length of the stored CSV")
                .isEqualTo(content.getBytes(StandardCharsets.UTF_8).length)
                .isGreaterThan(content.length());
    }

    @Test
    void exportOverContentLimitFailsCleanlyWithTheLegacyMessage() {
        String action = uniqueAction("CAP");
        insertAuditRow(action, "x".repeat(4096));
        UUID exportId = insertExportJob(Map.of("action", action), 10);
        AdminAuditExportJob job = newJob(propertiesWithContentBytes(AdminAuditProperties.MIN_CONTENT_BYTES));

        assertThat(job.drainQueue()).isEqualTo(1);

        Map<String, Object> row = exportRow(exportId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("error")).isEqualTo("IllegalStateException: Export exceeds maximum content size");
        assertThat(row.get("content")).isNull();
        assertThat(row.get("byte_size")).isNull();
        assertThat((Integer) row.get("processed_rows")).isZero();
    }

    @Test
    void contentLimitCountsUtf8BytesNotJavaChars() {
        String action = uniqueAction("CAPUTF8");
        // 300 chars x 3 UTF-8 bytes = 900 bytes; the whole CSV stays under the
        // 1024-char budget but exceeds the 1024-byte budget.
        insertAuditRow(action, "\u1EBF".repeat(300));
        UUID exportId = insertExportJob(Map.of("action", action), 10);
        AdminAuditExportJob job = newJob(propertiesWithContentBytes(1024));

        assertThat(job.drainQueue()).isEqualTo(1);

        Map<String, Object> row = exportRow(exportId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("error")).isEqualTo("IllegalStateException: Export exceeds maximum content size");
        assertThat(row.get("content")).isNull();
    }

    private static AdminAuditExportJob newJob(AdminAuditProperties properties) {
        return new AdminAuditExportJob(jdbc, audit, objectMapper, properties, advisoryLock);
    }

    private static AdminAuditProperties defaultProperties() {
        return new AdminAuditProperties(true, 30_000L, 24, 100_000, 5,
                AdminAuditProperties.DEFAULT_MAX_CONTENT_BYTES);
    }

    private static AdminAuditProperties propertiesWithContentBytes(int maxContentBytes) {
        return new AdminAuditProperties(true, 30_000L, 24, 100_000, 5, maxContentBytes);
    }

    private static String uniqueAction(String prefix) {
        return "AUDIT_" + prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static void insertAuditRow(String action, String reason) {
        jdbc.update("""
                INSERT INTO admin_audit_log (actor_id, actor_role, action, target_type, reason)
                VALUES (?, 'ADMIN', ?, 'USER', ?)
                """, UUID.randomUUID(), action, reason);
    }

    private static UUID insertExportJob(Map<String, Object> filters, int maxRows) {
        return jdbc.queryForObject("""
                INSERT INTO admin_audit_exports (requested_by, filters, purpose, status, max_rows)
                VALUES (?, ?::jsonb, 'worker fixture', 'QUEUED', ?)
                RETURNING id
                """, UUID.class, UUID.randomUUID(), objectMapper.valueToTree(filters).toString(), maxRows);
    }

    private static Map<String, Object> exportRow(UUID exportId) {
        return jdbc.queryForMap("""
                SELECT status, error, content, byte_size, row_count, processed_rows, total_rows
                FROM admin_audit_exports WHERE id = ?
                """, exportId);
    }

    private static int countByStatus(String status) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM admin_audit_exports WHERE status = ?", Integer.class, status);
        return count == null ? 0 : count;
    }
}
