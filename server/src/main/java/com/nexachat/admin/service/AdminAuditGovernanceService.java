package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.config.AdminAuditProperties;
import com.nexachat.admin.dto.AdminAuditRequests;
import com.nexachat.admin.model.AdminLiveRole;
/**
 * Audit governance: retention/archive policy, append-only archive snapshots
 * and hash-chain verification.
 *
 * <p><b>Retention honesty:</b> the source {@code admin_audit_log} stays
 * immutable (V36 DELETE trigger). An archive run copies eligible old rows into
 * an attested JSONL snapshot batch with a SHA-256 manifest hash and never
 * deletes source rows; expiring source data is an owner/DBA action outside the
 * application.
 */
@Service
public class AdminAuditGovernanceService {

    private static final String GENESIS_HASH = "0".repeat(64);
    private static final int CHAIN_CHUNK_SIZE = 1000;
    private static final int DEFAULT_ARCHIVE_MAX_ROWS = 10_000;
    private static final long POLICY_UPDATES_PER_MINUTE = 20;
    private static final long ARCHIVE_PREVIEWS_PER_MINUTE = 10;
    private static final long ARCHIVE_RUNS_PER_MINUTE = 5;
    private static final long CHAIN_VERIFIES_PER_MINUTE = 10;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final ObjectMapper objectMapper;

    public AdminAuditGovernanceService(JdbcTemplate jdbc, AdminAuditService audit,
                                       QuotaStore limits, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
        this.objectMapper = objectMapper;
    }

    public record GovernancePolicy(int retentionDays, boolean archiveEnabled,
                                   int archiveAfterDays, long revision, UUID updatedBy,
                                   Instant updatedAt) {
    }

    public record UpdatePolicyRequest(Integer retentionDays, Boolean archiveEnabled,
                                      Integer archiveAfterDays, Long expectedRevision,
                                      String reason) {
    }

    public record ArchivePreviewRequest(String reason) {
    }

    public record ArchiveRunRequest(String reason, Integer maxRows) {
    }

    public record ArchivePreview(int archiveAfterDays, Instant cutoff, long eligibleRows,
                                 Long minId, Long maxId, Instant oldestCreatedAt,
                                 Instant newestCreatedAt, boolean archiveEnabled,
                                 int maxRowsPerBatch, String sourceRetentionNote) {
    }

    public record ArchiveRunResult(UUID batchId, int rowCount, Long fromId, Long toId,
                                   String manifestHash, Instant createdAt, String note) {
    }

    public record ArchiveBatchSummary(UUID id, UUID requestedBy, long fromId, long toId,
                                      int rowCount, String manifestHash, Instant createdAt,
                                      Instant expiresAt) {
    }

    public record ChainVerifyResult(boolean valid, int checked, Long fromId, Long toId,
                                    Long breakId, String reason) {
    }

    @Transactional(readOnly = true)
    public GovernancePolicy getPolicy(UUID actorId) {
        AdminLiveRole.requireActiveStaff(jdbc, actorId);
        return loadPolicy(false);
    }

    @Transactional
    public GovernancePolicy updatePolicy(UUID actorId, UpdatePolicyRequest request, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        consume("audit-governance:" + actorId, POLICY_UPDATES_PER_MINUTE,
                "Too many governance policy updates");
        if (request == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Request body is required");
        }
        if (request.retentionDays() == null || request.archiveEnabled() == null
                || request.archiveAfterDays() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "retentionDays, archiveEnabled and archiveAfterDays are required");
        }
        int retentionDays = request.retentionDays();
        int archiveAfterDays = request.archiveAfterDays();
        if (retentionDays < 1 || retentionDays > 3650) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "retentionDays must be between 1 and 3650");
        }
        if (archiveAfterDays < 1 || archiveAfterDays > 3650) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "archiveAfterDays must be between 1 and 3650");
        }
        if (archiveAfterDays > retentionDays) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "archiveAfterDays must not exceed retentionDays");
        }
        String reason = AdminAuditRequests.optionalReason(request.reason());
        boolean archiveEnabled = request.archiveEnabled();

        GovernancePolicy previous = loadPolicy(true);
        if (request.expectedRevision() != null
                && request.expectedRevision() != previous.revision()) {
            throw ApiException.of(ApiErrorCode.CONFLICT, "Governance policy revision is stale");
        }
        GovernancePolicy updated = jdbc.query("""
                UPDATE admin_audit_governance
                SET retention_days = ?, archive_enabled = ?, archive_after_days = ?,
                    revision = revision + 1, updated_by = ?, updated_at = now()
                WHERE id = 1
                RETURNING retention_days, archive_enabled, archive_after_days, revision,
                          updated_by, updated_at
                """, this::mapPolicy, retentionDays, archiveEnabled, archiveAfterDays, actorId)
                .stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Governance policy row missing"));

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("previous", policyMap(previous));
        detail.put("updated", policyMap(updated));
        audit.record(actorId, User.Role.ADMIN, "AUDIT_GOVERNANCE_UPDATE", "AUDIT", null,
                reason, detail, ip);
        return updated;
    }

    @Transactional
    public ArchivePreview previewArchive(UUID actorId, ArchivePreviewRequest request, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        consume("audit-archive-preview:" + actorId, ARCHIVE_PREVIEWS_PER_MINUTE,
                "Too many archive previews");
        String reason = AdminAuditRequests.requireReason(request == null ? null : request.reason());
        GovernancePolicy policy = loadPolicy(false);
        Instant cutoff = Instant.now().minus(Duration.ofDays(policy.archiveAfterDays()));
        ArchivePreview preview = jdbc.queryForObject("""
                SELECT count(*) AS eligible, min(id) AS min_id, max(id) AS max_id,
                       min(created_at) AS oldest, max(created_at) AS newest
                FROM admin_audit_log
                WHERE created_at < ?
                """, (rs, rowNum) -> new ArchivePreview(
                policy.archiveAfterDays(),
                cutoff,
                rs.getLong("eligible"),
                rs.getObject("min_id") == null ? null : rs.getLong("min_id"),
                rs.getObject("max_id") == null ? null : rs.getLong("max_id"),
                instant(rs, "oldest"),
                instant(rs, "newest"),
                policy.archiveEnabled(),
                DEFAULT_ARCHIVE_MAX_ROWS,
                "Source rows stay in the append-only audit log; archive batches are "
                        + "immutable snapshots and any purge requires an owner/DBA action."),
                Timestamp.from(cutoff));

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("archiveAfterDays", policy.archiveAfterDays());
        detail.put("cutoff", cutoff.toString());
        detail.put("eligibleRows", preview.eligibleRows());
        detail.put("minId", preview.minId());
        detail.put("maxId", preview.maxId());
        detail.put("archiveEnabled", policy.archiveEnabled());
        audit.record(actorId, User.Role.ADMIN, "AUDIT_ARCHIVE_PREVIEW", "AUDIT", null,
                reason, detail, ip);
        return preview;
    }

    @Transactional
    public ArchiveRunResult runArchive(UUID actorId, ArchiveRunRequest request, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        consume("audit-archive:" + actorId, ARCHIVE_RUNS_PER_MINUTE, "Too many archive runs");
        if (request == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Request body is required");
        }
        String reason = AdminAuditRequests.requireReason(request.reason());
        int maxRows = request.maxRows() == null ? DEFAULT_ARCHIVE_MAX_ROWS : request.maxRows();
        if (maxRows < 1 || maxRows > AdminAuditProperties.HARD_MAX_ROWS) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "maxRows must be between 1 and " + AdminAuditProperties.HARD_MAX_ROWS);
        }
        GovernancePolicy policy = loadPolicy(false);
        if (!policy.archiveEnabled()) {
            throw ApiException.of(ApiErrorCode.CONFLICT,
                    "Archive is disabled by governance policy");
        }
        Instant cutoff = Instant.now().minus(Duration.ofDays(policy.archiveAfterDays()));
        List<AdminAuditService.Entry> entries = audit.olderThan(cutoff, maxRows);
        if (entries.isEmpty()) {
            return new ArchiveRunResult(null, 0, null, null, null, Instant.now(),
                    "No audit rows older than the archive cutoff are eligible");
        }
        String content = jsonLines(entries);
        String manifestHash = sha256Hex(content);
        long fromId = entries.getFirst().id();
        long toId = entries.getLast().id();
        Instant now = Instant.now();
        UUID batchId = jdbc.queryForObject("""
                INSERT INTO admin_audit_archive_batches
                    (requested_by, from_id, to_id, row_count, manifest_hash, content, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """, UUID.class, actorId, fromId, toId, entries.size(), manifestHash, content,
                Timestamp.from(now));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("batchId", batchId.toString());
        detail.put("rowCount", entries.size());
        detail.put("fromId", fromId);
        detail.put("toId", toId);
        detail.put("manifestHash", manifestHash);
        detail.put("archiveAfterDays", policy.archiveAfterDays());
        detail.put("cutoff", cutoff.toString());
        detail.put("sourceRowsDeleted", false);
        audit.record(actorId, User.Role.ADMIN, "AUDIT_ARCHIVE_CREATE", "AUDIT", null,
                reason, detail, ip);
        return new ArchiveRunResult(batchId, entries.size(), fromId, toId, manifestHash, now,
                "Snapshot stored; source audit rows remain immutable in admin_audit_log");
    }

    @Transactional(readOnly = true)
    public List<ArchiveBatchSummary> listArchiveBatches(UUID actorId, int limit) {
        AdminLiveRole.requireActiveStaff(jdbc, actorId);
        int safeLimit = limit <= 0 ? 25 : Math.min(limit, 100);
        return jdbc.query("""
                SELECT id, requested_by, from_id, to_id, row_count, manifest_hash,
                       created_at, expires_at
                FROM admin_audit_archive_batches
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """, (rs, rowNum) -> new ArchiveBatchSummary(
                rs.getObject("id", UUID.class),
                rs.getObject("requested_by", UUID.class),
                rs.getLong("from_id"),
                rs.getLong("to_id"),
                rs.getInt("row_count"),
                rs.getString("manifest_hash"),
                instant(rs, "created_at"),
                instant(rs, "expires_at")), safeLimit);
    }

    /**
     * Recomputes the SHA-256 hash chain over {@code admin_audit_log} in id
     * order. With {@code fromId} the range check anchors on the previous row's
     * stored hash (verifying the prefix itself requires a full run).
     */
    @Transactional
    public ChainVerifyResult verifyChain(UUID actorId, Long fromId, Long toId, String purpose,
                                         String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        String cleanPurpose = AdminAuditRequests.requirePurpose(purpose);
        consume("audit-chain-verify:" + actorId, CHAIN_VERIFIES_PER_MINUTE,
                "Too many chain verification requests");
        if (fromId != null && fromId < 1) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "fromId must be positive");
        }
        if (toId != null && toId < 1) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "toId must be positive");
        }
        if (fromId != null && toId != null && fromId > toId) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "fromId must not exceed toId");
        }

        String expectedPrev = GENESIS_HASH;
        if (fromId != null) {
            List<String> anchors = jdbc.queryForList("""
                    SELECT row_hash FROM admin_audit_log
                    WHERE id < ? ORDER BY id DESC LIMIT 1
                    """, String.class, fromId);
            if (!anchors.isEmpty() && anchors.getFirst() != null) {
                expectedPrev = anchors.getFirst();
            }
        }

        long lastId = fromId == null ? Long.MIN_VALUE : fromId - 1;
        int checked = 0;
        Long firstChecked = null;
        Long lastChecked = null;
        Long breakId = null;
        String breakReason = null;
        boolean done = false;
        while (!done) {
            StringBuilder sql = new StringBuilder("""
                    SELECT id, prev_hash, row_hash,
                           admin_audit_hash(prev_hash, id, actor_id, actor_role, action,
                               target_type, target_id, reason, detail, ip, created_at)
                               AS computed_hash
                    FROM admin_audit_log
                    WHERE id > ?
                    """);
            List<Object> params = new ArrayList<>();
            params.add(lastId);
            if (toId != null) {
                sql.append(" AND id <= ?");
                params.add(toId);
            }
            sql.append(" ORDER BY id ASC LIMIT ?");
            params.add(CHAIN_CHUNK_SIZE);
            List<ChainRow> rows = jdbc.query(sql.toString(), (rs, rowNum) -> new ChainRow(
                    rs.getLong("id"),
                    rs.getString("prev_hash"),
                    rs.getString("row_hash"),
                    rs.getString("computed_hash")), params.toArray());
            if (rows.isEmpty()) {
                break;
            }
            for (ChainRow row : rows) {
                if ((row.prevHash() == null || !row.prevHash().equals(expectedPrev))
                        || row.rowHash() == null || !row.rowHash().equals(row.computedHash())) {
                    breakId = row.id();
                    breakReason = (row.prevHash() == null || !row.prevHash().equals(expectedPrev))
                            ? "prev_hash_mismatch" : "row_hash_mismatch";
                    done = true;
                    break;
                }
                expectedPrev = row.rowHash();
                checked++;
                if (firstChecked == null) {
                    firstChecked = row.id();
                }
                lastChecked = row.id();
                lastId = row.id();
            }
            if (!done) {
                if (rows.size() < CHAIN_CHUNK_SIZE) {
                    done = true;
                } else if (toId != null && lastId >= toId) {
                    done = true;
                }
            }
        }
        ChainVerifyResult result = new ChainVerifyResult(breakId == null, checked,
                firstChecked, lastChecked, breakId, breakReason);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("valid", result.valid());
        detail.put("checked", result.checked());
        detail.put("fromId", result.fromId());
        detail.put("toId", result.toId());
        detail.put("breakId", result.breakId());
        detail.put("reason", result.reason());
        detail.put("scope", fromId == null ? "FULL" : "RANGE");
        audit.record(actorId, User.Role.ADMIN, "AUDIT_CHAIN_VERIFY", "AUDIT", null,
                cleanPurpose, detail, ip);
        return result;
    }

    private GovernancePolicy loadPolicy(boolean forUpdate) {
        String sql = """
                SELECT retention_days, archive_enabled, archive_after_days, revision,
                       updated_by, updated_at
                FROM admin_audit_governance
                WHERE id = 1
                """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbc.query(sql, this::mapPolicy).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Governance policy row missing"));
    }

    private GovernancePolicy mapPolicy(ResultSet rs, int rowNum) throws SQLException {
        return new GovernancePolicy(
                rs.getInt("retention_days"),
                rs.getBoolean("archive_enabled"),
                rs.getInt("archive_after_days"),
                rs.getLong("revision"),
                rs.getObject("updated_by", UUID.class),
                instant(rs, "updated_at"));
    }

    private static Map<String, Object> policyMap(GovernancePolicy policy) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("retentionDays", policy.retentionDays());
        out.put("archiveEnabled", policy.archiveEnabled());
        out.put("archiveAfterDays", policy.archiveAfterDays());
        out.put("revision", policy.revision());
        return out;
    }

    private String jsonLines(List<AdminAuditService.Entry> entries) {
        StringBuilder out = new StringBuilder();
        for (AdminAuditService.Entry entry : entries) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", entry.id());
            row.put("createdAt", entry.createdAt() == null ? null : entry.createdAt().toString());
            row.put("actorId", entry.actorId() == null ? null : entry.actorId().toString());
            row.put("actorName", entry.actorName());
            row.put("actorRole", entry.actorRole());
            row.put("action", entry.action());
            row.put("targetType", entry.targetType());
            row.put("targetId", entry.targetId());
            row.put("reason", entry.reason());
            row.put("detail", entry.detail());
            row.put("ip", entry.ip());
            try {
                out.append(objectMapper.writeValueAsString(row)).append('\n');
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("Failed to serialize archive snapshot", failure);
            }
        }
        return out.toString();
    }

    private static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private void consume(String bucket, long capacity, String message) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                bucket, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private record ChainRow(long id, String prevHash, String rowHash, String computedHash) {
    }
}
