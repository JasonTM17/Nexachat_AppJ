package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.admin.model.AdminAuditExportJob;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/** Integration coverage for P2.8 audit compliance (cursor/export/views/governance/chain). */
class AdminAuditGovernanceIT extends SecurityITBase {

    @Autowired
    private AdminAuditExportJob exportJob;

    @BeforeEach
    void cleanGovernanceRows() {
        jdbcTemplate.update("DELETE FROM admin_audit_exports");
        jdbcTemplate.update("DELETE FROM admin_broadcast_history");
    }

    @AfterEach
    void resetGovernancePolicy() {
        jdbcTemplate.update("""
                UPDATE admin_audit_governance
                SET retention_days = 365, archive_enabled = FALSE, archive_after_days = 90,
                    revision = revision + 1
                WHERE id = 1
                """);
    }

    @Test
    void auditListRequiresPurposeCursorPaginatesAndRecordsOneThrottledReadRow() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        String action = "AUDIT_PAGE_" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 5; i++) {
            UUID target = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO admin_audit_log
                        (actor_id, actor_role, action, target_type, target_id, reason)
                    VALUES (?, 'ADMIN', ?, 'USER', ?, ?)
                    """, admin.userId(), action, target.toString(), "page probe " + i);
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM admin_audit_log WHERE action = ? ORDER BY id DESC", Long.class, action);
        assertThat(ids).hasSize(5);

        // Missing purpose is rejected before any read.
        getWithAuth("/api/v1/admin/audit?action=" + action, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth("/api/v1/admin/audit?action=" + action + "&purpose=compliance&afterId=0",
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=compliance&cursor=bogus&afterId=5", admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Offset-mode first page stays compatible and exposes a keyset cursor.
        MvcResult firstResult = getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=compliance&size=2", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(ids.get(0)))
                .andExpect(jsonPath("$.nextAfterId").value(ids.get(1)))
                .andReturn();
        JsonNode first = objectMapper.readTree(firstResult.getResponse().getContentAsString());
        String cursor = first.path("nextCursor").asText();
        assertThat(cursor).isNotBlank();

        MvcResult secondResult = getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=compliance&size=2&cursor=" + cursor, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(ids.get(2)))
                .andExpect(jsonPath("$.items[1].id").value(ids.get(3)))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andReturn();
        String nextCursor = objectMapper.readTree(secondResult.getResponse().getContentAsString())
                .path("nextCursor").asText();

        getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=compliance&size=2&cursor=" + nextCursor, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(ids.get(4)))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        // Numeric afterId keyset page.
        getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=compliance&size=10&afterId=" + ids.get(2), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(ids.get(3)))
                .andExpect(jsonPath("$.items[1].id").value(ids.get(4)));

        // One throttled AUDIT_READ row for the repeated actor/purpose/filter.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_READ' AND actor_id = ? AND reason = 'compliance'
                  AND detail->>'action' = ?
                """, Integer.class, admin.userId(), action)).isOne();
        // A different purpose records its own evidence row.
        getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=security_review&size=2", admin.accessToken())
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_READ' AND actor_id = ? AND reason = 'security_review'
                  AND detail->>'action' = ?
                """, Integer.class, admin.userId(), action)).isOne();

        // Moderators may read (with purpose) but cannot export; rejected purpose never audits.
        getWithAuth("/api/v1/admin/audit?action=" + action
                        + "&purpose=moderation_review", moderator.accessToken())
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_READ' AND actor_id = ? AND reason = 'moderation_review'
                """, Integer.class, moderator.userId())).isOne();
        getWithAuth("/api/v1/admin/audit/export?purpose=compliance", moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
    }

    @Test
    void asyncExportLifecycleIsBoundToRequesterAndSavedViewsCrudIsIsolated() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered otherAdmin = register(ItPhoneRanges.nextPhone(getClass()));
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", otherAdmin.userId());
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        String action = "AUDIT_ASYNC_" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 3; i++) {
            jdbcTemplate.update("""
                    INSERT INTO admin_audit_log
                        (actor_id, actor_role, action, target_type, target_id, reason)
                    VALUES (?, 'ADMIN', ?, 'USER', ?, ?)
                    """, admin.userId(), action, UUID.randomUUID().toString(), "async probe " + i);
        }

        postJson("/api/v1/admin/audit/exports",
                Map.of("purpose", "compliance check", "action", action), moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        postJson("/api/v1/admin/audit/exports", Map.of("action", action), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/audit/exports",
                Map.of("purpose", "compliance check", "action", action, "maxRows", 0),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/audit/exports",
                Map.of("purpose", "compliance check", "action", action, "maxRows", 100001),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/audit/exports", Map.of("purpose", "compliance check",
                        "from", "2026-12-31T00:00:00Z", "to", "2026-12-01T00:00:00Z"),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        MvcResult created = postJson("/api/v1/admin/audit/exports",
                Map.of("purpose", "compliance check", "action", action, "maxRows", 100),
                admin.accessToken())
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString("/api/v1/admin/audit/exports/")))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.rowCount").value(0))
                .andReturn();
        JsonNode job = objectMapper.readTree(created.getResponse().getContentAsString());
        String jobId = job.path("id").asText();
        assertThat(created.getResponse().getHeader(HttpHeaders.LOCATION))
                .endsWith("/api/v1/admin/audit/exports/" + jobId);
        assertThat(job.has("content")).isFalse();

        // Own-only listing/status; other admins cannot read or download the job.
        getWithAuth("/api/v1/admin/audit/exports", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(jobId));
        getWithAuth("/api/v1/admin/audit/exports", otherAdmin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        getWithAuth("/api/v1/admin/audit/exports/" + jobId, otherAdmin.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        getWithAuth("/api/v1/admin/audit/exports", moderator.accessToken())
                .andExpect(status().isForbidden());
        getWithAuth("/api/v1/admin/audit/exports/" + jobId + "/download", admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONFLICT"));

        assertThat(exportJob.drainQueue()).isEqualTo(1);
        getWithAuth("/api/v1/admin/audit/exports/" + jobId, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.rowCount").value(3))
                .andExpect(jsonPath("$.totalRows").value(3))
                .andExpect(jsonPath("$.processedRows").value(3))
                .andExpect(jsonPath("$.byteSize").isNumber())
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_EXPORT_REQUEST' AND actor_id = ?
                  AND reason = 'compliance check' AND detail->>'exportId' = ?
                  AND (detail->>'maxRows')::int = 100
                """, Integer.class, admin.userId(), jobId)).isOne();

        MvcResult download = getWithAuth("/api/v1/admin/audit/exports/" + jobId + "/download",
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type", matchesPattern("(?i)text/csv;\\s*charset=utf-8")))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"admin-audit-export-" + jobId + ".csv\""))
                .andReturn();
        String csv = download.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(4);
        assertThat(lines[0]).startsWith("id,createdAt,actorId,actorName,actorRole,action");
        assertThat(lines[1]).contains("," + action + ",");
        assertThat(csv).doesNotContain("AUDIT_EXPORT_REQUEST").doesNotContain("AUDIT_EXPORT_DOWNLOAD");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_EXPORT_DOWNLOAD' AND actor_id = ?
                  AND detail->>'exportId' = ? AND detail->>'rowCount' = '3'
                """, Integer.class, admin.userId(), jobId)).isOne();
        getWithAuth("/api/v1/admin/audit/exports/" + jobId, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));

        // Expiry is enforced on download and cleared by housekeeping.
        jdbcTemplate.update("UPDATE admin_audit_exports SET expires_at = now() - interval '1 minute' WHERE id = ?::uuid", jobId);
        getWithAuth("/api/v1/admin/audit/exports/" + jobId + "/download", admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONFLICT"));
        exportJob.drainQueue();
        getWithAuth("/api/v1/admin/audit/exports/" + jobId, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.byteSize").doesNotExist());

        // Saved views: per-user CRUD with validated filters and audited mutations.
        String viewName = "Suspended " + UUID.randomUUID().toString().substring(0, 6);
        postJson("/api/v1/admin/audit/views", Map.of("name", viewName,
                        "filters", Map.of("action", "USER_SUSPEND")), moderator.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(viewName))
                .andExpect(jsonPath("$.filters.action").value("USER_SUSPEND"));
        postJson("/api/v1/admin/audit/views", Map.of("name", viewName), moderator.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONFLICT"));
        postJson("/api/v1/admin/audit/views", Map.of("name", "x".repeat(101)), moderator.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/audit/views", Map.of("name", "Bad filter",
                        "filters", Map.of("bogus", "1")), moderator.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        MvcResult viewCreated = postJson("/api/v1/admin/audit/views", Map.of("name", name2(viewName),
                        "filters", Map.of("action", "USER_WARN", "actorId", moderator.userId().toString())),
                moderator.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        String viewId = objectMapper.readTree(viewCreated.getResponse().getContentAsString())
                .path("id").asText();
        getWithAuth("/api/v1/admin/audit/views", moderator.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        getWithAuth("/api/v1/admin/audit/views", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Another user cannot update or delete someone else's view.
        mockMvc.perform(put("/api/v1/admin/audit/views/" + viewId)
                        .header("Authorization", "Bearer " + admin.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Hijacked"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        mockMvc.perform(put("/api/v1/admin/audit/views/" + viewId)
                        .header("Authorization", "Bearer " + moderator.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Renamed view",
                                "filters", Map.of("targetType", "USER")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed view"))
                .andExpect(jsonPath("$.filters.targetType").value("USER"));
        mockMvc.perform(delete("/api/v1/admin/audit/views/" + viewId)
                        .header("Authorization", "Bearer " + moderator.accessToken()))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/admin/audit/views/" + viewId)
                        .header("Authorization", "Bearer " + moderator.accessToken()))
                .andExpect(status().isNotFound());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ? AND target_type = 'AUDIT_VIEW' AND target_id = ?
                  AND action IN ('AUDIT_VIEW_CREATE', 'AUDIT_VIEW_UPDATE', 'AUDIT_VIEW_DELETE')
                """, Integer.class, moderator.userId(), viewId)).isEqualTo(3);
    }

    private static String name2(String base) {
        return base.length() <= 96 ? base + " 2" : base.substring(0, 90) + " 2";
    }

    @Test
    void governancePolicyArchiveSnapshotsAndHashChainVerificationWork() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());

        MvcResult policyResult = getWithAuth("/api/v1/admin/audit/governance", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retentionDays").value(365))
                .andExpect(jsonPath("$.archiveEnabled").value(false))
                .andExpect(jsonPath("$.archiveAfterDays").value(90))
                .andReturn();
        JsonNode policy = objectMapper.readTree(policyResult.getResponse().getContentAsString());
        long revision = policy.path("revision").asLong();
        assertThat(revision).isGreaterThanOrEqualTo(1);
        getWithAuth("/api/v1/admin/audit/governance", moderator.accessToken())
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/admin/audit/governance")
                        .header("Authorization", "Bearer " + moderator.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "retentionDays", 730, "archiveEnabled", false,
                                "archiveAfterDays", 120))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        putPolicy(admin, Map.of("retentionDays", 730, "archiveEnabled", false,
                "archiveAfterDays", 800, "expectedRevision", revision,
                "reason", "invalid archive window"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        putPolicy(admin, Map.of("retentionDays", 730, "archiveEnabled", false,
                "archiveAfterDays", 120, "expectedRevision", revision - 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONFLICT"));
        MvcResult updated = putPolicy(admin, Map.of("retentionDays", 730, "archiveEnabled", false,
                "archiveAfterDays", 120, "expectedRevision", revision, "reason", "policy tune"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retentionDays").value(730))
                .andExpect(jsonPath("$.archiveAfterDays").value(120))
                .andExpect(jsonPath("$.revision").value(revision + 1))
                .andReturn();
        long nextRevision = objectMapper.readTree(updated.getResponse().getContentAsString())
                .path("revision").asLong();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_GOVERNANCE_UPDATE' AND actor_id = ?
                  AND reason = 'policy tune'
                  AND (detail->'updated'->>'retentionDays')::int = 730
                """, Integer.class, admin.userId())).isOne();

        // Archive disabled by policy -> conflict.
        postJson("/api/v1/admin/audit/archive", Map.of("reason", "attempt"), admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONFLICT"));
        putPolicy(admin, Map.of("retentionDays", 730, "archiveEnabled", true,
                "archiveAfterDays", 30, "expectedRevision", nextRevision))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archiveEnabled").value(true))
                .andExpect(jsonPath("$.archiveAfterDays").value(30));

        String oldAction = "AUDIT_OLD_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log
                    (actor_id, actor_role, action, target_type, target_id, reason, created_at)
                VALUES (?, 'ADMIN', ?, 'USER', ?, 'old audit row', now() - interval '60 days')
                """, admin.userId(), oldAction, UUID.randomUUID().toString());

        postJson("/api/v1/admin/audit/archive/preview", Map.of(), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/audit/archive/preview", Map.of("reason", "archive review"),
                moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        postJson("/api/v1/admin/audit/archive/preview", Map.of("reason", "archive review"),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archiveAfterDays").value(30))
                .andExpect(jsonPath("$.archiveEnabled").value(true))
                .andExpect(jsonPath("$.cutoff").isNotEmpty())
                .andExpect(jsonPath("$.eligibleRows").isNumber())
                .andReturn();
        JsonNode preview = objectMapper.readTree(postJson("/api/v1/admin/audit/archive/preview",
                        Map.of("reason", "archive review"), admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(preview.path("eligibleRows").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(preview.path("minId").isNumber()).isTrue();
        assertThat(preview.path("maxId").isNumber()).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_ARCHIVE_PREVIEW' AND actor_id = ?
                  AND reason = 'archive review'
                """, Integer.class, admin.userId())).isGreaterThanOrEqualTo(2);

        MvcResult archiveRun = postJson("/api/v1/admin/audit/archive",
                Map.of("reason", "external retention snapshot", "maxRows", 10), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rowCount").isNumber())
                .andExpect(jsonPath("$.batchId").isNotEmpty())
                .andExpect(jsonPath("$.manifestHash").isString())
                .andReturn();
        JsonNode batch = objectMapper.readTree(archiveRun.getResponse().getContentAsString());
        String batchId = batch.path("batchId").asText();
        int rowCount = batch.path("rowCount").asInt();
        long fromId = batch.path("fromId").asLong();
        assertThat(rowCount).isBetween(1, 10);
        assertThat(batch.path("manifestHash").asText()).matches("[0-9a-f]{64}");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT manifest_hash = encode(digest(content, 'sha256'), 'hex')
                   AND row_count = ?
                   AND (length(content) - length(replace(content, E'\\n', ''))) = row_count
                FROM admin_audit_archive_batches WHERE id = ?::uuid
                """, Boolean.class, rowCount, batchId)).isTrue();
        // Source rows remain in the immutable audit log (no DELETE).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE id = ?", Integer.class, fromId)).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_ARCHIVE_CREATE' AND actor_id = ?
                  AND detail->>'batchId' = ? AND (detail->>'sourceRowsDeleted')::boolean = false
                """, Integer.class, admin.userId(), batchId)).isOne();

        MvcResult batches = getWithAuth("/api/v1/admin/audit/archive/batches", moderator.accessToken())
                .andExpect(status().isOk())
                .andReturn();
        JsonNode batchList = objectMapper.readTree(batches.getResponse().getContentAsString());
        JsonNode listed = null;
        for (JsonNode node : batchList) {
            if (batchId.equals(node.path("id").asText())) {
                listed = node;
            }
        }
        assertThat(listed).isNotNull();
        assertThat(listed.has("content")).isFalse();

        // Chain verification: full chain is valid; range checks detect tampering.
        getWithAuth("/api/v1/admin/audit/chain/verify?purpose=integrity_audit", moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getWithAuth("/api/v1/admin/audit/chain/verify", admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth("/api/v1/admin/audit/chain/verify?purpose=integrity_audit&fromId=0",
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth("/api/v1/admin/audit/chain/verify?purpose=integrity_audit&fromId=5&toId=2",
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth("/api/v1/admin/audit/chain/verify?purpose=integrity_audit", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.checked").isNumber())
                .andExpect(jsonPath("$.breakId").doesNotExist());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'AUDIT_CHAIN_VERIFY' AND actor_id = ?
                  AND reason = 'integrity_audit'
                """, Integer.class, admin.userId())).isOne();

        String tamperAction = "AUDIT_TAMPER_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("""
                INSERT INTO admin_audit_log
                    (actor_id, actor_role, action, target_type, target_id, reason)
                VALUES (?, 'ADMIN', ?, 'USER', ?, 'original reason')
                """, admin.userId(), tamperAction, UUID.randomUUID().toString());
        long tamperId = jdbcTemplate.queryForObject(
                "SELECT id FROM admin_audit_log WHERE action = ? ORDER BY id DESC LIMIT 1",
                Long.class, tamperAction);
        try {
            jdbcTemplate.execute("ALTER TABLE admin_audit_log DISABLE TRIGGER admin_audit_log_no_update");
            jdbcTemplate.update("UPDATE admin_audit_log SET reason = 'tampered' WHERE id = ?", tamperId);
        } finally {
            jdbcTemplate.execute("ALTER TABLE admin_audit_log ENABLE TRIGGER admin_audit_log_no_update");
        }
        getWithAuth("/api/v1/admin/audit/chain/verify?purpose=tamper_check&fromId=" + tamperId
                        + "&toId=" + tamperId, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.checked").value(0))
                .andExpect(jsonPath("$.breakId").value(tamperId))
                .andExpect(jsonPath("$.reason").value("row_hash_mismatch"));
        try {
            jdbcTemplate.execute("ALTER TABLE admin_audit_log DISABLE TRIGGER admin_audit_log_no_update");
            jdbcTemplate.update("UPDATE admin_audit_log SET reason = 'original reason' WHERE id = ?", tamperId);
        } finally {
            jdbcTemplate.execute("ALTER TABLE admin_audit_log ENABLE TRIGGER admin_audit_log_no_update");
        }
        getWithAuth("/api/v1/admin/audit/chain/verify?purpose=restore_check&fromId=" + tamperId
                        + "&toId=" + tamperId, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.checked").value(1))
                .andExpect(jsonPath("$.breakId").doesNotExist());
    }

    private org.springframework.test.web.servlet.ResultActions putPolicy(
            Registered admin, Map<String, Object> body) throws Exception {
        return mockMvc.perform(put("/api/v1/admin/audit/governance")
                .header("Authorization", "Bearer " + admin.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }
}
