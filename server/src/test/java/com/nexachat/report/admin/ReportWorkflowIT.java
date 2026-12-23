package com.nexachat.report.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P1.1/P2.5 admin report workflow: resolution provenance and revision
 * conflicts, timelines/notes, bulk per-target results, overdue/SLA summary,
 * message evidence disclosure guards and note moderation provenance.
 */
@TestPropertySource(properties = "nexachat.notes.enabled=true")
class ReportWorkflowIT extends FeatureItSupport {

    @BeforeEach
    void enableWeb() {
        enableSocialFeatures();
    }

    // --------------------------------------------------------------- helpers

    private UUID insertSafetyReport(UUID reporterId, String targetType, UUID targetId, String status) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO reports (reporter_id, target_type, target_id, reason, details, status)
                VALUES (?, ?, ?, 'SPAM', 'workflow probe', ?) RETURNING id
                """, UUID.class, reporterId, targetType, targetId, status);
    }

    private UUID createPost(Actor author, String body) throws Exception {
        return UUID.fromString(json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", body, "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
    }

    private UUID createFeedReport(Actor reporter, String targetType, UUID targetId) throws Exception {
        return UUID.fromString(json(postAs(reporter, "/api/v1/reports", Map.of(
                "targetType", targetType, "targetId", targetId.toString(), "reason", "SPAM"))
                .andExpect(status().isCreated())).get("id").asText());
    }

    private static JsonNode item(JsonNode page, UUID id) {
        for (JsonNode node : page.path("items")) {
            if (id.toString().equals(node.path("id").asText())) {
                return node;
            }
        }
        throw new AssertionError("Report " + id + " missing from page");
    }

    private static JsonNode result(JsonNode bulk, UUID id) {
        for (JsonNode node : bulk.path("results")) {
            if (id.toString().equals(node.path("reportId").asText())) {
                return node;
            }
        }
        throw new AssertionError("Report " + id + " missing from bulk result");
    }

    // ----------------------------------------------------------- resolution

    @Test
    void safetyResolvePersistsMetadataRejectsSecondResolveAndRevisionConflicts() throws Exception {
        Actor admin = withRole(newUser("Safety Admin"), "ADMIN");
        Actor reporter = newUser("Safety Reporter");
        Actor target = newUser("Safety Target");
        UUID reportId = insertSafetyReport(reporter.id(), "USER", target.id(), "OPEN");

        JsonNode initial = json(getAs(admin, "/api/v1/admin/reports?status=OPEN")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        JsonNode before = item(initial, reportId);
        assertThat(before.path("resolvedBy").isNull()).isTrue();
        assertThat(before.path("resolvedByName").isNull()).isTrue();
        assertThat(before.path("resolvedAt").isNull()).isTrue();
        assertThat(before.path("resolutionReason").isNull()).isTrue();
        assertThat(before.path("resolutionRevision").asLong()).isZero();
        assertThat(before.path("updatedAt").isNull()).isFalse();
        assertThat(before.path("overdue").asBoolean()).isFalse();
        assertThat(before.path("slaDueAt").isNull()).isFalse();
        assertThat(initial.path("summary").path("slaHours").asInt()).isEqualTo(24);
        assertThat(initial.path("summary").path("open").asLong()).isGreaterThanOrEqualTo(1);

        // Stale revision and mismatched expectedStatus are conflicts and write nothing.
        postAs(admin, "/api/v1/admin/reports/" + reportId + "/resolve",
                Map.of("status", "REVIEWED", "reason", "Reviewed", "expectedRevision", 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_RESOLUTION_CONFLICT"));
        postAs(admin, "/api/v1/admin/reports/" + reportId + "/resolve",
                Map.of("status", "REVIEWED", "reason", "Reviewed", "expectedStatus", "REVIEWED"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_RESOLUTION_CONFLICT"));
        assertThat(countRows("SELECT count(*) FROM report_events WHERE report_id = ?", reportId)).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_RESOLVE' AND target_id = ?
                """, reportId.toString())).isZero();

        postAs(admin, "/api/v1/admin/reports/" + reportId + "/resolve",
                Map.of("status", "REVIEWED", "reason", "Reviewed evidence",
                        "expectedRevision", 0, "expectedStatus", "OPEN"))
                .andExpect(status().isNoContent());

        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT status, resolved_by, resolved_at, resolution_reason,
                       resolution_revision, updated_at
                FROM reports WHERE id = ?
                """, reportId);
        assertThat(row.get("status")).isEqualTo("REVIEWED");
        assertThat(row.get("resolved_by")).isEqualTo(admin.id());
        assertThat(row.get("resolved_at")).isNotNull();
        assertThat(row.get("resolution_reason")).isEqualTo("Reviewed evidence");
        assertThat(((Number) row.get("resolution_revision")).longValue()).isEqualTo(1L);
        assertThat(row.get("updated_at")).isNotNull();
        assertThat(countRows("""
                SELECT count(*) FROM report_events
                WHERE report_id = ? AND kind = 'RESOLVED' AND actor_id = ? AND body = ?
                """, reportId, admin.id(), "Reviewed evidence")).isOne();

        Map<String, Object> audit = jdbcTemplate.queryForMap("""
                SELECT actor_id, actor_role, reason, detail::text AS detail
                FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_RESOLVE' AND target_id = ?
                """, reportId.toString());
        assertThat(audit.get("actor_id")).isEqualTo(admin.id());
        assertThat(audit.get("reason")).isEqualTo("Reviewed evidence");
        JsonNode detail = objectMapper.readTree((String) audit.get("detail"));
        assertThat(detail.path("previousStatus").asText()).isEqualTo("OPEN");
        assertThat(detail.path("previousRevision").asLong()).isZero();
        assertThat(detail.path("resolutionRevision").asLong()).isEqualTo(1L);
        assertThat(detail.path("resolutionReason").asText()).isEqualTo("Reviewed evidence");
        assertThat(detail.path("resolvedBy").asText()).isEqualTo(admin.id().toString());
        assertThat(detail.path("resolvedAt").asText()).isNotBlank();

        postAs(admin, "/api/v1/admin/reports/" + reportId + "/resolve",
                Map.of("status", "DISMISSED", "reason", "Try again"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_RESOLUTION_CONFLICT"));
        assertThat(((Number) jdbcTemplate.queryForMap(
                "SELECT resolution_revision FROM reports WHERE id = ?", reportId)
                .get("resolution_revision")).longValue()).isEqualTo(1L);
        assertThat(countRows("SELECT count(*) FROM report_events WHERE report_id = ?", reportId)).isOne();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_RESOLVE' AND target_id = ?
                """, reportId.toString())).isOne();

        JsonNode resolved = json(getAs(admin, "/api/v1/admin/reports?status=REVIEWED")
                .andExpect(status().isOk()));
        JsonNode after = item(resolved, reportId);
        assertThat(after.path("resolvedBy").asText()).isEqualTo(admin.id().toString());
        assertThat(after.path("resolvedByName").asText()).isEqualTo("Safety Admin");
        assertThat(after.path("resolvedAt").isNull()).isFalse();
        assertThat(after.path("resolutionReason").asText()).isEqualTo("Reviewed evidence");
        assertThat(after.path("resolutionRevision").asLong()).isEqualTo(1L);
        assertThat(after.path("overdue").asBoolean()).isFalse();
        assertThat(resolved.path("summary").path("reviewed").asLong()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void feedResolvePersistsMetadataRejectsSecondResolveAndRevisionConflicts() throws Exception {
        Actor admin = withRole(newUser("Feed Admin"), "ADMIN");
        Actor author = newUser("Feed Author");
        Actor reporter = newUser("Feed Reporter");
        UUID postId = createPost(author, "reported feed post");
        UUID reportId = createFeedReport(reporter, "POST", postId);

        JsonNode initial = json(getAs(admin, "/api/v1/admin/feed/reports")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        JsonNode before = item(initial, reportId);
        assertThat(before.path("resolutionRevision").asLong()).isZero();
        assertThat(before.path("resolvedBy").isNull()).isTrue();
        assertThat(before.path("overdue").asBoolean()).isFalse();
        assertThat(before.path("slaDueAt").isNull()).isFalse();
        assertThat(initial.path("summary").path("slaHours").asInt()).isEqualTo(24);

        postAs(admin, "/api/v1/admin/feed/reports/" + reportId + "/resolve",
                Map.of("status", "DISMISSED", "reason", "Not abusive",
                        "expectedRevision", 0, "expectedStatus", "OPEN"))
                .andExpect(status().isNoContent());

        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT status, resolved_by, resolved_at, resolution_reason, resolution_revision
                FROM reports WHERE id = ?
                """, reportId);
        assertThat(row.get("status")).isEqualTo("DISMISSED");
        assertThat(row.get("resolved_by")).isEqualTo(admin.id());
        assertThat(row.get("resolved_at")).isNotNull();
        assertThat(row.get("resolution_reason")).isEqualTo("Not abusive");
        assertThat(((Number) row.get("resolution_revision")).longValue()).isEqualTo(1L);
        assertThat(countRows("""
                SELECT count(*) FROM report_events
                WHERE report_id = ? AND kind = 'RESOLVED' AND actor_id = ? AND body = ?
                """, reportId, admin.id(), "Not abusive")).isOne();

        JsonNode detail = objectMapper.readTree(jdbcTemplate.queryForObject("""
                SELECT detail::text FROM admin_audit_log
                WHERE action = 'FEED_REPORT_RESOLVE' AND target_id = ?
                """, String.class, reportId.toString()));
        assertThat(detail.path("previousStatus").asText()).isEqualTo("OPEN");
        assertThat(detail.path("previousRevision").asLong()).isZero();
        assertThat(detail.path("resolutionRevision").asLong()).isEqualTo(1L);
        assertThat(detail.path("resolutionReason").asText()).isEqualTo("Not abusive");
        assertThat(detail.path("resolvedBy").asText()).isEqualTo(admin.id().toString());

        postAs(admin, "/api/v1/admin/feed/reports/" + reportId + "/resolve",
                Map.of("status", "REVIEWED", "reason", "Second try"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_RESOLUTION_CONFLICT"));
        assertThat(((Number) jdbcTemplate.queryForMap(
                "SELECT resolution_revision FROM reports WHERE id = ?", reportId)
                .get("resolution_revision")).longValue()).isEqualTo(1L);
        assertThat(countRows("SELECT count(*) FROM report_events WHERE report_id = ?", reportId)).isOne();

        UUID secondPost = createPost(author, "second reported post");
        UUID secondReport = createFeedReport(reporter, "POST", secondPost);
        postAs(admin, "/api/v1/admin/feed/reports/" + secondReport + "/resolve",
                Map.of("status", "REVIEWED", "expectedRevision", 4))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_RESOLUTION_CONFLICT"));
        postAs(admin, "/api/v1/admin/feed/reports/" + secondReport + "/resolve",
                Map.of("status", "REVIEWED", "expectedStatus", "DISMISSED"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_RESOLUTION_CONFLICT"));

        JsonNode dismissed = json(getAs(admin, "/api/v1/admin/feed/reports?status=DISMISSED")
                .andExpect(status().isOk()));
        JsonNode after = item(dismissed, reportId);
        assertThat(after.path("resolvedBy").asText()).isEqualTo(admin.id().toString());
        assertThat(after.path("resolvedByName").asText()).isEqualTo("Feed Admin");
        assertThat(after.path("resolutionReason").asText()).isEqualTo("Not abusive");
        assertThat(after.path("resolutionRevision").asLong()).isEqualTo(1L);
        assertThat(dismissed.path("summary").path("dismissed").asLong()).isGreaterThanOrEqualTo(1);
    }

    // ------------------------------------------------------ timeline & notes

    @Test
    void timelineAndNotesWorkForBothQueuesWithValidationAndAudit() throws Exception {
        Actor admin = withRole(newUser("Timeline Admin"), "ADMIN");
        Actor reporter = newUser("Timeline Reporter");
        Actor target = newUser("Timeline Target");
        Actor author = newUser("Timeline Author");
        UUID safetyReport = insertSafetyReport(reporter.id(), "USER", target.id(), "OPEN");
        UUID feedPost = createPost(author, "timeline feed post");
        UUID feedReport = createFeedReport(reporter, "POST", feedPost);
        postAs(admin, "/api/v1/admin/reports/" + safetyReport + "/resolve",
                Map.of("status", "REVIEWED", "reason", "Safety resolved"))
                .andExpect(status().isNoContent());
        postAs(admin, "/api/v1/admin/feed/reports/" + feedReport + "/resolve",
                Map.of("status", "REVIEWED", "reason", "Feed resolved"))
                .andExpect(status().isNoContent());

        JsonNode safetyTimeline = json(getAs(admin,
                "/api/v1/admin/reports/" + safetyReport + "/timeline")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(safetyTimeline.path("events")).hasSize(1);
        assertThat(safetyTimeline.path("events").get(0).path("kind").asText()).isEqualTo("RESOLVED");
        assertThat(safetyTimeline.path("events").get(0).path("body").asText()).isEqualTo("Safety resolved");
        assertThat(safetyTimeline.path("events").get(0).path("actorId").asText())
                .isEqualTo(admin.id().toString());
        assertThat(safetyTimeline.path("events").get(0).path("actorName").asText())
                .isEqualTo("Timeline Admin");
        assertThat(safetyTimeline.path("events").get(0).path("detail").path("status").asText())
                .isEqualTo("REVIEWED");
        assertThat(safetyTimeline.path("notes")).isEmpty();

        JsonNode safetyNote = json(postAs(admin, "/api/v1/admin/reports/" + safetyReport + "/notes",
                Map.of("body", "  Follow up with trust team  "))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(safetyNote.path("body").asText()).isEqualTo("Follow up with trust team");
        assertThat(safetyNote.path("actorName").asText()).isEqualTo("Timeline Admin");
        assertThat(safetyNote.path("id").asLong()).isPositive();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_NOTE' AND target_id = ? AND actor_id = ?
                """, safetyReport.toString(), admin.id())).isOne();
        String auditDetail = jdbcTemplate.queryForObject("""
                SELECT detail::text FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_NOTE' AND target_id = ?
                """, String.class, safetyReport.toString());
        assertThat(auditDetail).doesNotContain("Follow up with trust team");

        JsonNode safetyAfterNote = json(getAs(admin,
                "/api/v1/admin/reports/" + safetyReport + "/timeline")
                .andExpect(status().isOk()));
        assertThat(safetyAfterNote.path("events")).hasSize(1);
        assertThat(safetyAfterNote.path("notes")).hasSize(1);
        assertThat(safetyAfterNote.path("notes").get(0).path("body").asText())
                .isEqualTo("Follow up with trust team");
        assertThat(safetyAfterNote.path("notes").get(0).path("actorName").asText())
                .isEqualTo("Timeline Admin");

        postAs(admin, "/api/v1/admin/reports/" + safetyReport + "/notes", Map.of("body", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postAs(admin, "/api/v1/admin/reports/" + safetyReport + "/notes",
                Map.of("body", "x".repeat(2001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postAs(admin, "/api/v1/admin/reports/" + safetyReport + "/notes",
                Map.of("body", "bad\u0000note"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Wrong queue families are 404 and never accept notes.
        getAs(admin, "/api/v1/admin/reports/" + feedReport + "/timeline")
                .andExpect(status().isNotFound());
        getAs(admin, "/api/v1/admin/feed/reports/" + safetyReport + "/timeline")
                .andExpect(status().isNotFound());
        postAs(admin, "/api/v1/admin/reports/" + feedReport + "/notes",
                Map.of("body", "wrong queue"))
                .andExpect(status().isNotFound());
        postAs(admin, "/api/v1/admin/feed/reports/" + safetyReport + "/notes",
                Map.of("body", "wrong queue"))
                .andExpect(status().isNotFound());
        Actor plain = newUser("Timeline Plain");
        getAs(plain, "/api/v1/admin/reports/" + safetyReport + "/timeline")
                .andExpect(status().isForbidden());
        getAs(plain, "/api/v1/admin/feed/reports/" + feedReport + "/timeline")
                .andExpect(status().isForbidden());

        JsonNode feedTimeline = json(getAs(admin,
                "/api/v1/admin/feed/reports/" + feedReport + "/timeline")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(feedTimeline.path("events")).hasSize(1);
        assertThat(feedTimeline.path("events").get(0).path("body").asText()).isEqualTo("Feed resolved");
        JsonNode feedNote = json(postAs(admin, "/api/v1/admin/feed/reports/" + feedReport + "/notes",
                Map.of("body", "Feed note body"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(feedNote.path("body").asText()).isEqualTo("Feed note body");
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'FEED_REPORT_NOTE' AND target_id = ? AND actor_id = ?
                """, feedReport.toString(), admin.id())).isOne();
        JsonNode feedAfterNote = json(getAs(admin,
                "/api/v1/admin/feed/reports/" + feedReport + "/timeline")
                .andExpect(status().isOk()));
        assertThat(feedAfterNote.path("notes")).hasSize(1);
        assertThat(feedAfterNote.path("notes").get(0).path("body").asText()).isEqualTo("Feed note body");
    }

    // ------------------------------------------------------------------ bulk

    @Test
    void safetyBulkResolveAndAssignReturnPerTargetResultsAndAuditEachSuccess() throws Exception {
        Actor admin = withRole(newUser("Bulk Safety Admin"), "ADMIN");
        Actor moderator = withRole(newUser("Bulk Safety Mod"), "MODERATOR");
        Actor reporter = newUser("Bulk Safety Reporter");
        UUID r1 = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "OPEN");
        UUID r2 = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "OPEN");
        UUID alreadyResolved = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "REVIEWED");
        UUID missing = UUID.randomUUID();

        JsonNode resolved = json(postAs(admin, "/api/v1/admin/reports/bulk/resolve",
                Map.of("reportIds", List.of(r1, alreadyResolved, missing, r2),
                        "status", "REVIEWED", "reason", "Bulk review"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(resolved.path("succeeded").asInt()).isEqualTo(2);
        assertThat(resolved.path("failed").asInt()).isEqualTo(2);
        assertThat(resolved.path("results")).hasSize(4);
        assertThat(resolved.path("results").get(0).path("reportId").asText()).isEqualTo(r1.toString());
        assertThat(result(resolved, r1).path("success").asBoolean()).isTrue();
        assertThat(result(resolved, r1).path("outcome").asText()).isEqualTo("RESOLVED");
        assertThat(result(resolved, r2).path("success").asBoolean()).isTrue();
        assertThat(result(resolved, alreadyResolved).path("success").asBoolean()).isFalse();
        assertThat(result(resolved, alreadyResolved).path("outcome").asText()).isEqualTo("CONFLICT");
        assertThat(result(resolved, alreadyResolved).path("errorCode").asText())
                .isEqualTo("REPORT_RESOLUTION_CONFLICT");
        assertThat(result(resolved, missing).path("outcome").asText()).isEqualTo("NOT_FOUND");
        assertThat(result(resolved, missing).path("errorCode").asText()).isEqualTo("NOT_FOUND");

        for (UUID id : List.of(r1, r2)) {
            Map<String, Object> row = jdbcTemplate.queryForMap("""
                    SELECT status, resolved_by, resolution_reason, resolution_revision
                    FROM reports WHERE id = ?
                    """, id);
            assertThat(row.get("status")).isEqualTo("REVIEWED");
            assertThat(row.get("resolved_by")).isEqualTo(admin.id());
            assertThat(row.get("resolution_reason")).isEqualTo("Bulk review");
            assertThat(((Number) row.get("resolution_revision")).longValue()).isEqualTo(1L);
            assertThat(countRows("SELECT count(*) FROM report_events WHERE report_id = ?", id)).isOne();
        }
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_RESOLVE' AND target_id IN (?, ?)
                """, r1.toString(), r2.toString())).isEqualTo(2);

        // Batch input validation.
        postAs(admin, "/api/v1/admin/reports/bulk/resolve",
                Map.of("reportIds", List.of(), "status", "REVIEWED"))
                .andExpect(status().isBadRequest());
        postAs(admin, "/api/v1/admin/reports/bulk/resolve",
                Map.of("reportIds", List.of(r1, r1), "status", "REVIEWED"))
                .andExpect(status().isBadRequest());
        List<UUID> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(UUID.randomUUID());
        }
        postAs(admin, "/api/v1/admin/reports/bulk/resolve",
                Map.of("reportIds", tooMany, "status", "REVIEWED"))
                .andExpect(status().isBadRequest());

        // Bulk claim defaults to the caller; moderator rules still apply per target.
        UUID a1 = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "OPEN");
        UUID a2 = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "OPEN");
        JsonNode claimed = json(postAs(moderator, "/api/v1/admin/reports/bulk/assign",
                Map.of("reportIds", List.of(a1, a2)))
                .andExpect(status().isOk()));
        assertThat(claimed.path("succeeded").asInt()).isEqualTo(2);
        assertThat(result(claimed, a1).path("outcome").asText()).isEqualTo("ASSIGNED");
        assertThat(result(claimed, a2).path("outcome").asText()).isEqualTo("ASSIGNED");
        for (UUID id : List.of(a1, a2)) {
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT assignee_id, assignment_revision FROM reports WHERE id = ?", id);
            assertThat(row.get("assignee_id")).isEqualTo(moderator.id());
            assertThat(((Number) row.get("assignment_revision")).longValue()).isEqualTo(1L);
        }
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_ASSIGN' AND actor_id = ?
                """, moderator.id())).isEqualTo(2);

        JsonNode forbidden = json(postAs(moderator, "/api/v1/admin/reports/bulk/assign",
                Map.of("reportIds", List.of(a1, a2), "assigneeId", admin.id()))
                .andExpect(status().isOk()));
        assertThat(forbidden.path("succeeded").asInt()).isZero();
        assertThat(forbidden.path("failed").asInt()).isEqualTo(2);
        assertThat(result(forbidden, a1).path("outcome").asText()).isEqualTo("FORBIDDEN");
        assertThat(result(forbidden, a1).path("errorCode").asText()).isEqualTo("FORBIDDEN");

        JsonNode released = json(postAs(admin, "/api/v1/admin/reports/bulk/assign",
                Map.of("reportIds", List.of(a1), "release", true))
                .andExpect(status().isOk()));
        assertThat(result(released, a1).path("outcome").asText()).isEqualTo("RELEASED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT assignee_id FROM reports WHERE id = ?", UUID.class, a1)).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT assignment_revision FROM reports WHERE id = ?", Long.class, a1)).isEqualTo(2L);

        JsonNode mixedAssign = json(postAs(admin, "/api/v1/admin/reports/bulk/assign",
                Map.of("reportIds", List.of(r1, a2), "assigneeId", admin.id()))
                .andExpect(status().isOk()));
        assertThat(result(mixedAssign, r1).path("outcome").asText()).isEqualTo("CONFLICT");
        assertThat(result(mixedAssign, r1).path("errorCode").asText()).isEqualTo("REPORT_ASSIGNMENT_CONFLICT");
        assertThat(result(mixedAssign, a2).path("outcome").asText()).isEqualTo("ASSIGNED");
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'SAFETY_REPORT_ASSIGN' AND target_id IN (?, ?)
                """, a1.toString(), a2.toString())).isEqualTo(4);
    }

    @Test
    void feedBulkResolveAndAssignReturnPerTargetResultsAndAuditEachSuccess() throws Exception {
        Actor admin = withRole(newUser("Bulk Feed Admin"), "ADMIN");
        Actor moderator = withRole(newUser("Bulk Feed Mod"), "MODERATOR");
        Actor author = newUser("Bulk Feed Author");
        Actor reporter = newUser("Bulk Feed Reporter");
        UUID p1 = createPost(author, "bulk feed one");
        UUID p2 = createPost(author, "bulk feed two");
        UUID p3 = createPost(author, "bulk feed three");
        UUID f1 = createFeedReport(reporter, "POST", p1);
        UUID f2 = createFeedReport(reporter, "POST", p2);
        UUID f3 = createFeedReport(reporter, "POST", p3);
        jdbcTemplate.update("UPDATE reports SET status = 'REVIEWED' WHERE id = ?", f3);
        UUID missing = UUID.randomUUID();

        JsonNode resolved = json(postAs(admin, "/api/v1/admin/feed/reports/bulk/resolve",
                Map.of("reportIds", List.of(f1, f3, missing, f2),
                        "status", "DISMISSED", "reason", "Feed bulk resolve"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(resolved.path("succeeded").asInt()).isEqualTo(2);
        assertThat(resolved.path("failed").asInt()).isEqualTo(2);
        assertThat(result(resolved, f1).path("outcome").asText()).isEqualTo("RESOLVED");
        assertThat(result(resolved, f2).path("outcome").asText()).isEqualTo("RESOLVED");
        assertThat(result(resolved, f3).path("outcome").asText()).isEqualTo("CONFLICT");
        assertThat(result(resolved, f3).path("errorCode").asText()).isEqualTo("REPORT_RESOLUTION_CONFLICT");
        assertThat(result(resolved, missing).path("outcome").asText()).isEqualTo("NOT_FOUND");
        for (UUID id : List.of(f1, f2)) {
            Map<String, Object> row = jdbcTemplate.queryForMap("""
                    SELECT status, resolved_by, resolution_reason, resolution_revision
                    FROM reports WHERE id = ?
                    """, id);
            assertThat(row.get("status")).isEqualTo("DISMISSED");
            assertThat(row.get("resolved_by")).isEqualTo(admin.id());
            assertThat(row.get("resolution_reason")).isEqualTo("Feed bulk resolve");
            assertThat(((Number) row.get("resolution_revision")).longValue()).isEqualTo(1L);
            assertThat(countRows("SELECT count(*) FROM report_events WHERE report_id = ?", id)).isOne();
        }
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'FEED_REPORT_RESOLVE' AND target_id IN (?, ?)
                """, f1.toString(), f2.toString())).isEqualTo(2);

        Actor secondAuthor = newUser("Bulk Feed Author Two");
        UUID p4 = createPost(secondAuthor, "bulk feed four");
        UUID p5 = createPost(secondAuthor, "bulk feed five");
        UUID f4 = createFeedReport(reporter, "POST", p4);
        UUID f5 = createFeedReport(reporter, "POST", p5);
        JsonNode claimed = json(postAs(moderator, "/api/v1/admin/feed/reports/bulk/assign",
                Map.of("reportIds", List.of(f4, f5)))
                .andExpect(status().isOk()));
        assertThat(claimed.path("succeeded").asInt()).isEqualTo(2);
        assertThat(result(claimed, f4).path("outcome").asText()).isEqualTo("ASSIGNED");
        assertThat(result(claimed, f5).path("outcome").asText()).isEqualTo("ASSIGNED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT assignee_id FROM reports WHERE id = ?", UUID.class, f4)).isEqualTo(moderator.id());
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'FEED_REPORT_ASSIGN' AND actor_id = ?
                """, moderator.id())).isEqualTo(2);

        JsonNode mixed = json(postAs(admin, "/api/v1/admin/feed/reports/bulk/assign",
                Map.of("reportIds", List.of(f1, f4), "assigneeId", admin.id()))
                .andExpect(status().isOk()));
        assertThat(result(mixed, f1).path("outcome").asText()).isEqualTo("CONFLICT");
        assertThat(result(mixed, f1).path("errorCode").asText()).isEqualTo("REPORT_ASSIGNMENT_CONFLICT");
        assertThat(result(mixed, f4).path("outcome").asText()).isEqualTo("ASSIGNED");

        JsonNode released = json(postAs(admin, "/api/v1/admin/feed/reports/bulk/assign",
                Map.of("reportIds", List.of(f5), "release", true))
                .andExpect(status().isOk()));
        assertThat(result(released, f5).path("outcome").asText()).isEqualTo("RELEASED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT assignee_id FROM reports WHERE id = ?", UUID.class, f5)).isNull();
        postAs(admin, "/api/v1/admin/feed/reports/bulk/assign",
                Map.of("reportIds", List.of(f4), "release", true, "assigneeId", admin.id()))
                .andExpect(status().isBadRequest());
    }

    // -------------------------------------------------------- overdue / SLA

    @Test
    void overdueFilterAndSummaryReflectSlaForBothQueues() throws Exception {
        Actor admin = withRole(newUser("Sla Admin"), "ADMIN");
        Actor reporter = newUser("Sla Reporter");
        UUID oldOpen = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "OPEN");
        UUID freshOpen = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "OPEN");
        UUID reviewed = insertSafetyReport(reporter.id(), "USER", UUID.randomUUID(), "REVIEWED");
        jdbcTemplate.update("UPDATE reports SET created_at = now() - interval '30 hours' WHERE id = ?",
                oldOpen);

        JsonNode open = json(getAs(admin, "/api/v1/admin/reports?status=OPEN")
                .andExpect(status().isOk()));
        assertThat(open.path("total").asLong()).isEqualTo(2);
        assertThat(item(open, oldOpen).path("overdue").asBoolean()).isTrue();
        assertThat(item(open, freshOpen).path("overdue").asBoolean()).isFalse();
        assertThat(item(open, oldOpen).path("slaDueAt").isNull()).isFalse();
        JsonNode summary = open.path("summary");
        assertThat(summary.path("open").asLong()).isEqualTo(2);
        assertThat(summary.path("reviewed").asLong()).isEqualTo(1);
        assertThat(summary.path("overdue").asLong()).isEqualTo(1);
        assertThat(summary.path("unassigned").asLong()).isEqualTo(2);
        assertThat(summary.path("total").asLong()).isEqualTo(3);
        assertThat(summary.path("slaHours").asInt()).isEqualTo(24);

        JsonNode overdue = json(getAs(admin, "/api/v1/admin/reports?overdue=true")
                .andExpect(status().isOk()));
        assertThat(overdue.path("total").asLong()).isEqualTo(1);
        assertThat(item(overdue, oldOpen).path("id").asText()).isEqualTo(oldOpen.toString());
        assertThat(overdue.path("summary").path("overdue").asLong()).isEqualTo(1);

        JsonNode widerSla = json(getAs(admin, "/api/v1/admin/reports?overdue=true&slaHours=48")
                .andExpect(status().isOk()));
        assertThat(widerSla.path("total").asLong()).isZero();
        assertThat(widerSla.path("summary").path("overdue").asLong()).isZero();
        assertThat(widerSla.path("summary").path("slaHours").asInt()).isEqualTo(48);

        getAs(admin, "/api/v1/admin/reports?slaHours=0").andExpect(status().isBadRequest());
        getAs(admin, "/api/v1/admin/reports?slaHours=721").andExpect(status().isBadRequest());

        // Feed queue uses the same SLA semantics and content-scoped summary.
        Actor author = newUser("Sla Feed Author");
        UUID oldPost = createPost(author, "old reported post");
        UUID freshPost = createPost(author, "fresh reported post");
        UUID feedOld = createFeedReport(reporter, "POST", oldPost);
        UUID feedFresh = createFeedReport(reporter, "POST", freshPost);
        jdbcTemplate.update("UPDATE reports SET created_at = now() - interval '30 hours' WHERE id = ?",
                feedOld);
        JsonNode feedOverdue = json(getAs(admin, "/api/v1/admin/feed/reports?overdue=true")
                .andExpect(status().isOk()));
        assertThat(feedOverdue.path("total").asLong()).isEqualTo(1);
        assertThat(item(feedOverdue, feedOld).path("overdue").asBoolean()).isTrue();
        assertThat(feedOverdue.path("summary").path("overdue").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(feedOverdue.path("summary").path("slaHours").asInt()).isEqualTo(24);
        JsonNode feedWider = json(getAs(admin, "/api/v1/admin/feed/reports?overdue=true&slaHours=48")
                .andExpect(status().isOk()));
        assertThat(feedWider.path("total").asLong()).isZero();
        // reviewed from the earlier safety fixture did not leak into feed summary
        assertThat(feedOverdue.path("summary").path("reviewed").asLong()).isZero();
        getAs(admin, "/api/v1/admin/feed/reports?slaHours=0").andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------- evidence

    private UUID chat(Actor sender) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO conversations (type, created_by, direct_key)
                VALUES ('DIRECT', ?, ?) RETURNING id
                """, UUID.class, sender.id(), UUID.randomUUID().toString());
    }

    private UUID message(Actor sender, UUID chatId, String content) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id,sender_id,client_message_id,type,content)
                VALUES (?,?,gen_random_uuid(),'TEXT',?) RETURNING id
                """, UUID.class, chatId, sender.id(), content);
    }

    @Test
    void messageReportEvidenceAllowsProtectedDisclosureAndAuditsDenials() throws Exception {
        String plaintext = "private evidence plaintext";
        Actor admin = withRole(newUser("Evidence Admin"), "ADMIN");
        Actor moderator = withRole(newUser("Evidence Mod"), "MODERATOR");
        Actor sender = newUser("Evidence Sender");
        Actor reporter = newUser("Evidence Reporter");
        UUID chatId = chat(sender);
        UUID messageId = message(sender, chatId, plaintext);
        UUID reportId = insertSafetyReport(reporter.id(), "MESSAGE", messageId, "OPEN");
        String path = "/api/v1/admin/reports/" + reportId + "/evidence";
        Map<String, Object> payload = Map.of("purpose", "HARASSMENT", "reason", "Review case 12");

        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isUnauthorized());
        postAs(reporter, path, payload).andExpect(status().isForbidden());
        postAs(moderator, path, payload)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'REPORT_EVIDENCE_VIEW_DENIED' AND actor_id = ?
                  AND target_id = ? AND detail->>'denied' = 'not-admin'
                  AND detail::text NOT LIKE ?
                """, moderator.id(), reportId.toString(), "%" + plaintext + "%")).isOne();

        postAsWithStepUp(admin, path, Map.of("purpose", "OTHER", "reason", "Review"),
                "CONTENT_REVEAL")
                .andExpect(status().isBadRequest());
        postAsWithStepUp(admin, path, Map.of("purpose", "HARASSMENT", "reason", "  "),
                "CONTENT_REVEAL")
                .andExpect(status().isBadRequest());

        JsonNode evidence = json(postAsWithStepUp(admin, path, payload, "CONTENT_REVEAL")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(evidence.path("content").asText()).isEqualTo(plaintext);
        assertThat(evidence.path("reportId").asText()).isEqualTo(reportId.toString());
        assertThat(evidence.path("messageId").asText()).isEqualTo(messageId.toString());
        assertThat(evidence.path("senderId").asText()).isEqualTo(sender.id().toString());
        assertThat(evidence.path("conversationId").asText()).isEqualTo(chatId.toString());
        assertThat(evidence.path("purpose").asText()).isEqualTo("HARASSMENT");
        assertThat(evidence.path("expiresAt").isNull()).isTrue();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'REPORT_EVIDENCE_VIEW' AND actor_id = ? AND actor_role = 'ADMIN'
                  AND target_id = ? AND reason = 'Review case 12'
                  AND detail->>'purpose' = 'HARASSMENT'
                  AND detail->>'messageId' = ?
                  AND detail::text NOT LIKE ?
                """, admin.id(), reportId.toString(), messageId.toString(), "%" + plaintext + "%"))
                .isOne();

        // Non-MESSAGE targets and missing reports never disclose content.
        UUID userReport = insertSafetyReport(reporter.id(), "USER", sender.id(), "OPEN");
        postAsWithStepUp(admin, "/api/v1/admin/reports/" + userReport + "/evidence", payload,
                "CONTENT_REVEAL")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'REPORT_EVIDENCE_VIEW_DENIED' AND target_id = ?
                  AND detail->>'denied' = 'unsupported-target'
                """, userReport.toString())).isOne();
        UUID feedReport = jdbcTemplate.queryForObject("""
                INSERT INTO reports (reporter_id, target_type, target_id, reason,
                                     note_author_id, note_revision)
                VALUES (?, 'NOTE', ?, 'SPAM', ?, 1) RETURNING id
                """, UUID.class, reporter.id(), UUID.randomUUID(), sender.id());
        postAsWithStepUp(admin, "/api/v1/admin/reports/" + feedReport + "/evidence", payload,
                "CONTENT_REVEAL")
                .andExpect(status().isForbidden());
        UUID missing = UUID.randomUUID();
        postAsWithStepUp(admin, "/api/v1/admin/reports/" + missing + "/evidence", payload,
                "CONTENT_REVEAL")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));

        // Every disclosure protection is rechecked live. The admin rate budget is
        // 10/min: one success + USER/NOTE/missing probes + six blocked probes = 10.
        String[] block = {
                "UPDATE conversations SET e2ee_enabled = true WHERE id = ?",
                "INSERT INTO conversation_ai_opt_outs(conversation_id, user_id) VALUES (?, ?)",
                "UPDATE messages SET peer_suppressed = true WHERE id = ?",
                "UPDATE messages SET expires_at = now() - interval '1 minute' WHERE id = ?",
                "UPDATE messages SET encryption = 'E2EE_V1', e2ee_envelopes = '[]' WHERE id = ?",
                "UPDATE messages SET deleted_at = now(), content = NULL WHERE id = ?"
        };
        for (int i = 0; i < block.length; i++) {
            switch (i) {
                case 0 -> jdbcTemplate.update(block[i], chatId);
                case 1 -> jdbcTemplate.update(block[i], chatId, sender.id());
                case 2, 3, 4, 5 -> jdbcTemplate.update(block[i], messageId);
                default -> throw new IllegalStateException("unexpected probe " + i);
            }
            int expectedDenials = i + 1;
            postAsWithStepUp(admin, path, payload, "CONTENT_REVEAL")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
            assertThat(countRows("""
                    SELECT count(*) FROM admin_audit_log
                    WHERE action = 'REPORT_EVIDENCE_VIEW_DENIED' AND target_id = ?
                      AND detail->>'denied' = 'unavailable'
                      AND detail::text NOT LIKE ?
                    """, reportId.toString(), "%" + plaintext + "%"))
                    .isEqualTo(expectedDenials);
            switch (i) {
                case 0 -> jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = false WHERE id = ?", chatId);
                case 1 -> jdbcTemplate.update(
                        "DELETE FROM conversation_ai_opt_outs WHERE conversation_id = ? AND user_id = ?",
                        chatId, sender.id());
                case 2 -> jdbcTemplate.update("UPDATE messages SET peer_suppressed = false WHERE id = ?", messageId);
                case 3 -> jdbcTemplate.update("UPDATE messages SET expires_at = NULL WHERE id = ?", messageId);
                case 4 -> jdbcTemplate.update(
                        "UPDATE messages SET encryption = NULL, e2ee_envelopes = NULL WHERE id = ?", messageId);
                default -> jdbcTemplate.update(
                        "UPDATE messages SET deleted_at = NULL, content = ? WHERE id = ?", plaintext, messageId);
            }
        }
    }

    @Test
    void reportEvidenceIsRateLimitedAndAudited() throws Exception {
        String plaintext = "rate limited evidence";
        Actor admin = withRole(newUser("Rate Evidence Admin"), "ADMIN");
        Actor sender = newUser("Rate Evidence Sender");
        Actor reporter = newUser("Rate Evidence Reporter");
        UUID chatId = chat(sender);
        UUID messageId = message(sender, chatId, plaintext);
        UUID reportId = insertSafetyReport(reporter.id(), "MESSAGE", messageId, "OPEN");
        String path = "/api/v1/admin/reports/" + reportId + "/evidence";
        Map<String, Object> payload = Map.of("purpose", "SECURITY", "reason", "Repeated review");
        for (int i = 0; i < 10; i++) {
            postAsWithStepUp(admin, path, payload, "CONTENT_REVEAL").andExpect(status().isOk());
        }
        postAsWithStepUp(admin, path, payload, "CONTENT_REVEAL")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'REPORT_EVIDENCE_VIEW_DENIED' AND actor_id = ?
                  AND target_id = ? AND detail->>'denied' = 'rate-limited'
                """, admin.id(), reportId.toString())).isOne();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'REPORT_EVIDENCE_VIEW' AND actor_id = ? AND target_id = ?
                """, admin.id(), reportId.toString())).isEqualTo(10);
    }

    // ------------------------------------------------------ note provenance

    @Test
    void noteModerationPersistsProvenanceAndReturnsItInQueue() throws Exception {
        Actor author = newUser("Provenance Author");
        Actor reader = newUser("Provenance Reader");
        Actor moderator = withRole(newUser("Provenance Mod"), "MODERATOR");
        UUID noteId = UUID.fromString(json(putAs(author, "/api/v1/notes/me",
                Map.of("text", "Synthetic note reported verbatim", "audience", "EVERYONE"))
                .andExpect(status().isOk())).get("id").asText());
        JsonNode notes = json(getAs(reader, "/api/v1/notes").andExpect(status().isOk())).path("notes");
        String version = null;
        for (JsonNode note : notes) {
            if (noteId.toString().equals(note.path("id").asText())) {
                version = note.path("reportVersion").asText();
            }
        }
        assertThat(version).isNotBlank();
        UUID reportId = UUID.fromString(json(postAs(reader, "/api/v1/reports", Map.of(
                "targetType", "NOTE", "targetId", noteId.toString(),
                "expectedNoteVersion", version, "reason", "HARASSMENT"))
                .andExpect(status().isCreated())).get("id").asText());

        JsonNode before = item(json(getAs(moderator, "/api/v1/admin/feed/reports?content=NOTE")
                .andExpect(status().isOk())), reportId);
        assertThat(before.path("hiddenBy").isNull()).isTrue();
        assertThat(before.path("hiddenReason").isNull()).isTrue();
        assertThat(before.path("hiddenAt").isNull()).isTrue();
        assertThat(before.path("targetHidden").asBoolean()).isFalse();

        postAs(moderator, "/api/v1/admin/feed/reports/" + reportId + "/note/hide",
                Map.of("reason", "Abuse confirmed"))
                .andExpect(status().isNoContent());
        Map<String, Object> hidden = jdbcTemplate.queryForMap("""
                SELECT hidden_at, hidden_by, hidden_reason FROM account_notes WHERE id = ?
                """, noteId);
        assertThat(hidden.get("hidden_at")).isNotNull();
        assertThat(hidden.get("hidden_by")).isEqualTo(moderator.id());
        assertThat(hidden.get("hidden_reason")).isEqualTo("Abuse confirmed");

        JsonNode afterHide = item(json(getAs(moderator, "/api/v1/admin/feed/reports?content=NOTE")
                .andExpect(status().isOk())), reportId);
        assertThat(afterHide.path("targetHidden").asBoolean()).isTrue();
        assertThat(afterHide.path("hiddenBy").asText()).isEqualTo(moderator.id().toString());
        assertThat(afterHide.path("hiddenByName").asText()).isEqualTo("Provenance Mod");
        assertThat(afterHide.path("hiddenReason").asText()).isEqualTo("Abuse confirmed");
        assertThat(afterHide.path("hiddenAt").isNull()).isFalse();

        postAs(moderator, "/api/v1/admin/feed/reports/" + reportId + "/note/unhide",
                Map.of("reason", "Restored on review"))
                .andExpect(status().isNoContent());
        Map<String, Object> restored = jdbcTemplate.queryForMap("""
                SELECT hidden_at, hidden_by, hidden_reason FROM account_notes WHERE id = ?
                """, noteId);
        assertThat(restored.get("hidden_at")).isNull();
        assertThat(restored.get("hidden_by")).isNull();
        assertThat(restored.get("hidden_reason")).isNull();
        JsonNode afterUnhide = item(json(getAs(moderator, "/api/v1/admin/feed/reports?content=NOTE")
                .andExpect(status().isOk())), reportId);
        assertThat(afterUnhide.path("targetHidden").asBoolean()).isFalse();
        assertThat(afterUnhide.path("hiddenBy").isNull()).isTrue();
        assertThat(afterUnhide.path("hiddenReason").isNull()).isTrue();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'NOTE_REPORT_HIDE' AND reason = 'Abuse confirmed'
                """)).isOne();
        assertThat(countRows("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'NOTE_REPORT_UNHIDE' AND reason = 'Restored on review'
                """)).isOne();
    }
}
