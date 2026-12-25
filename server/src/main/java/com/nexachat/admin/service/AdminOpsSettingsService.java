package com.nexachat.admin.service;


import com.nexachat.admin.model.AdminLiveRole;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.model.OpsReleaseMetadata;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * Runtime admin settings for the Ops/Release dashboard, stored in
 * {@code admin_runtime_settings} with optimistic revision guards and audit.
 *
 * <p>The alert pipeline settings are read on the scanning hot path. A short
 * in-memory TTL cache keeps that path off the database per message while still
 * letting a saved change take effect within seconds on every instance and
 * immediately on the instance that handled the PUT. When the database cannot
 * be read, the last known value (or the AdminProperties default before the
 * first read) is used rather than silently enabling a disabled pipeline.
 */
@Service
public class AdminOpsSettingsService {

    private static final Logger log = LoggerFactory.getLogger(AdminOpsSettingsService.class);

    public static final String ALERT_PIPELINE_KEY = "alert_pipeline";
    public static final String EXPECTED_RELEASE_KEY = "expected_release";

    /** Cross-instance propagation window for runtime alert-pipeline flags. */
    static final long HOT_CACHE_TTL_MS = 2_000L;

    public static final String AUDIT_ACTION_ALERT_PIPELINE = "ADMIN_OPS_ALERT_PIPELINE_UPDATE";
    public static final String AUDIT_ACTION_RELEASE_EXPECTATION = "ADMIN_OPS_RELEASE_EXPECTATION_UPDATE";
    public static final String AUDIT_ACTION_ALERT_PIPELINE_RESET = "ADMIN_OPS_ALERT_PIPELINE_RESET";
    public static final String AUDIT_ACTION_RELEASE_EXPECTATION_RESET =
            "ADMIN_OPS_RELEASE_EXPECTATION_RESET";

    private static final Pattern SAFE_SHA = Pattern.compile("[0-9a-fA-F]{7,64}");
    private static final Pattern SAFE_VERSION_OR_TAG = Pattern.compile("[A-Za-z0-9._+-]{1,64}");

    public record AlertPipelineOverrides(Boolean enabled, Boolean dryRun, Boolean referenceOnly) {
    }

    public record AlertPipelineDefaults(boolean enabled, boolean dryRun, boolean referenceOnly) {
    }

    /** Effective alert-pipeline controls plus override/source/revision metadata. */
    public record AlertPipelineSettings(
            boolean enabled,
            boolean dryRun,
            boolean referenceOnly,
            long revision,
            String source,
            AlertPipelineOverrides overrides,
            AlertPipelineDefaults defaults,
            UUID updatedBy,
            Instant updatedAt) {

        public RuntimeAlertPipeline runtime() {
            return new RuntimeAlertPipeline(enabled, dryRun, referenceOnly);
        }
    }

    /** Small immutable snapshot consumed by the alert scanner/queue hot path. */
    public record RuntimeAlertPipeline(boolean enabled, boolean dryRun, boolean referenceOnly) {
    }

    public record ReleaseExpectationView(
            String sha,
            String version,
            String tag,
            long revision,
            String source,
            UUID updatedBy,
            Instant updatedAt) {
    }

    private record SettingsRow(String valueJson, long revision, UUID updatedBy, Instant updatedAt) {
    }

    private record CachedRuntime(RuntimeAlertPipeline settings, long loadedAtMs) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AdminProperties adminProperties;
    private final AdminAuditService auditService;
    private final OpsReleaseMetadata releaseMetadata;
    private final Clock clock;
    private final ReentrantLock refreshLock = new ReentrantLock();

    private volatile CachedRuntime cachedRuntime;

    @Autowired
    public AdminOpsSettingsService(JdbcTemplate jdbcTemplate,
                                   ObjectMapper objectMapper,
                                   AdminProperties adminProperties,
                                   AdminAuditService auditService,
                                   OpsReleaseMetadata releaseMetadata) {
        this(jdbcTemplate, objectMapper, adminProperties, auditService, releaseMetadata,
                Clock.systemUTC());
    }

    AdminOpsSettingsService(JdbcTemplate jdbcTemplate,
                            ObjectMapper objectMapper,
                            AdminProperties adminProperties,
                            AdminAuditService auditService,
                            OpsReleaseMetadata releaseMetadata,
                            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.adminProperties = adminProperties;
        this.auditService = auditService;
        this.releaseMetadata = releaseMetadata;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    // ---- Alert pipeline -------------------------------------------------

    /** Fresh read for the admin settings endpoint. */
    @Transactional(readOnly = true)
    public AlertPipelineSettings effectiveAlertPipeline() {
        return toAlertPipelineSettings(loadRow(ALERT_PIPELINE_KEY));
    }

    /**
     * Hot-path view of the alert pipeline controls. Cached briefly so a scan
     * batch does not hit the database per message; falls back to the last known
     * value (or the AdminProperties default) if the database read fails.
     */
    public RuntimeAlertPipeline runtimeAlertPipeline() {
        long nowMs = clock.millis();
        CachedRuntime current = cachedRuntime;
        if (current != null && nowMs - current.loadedAtMs() < HOT_CACHE_TTL_MS) {
            return current.settings();
        }
        // Never wait on another refresher while holding a caller's transaction
        // connection (AFTER_COMMIT listeners still hold theirs): a blocking
        // monitor lets one DB-backed refresh starve every pool connection.
        if (!refreshLock.tryLock()) {
            return current != null ? current.settings() : defaultRuntime();
        }
        try {
            current = cachedRuntime;
            nowMs = clock.millis();
            if (current != null && nowMs - current.loadedAtMs() < HOT_CACHE_TTL_MS) {
                return current.settings();
            }
            RuntimeAlertPipeline resolved;
            try {
                resolved = effectiveAlertPipeline().runtime();
            } catch (RuntimeException e) {
                log.warn("Admin ops alert-pipeline settings unreadable ({}); using {}",
                        e.getClass().getSimpleName(),
                        current != null ? "last known value" : "AdminProperties defaults");
                resolved = current != null ? current.settings() : defaultRuntime();
            }
            cachedRuntime = new CachedRuntime(resolved, nowMs);
            return resolved;
        } finally {
            refreshLock.unlock();
        }
    }

    @Transactional
    public AlertPipelineSettings updateAlertPipeline(
            long expectedRevision,
            Boolean enabled,
            Boolean dryRun,
            Boolean referenceOnly,
            String reason,
            UUID actorId,
            User.Role actorRole,
            String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbcTemplate, actorId);
        String cleanReason = requireReason(reason);
        if (expectedRevision < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "expectedRevision must be zero or greater");
        }
        if (enabled == null || dryRun == null || referenceOnly == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "enabled, dryRun and referenceOnly are required");
        }
        AlertPipelineDefaults defaults = defaults();
        AlertPipelineSettings before = effectiveAlertPipeline();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("enabled", enabled);
        value.put("dryRun", dryRun);
        value.put("referenceOnly", referenceOnly);
        String json = toJson(value);
        Timestamp updatedAt = Timestamp.from(clock.instant());
        boolean written = expectedRevision == 0
                ? insertSetting(ALERT_PIPELINE_KEY, json, actorId, updatedAt)
                : updateSetting(ALERT_PIPELINE_KEY, json, actorId, updatedAt, expectedRevision);
        if (!written) {
            auditService.recordAttempt(actorId, actorRole, AUDIT_ACTION_ALERT_PIPELINE,
                    "admin_runtime_settings", ALERT_PIPELINE_KEY, cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision), ip);
            throw ApiException.of(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                    "Admin ops settings changed; reload and retry");
        }
        long newRevision = expectedRevision + 1;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("beforeEnabled", before.enabled());
        detail.put("afterEnabled", enabled);
        detail.put("beforeDryRun", before.dryRun());
        detail.put("afterDryRun", dryRun);
        detail.put("beforeReferenceOnly", before.referenceOnly());
        detail.put("afterReferenceOnly", referenceOnly);
        detail.put("newRevision", newRevision);
        auditService.record(actorId, actorRole, AUDIT_ACTION_ALERT_PIPELINE,
                "admin_runtime_settings", ALERT_PIPELINE_KEY, cleanReason, detail, ip);
        // Publish only after the surrounding transaction commits; other
        // instances pick the change up after HOT_CACHE_TTL_MS.
        publishRuntimeAfterCommit(new RuntimeAlertPipeline(enabled, dryRun, referenceOnly));
        return new AlertPipelineSettings(
                enabled, dryRun, referenceOnly, newRevision, "runtime",
                new AlertPipelineOverrides(enabled, dryRun, referenceOnly),
                defaults, actorId, clock.instant());
    }

    /**
     * Removes the stored alert-pipeline override so every instance inherits
     * {@link AdminProperties} again. Optimistic revision guard, live ADMIN
     * check, mandatory reason and audit apply exactly like an update.
     */
    @Transactional
    public AlertPipelineSettings resetAlertPipeline(
            long expectedRevision,
            String reason,
            UUID actorId,
            User.Role actorRole,
            String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbcTemplate, actorId);
        String cleanReason = requireReason(reason);
        if (expectedRevision < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "expectedRevision must be zero or greater");
        }
        AlertPipelineSettings before = effectiveAlertPipeline();
        if (expectedRevision != before.revision()) {
            auditService.recordAttempt(actorId, actorRole,
                    AUDIT_ACTION_ALERT_PIPELINE_RESET, "admin_runtime_settings",
                    ALERT_PIPELINE_KEY, cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision),
                    ip);
            throw ApiException.of(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                    "Admin ops settings changed; reload and retry");
        }
        if (before.revision() == 0) {
            // No override exists; inherit defaults is already the effective state.
            return before;
        }
        if (deleteSetting(ALERT_PIPELINE_KEY, expectedRevision) != 1) {
            auditService.recordAttempt(actorId, actorRole,
                    AUDIT_ACTION_ALERT_PIPELINE_RESET, "admin_runtime_settings",
                    ALERT_PIPELINE_KEY, cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision),
                    ip);
            throw ApiException.of(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                    "Admin ops settings changed; reload and retry");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("beforeEnabled", before.enabled());
        detail.put("beforeDryRun", before.dryRun());
        detail.put("beforeReferenceOnly", before.referenceOnly());
        detail.put("beforeRevision", before.revision());
        detail.put("afterSource", "defaults");
        detail.put("newRevision", 0L);
        auditService.record(actorId, actorRole, AUDIT_ACTION_ALERT_PIPELINE_RESET,
                "admin_runtime_settings", ALERT_PIPELINE_KEY, cleanReason, detail, ip);
        // Publish the restored defaults only after the delete + audit commit;
        // a failed audit or commit rollback must leave the prior cached override.
        publishRuntimeAfterCommit(defaultRuntime());
        return defaultAlertPipelineSettings();
    }

    /**
     * Publishes a committed runtime snapshot to the hot-path cache. Inside an
     * active Spring transaction the write is deferred to {@code afterCommit} so
     * a rollback (failed audit insert, constraint error, commit failure) never
     * makes this instance serve settings the database rejected. Direct calls
     * without a transaction (unit tests, non-proxied invocations) have no
     * rollback boundary and publish immediately.
     */
    private void publishRuntimeAfterCommit(RuntimeAlertPipeline runtime) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            cachedRuntime = new CachedRuntime(runtime, clock.millis());
                        }
                    });
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // A transaction without synchronization cannot signal afterCommit;
            // skip publication and let the short TTL reload the committed row.
            return;
        }
        cachedRuntime = new CachedRuntime(runtime, clock.millis());
    }

    private AlertPipelineSettings defaultAlertPipelineSettings() {
        AlertPipelineDefaults defaults = defaults();
        return new AlertPipelineSettings(
                defaults.enabled(), defaults.dryRun(), defaults.referenceOnly(),
                0L, "defaults", new AlertPipelineOverrides(null, null, null),
                defaults, null, null);
    }

    public AlertPipelineDefaults defaults() {
        AdminProperties.Alerts alerts = adminProperties == null ? null : adminProperties.alerts();
        if (alerts == null) {
            return new AlertPipelineDefaults(true, false, true);
        }
        return new AlertPipelineDefaults(alerts.enabled(), alerts.dryRun(), alerts.referenceOnly());
    }

    private RuntimeAlertPipeline defaultRuntime() {
        AlertPipelineDefaults defaults = defaults();
        return new RuntimeAlertPipeline(defaults.enabled(), defaults.dryRun(), defaults.referenceOnly());
    }

    private AlertPipelineSettings toAlertPipelineSettings(SettingsRow row) {
        AlertPipelineDefaults defaults = defaults();
        if (row == null) {
            return new AlertPipelineSettings(
                    defaults.enabled(), defaults.dryRun(), defaults.referenceOnly(),
                    0L, "defaults", new AlertPipelineOverrides(null, null, null),
                    defaults, null, null);
        }
        Boolean enabledOverride = null;
        Boolean dryRunOverride = null;
        Boolean referenceOnlyOverride = null;
        try {
            JsonNode node = objectMapper.readTree(row.valueJson());
            enabledOverride = booleanOrNull(node, "enabled");
            dryRunOverride = booleanOrNull(node, "dryRun");
            referenceOnlyOverride = booleanOrNull(node, "referenceOnly");
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Stored admin runtime setting {} is unreadable; falling back to defaults",
                    ALERT_PIPELINE_KEY);
        }
        boolean hasAnyOverride = enabledOverride != null || dryRunOverride != null
                || referenceOnlyOverride != null;
        if (!hasAnyOverride) {
            return new AlertPipelineSettings(
                    defaults.enabled(), defaults.dryRun(), defaults.referenceOnly(),
                    0L, "defaults", new AlertPipelineOverrides(null, null, null),
                    defaults, null, null);
        }
        boolean enabled = enabledOverride != null ? enabledOverride : defaults.enabled();
        boolean dryRun = dryRunOverride != null ? dryRunOverride : defaults.dryRun();
        boolean referenceOnly = referenceOnlyOverride != null
                ? referenceOnlyOverride : defaults.referenceOnly();
        return new AlertPipelineSettings(
                enabled, dryRun, referenceOnly, row.revision(), "runtime",
                new AlertPipelineOverrides(enabledOverride, dryRunOverride, referenceOnlyOverride),
                defaults, row.updatedBy(), row.updatedAt());
    }

    // ---- Expected release ----------------------------------------------

    /** Effective expected release: stored override, else this instance's own release. */
    @Transactional(readOnly = true)
    public ReleaseExpectationView effectiveReleaseExpectation() {
        SettingsRow row = loadRow(EXPECTED_RELEASE_KEY);
        if (row == null) {
            OpsReleaseMetadata.ReleaseMetadata own = ownRelease();
            return new ReleaseExpectationView(
                    own.hasReleaseSha() ? own.releaseSha() : null,
                    own.hasVersion() ? own.version() : null,
                    null,
                    0L,
                    "own_instance",
                    null,
                    null);
        }
        ReleaseValues parsed = parseReleaseValues(row.valueJson());
        if (parsed == null) {
            OpsReleaseMetadata.ReleaseMetadata own = ownRelease();
            return new ReleaseExpectationView(
                    own.hasReleaseSha() ? own.releaseSha() : null,
                    own.hasVersion() ? own.version() : null,
                    null,
                    0L,
                    "own_instance",
                    null,
                    null);
        }
        return new ReleaseExpectationView(
                parsed.sha(), parsed.version(), parsed.tag(),
                row.revision(), "runtime", row.updatedBy(), row.updatedAt());
    }

    @Transactional
    public ReleaseExpectationView updateReleaseExpectation(
            String sha,
            String version,
            String tag,
            long expectedRevision,
            String reason,
            UUID actorId,
            User.Role actorRole,
            String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbcTemplate, actorId);
        String cleanReason = requireReason(reason);
        if (expectedRevision < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "expectedRevision must be zero or greater");
        }
        String cleanSha = normalize(sha);
        String cleanVersion = normalize(version);
        String cleanTag = normalize(tag);
        if (cleanSha != null && !SAFE_SHA.matcher(cleanSha).matches()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "sha must be 7-64 hexadecimal characters");
        }
        if (cleanSha != null) {
            cleanSha = cleanSha.toLowerCase(java.util.Locale.ROOT);
        }
        if (cleanVersion != null && !SAFE_VERSION_OR_TAG.matcher(cleanVersion).matches()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "version must be 1-64 characters of letters, digits, . _ + -");
        }
        if (cleanTag != null && !SAFE_VERSION_OR_TAG.matcher(cleanTag).matches()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "tag must be 1-64 characters of letters, digits, . _ + -");
        }
        if (cleanSha == null && cleanVersion == null && cleanTag == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "At least one of sha, version or tag is required");
        }
        ReleaseExpectationView before = effectiveReleaseExpectation();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("sha", cleanSha);
        value.put("version", cleanVersion);
        value.put("tag", cleanTag);
        String json = toJson(value);
        Timestamp updatedAt = Timestamp.from(clock.instant());
        boolean written = expectedRevision == 0
                ? insertSetting(EXPECTED_RELEASE_KEY, json, actorId, updatedAt)
                : updateSetting(EXPECTED_RELEASE_KEY, json, actorId, updatedAt, expectedRevision);
        if (!written) {
            auditService.recordAttempt(actorId, actorRole, AUDIT_ACTION_RELEASE_EXPECTATION,
                    "admin_runtime_settings", EXPECTED_RELEASE_KEY, cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision), ip);
            throw ApiException.of(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                    "Admin ops settings changed; reload and retry");
        }
        long newRevision = expectedRevision + 1;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("beforeSha", before.sha());
        detail.put("afterSha", cleanSha);
        detail.put("beforeVersion", before.version());
        detail.put("afterVersion", cleanVersion);
        detail.put("beforeTag", before.tag());
        detail.put("afterTag", cleanTag);
        detail.put("newRevision", newRevision);
        auditService.record(actorId, actorRole, AUDIT_ACTION_RELEASE_EXPECTATION,
                "admin_runtime_settings", EXPECTED_RELEASE_KEY, cleanReason, detail, ip);
        return new ReleaseExpectationView(cleanSha, cleanVersion, cleanTag, newRevision,
                "runtime", actorId, clock.instant());
    }

    /**
     * Removes the stored release-expectation override so the dashboard compares
     * peers against this instance's own release again.
     */
    @Transactional
    public ReleaseExpectationView resetReleaseExpectation(
            long expectedRevision,
            String reason,
            UUID actorId,
            User.Role actorRole,
            String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbcTemplate, actorId);
        String cleanReason = requireReason(reason);
        if (expectedRevision < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "expectedRevision must be zero or greater");
        }
        ReleaseExpectationView before = effectiveReleaseExpectation();
        if (expectedRevision != before.revision()) {
            auditService.recordAttempt(actorId, actorRole,
                    AUDIT_ACTION_RELEASE_EXPECTATION_RESET, "admin_runtime_settings",
                    EXPECTED_RELEASE_KEY, cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision),
                    ip);
            throw ApiException.of(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                    "Admin ops settings changed; reload and retry");
        }
        if (before.revision() == 0) {
            return before;
        }
        if (deleteSetting(EXPECTED_RELEASE_KEY, expectedRevision) != 1) {
            auditService.recordAttempt(actorId, actorRole,
                    AUDIT_ACTION_RELEASE_EXPECTATION_RESET, "admin_runtime_settings",
                    EXPECTED_RELEASE_KEY, cleanReason,
                    Map.of("outcome", "conflict", "expectedRevision", expectedRevision),
                    ip);
            throw ApiException.of(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                    "Admin ops settings changed; reload and retry");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("beforeSha", before.sha());
        detail.put("beforeVersion", before.version());
        detail.put("beforeTag", before.tag());
        detail.put("beforeRevision", before.revision());
        detail.put("afterSource", "own_instance");
        detail.put("newRevision", 0L);
        auditService.record(actorId, actorRole, AUDIT_ACTION_RELEASE_EXPECTATION_RESET,
                "admin_runtime_settings", EXPECTED_RELEASE_KEY, cleanReason, detail, ip);
        return effectiveReleaseExpectation();
    }

    private record ReleaseValues(String sha, String version, String tag) {
    }

    private ReleaseValues parseReleaseValues(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            String sha = textOrNull(node, "sha");
            String version = textOrNull(node, "version");
            String tag = textOrNull(node, "tag");
            if (sha == null && version == null && tag == null) {
                return null;
            }
            return new ReleaseValues(sha, version, tag);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Stored admin runtime setting {} is unreadable; falling back to own release",
                    EXPECTED_RELEASE_KEY);
            return null;
        }
    }

    private OpsReleaseMetadata.ReleaseMetadata ownRelease() {
        if (releaseMetadata == null || releaseMetadata.metadata() == null) {
            return OpsReleaseMetadata.ReleaseMetadata.unknown();
        }
        return releaseMetadata.metadata();
    }

    // ---- Storage helpers ------------------------------------------------

    private SettingsRow loadRow(String key) {
        List<SettingsRow> rows = jdbcTemplate.query("""
                SELECT value::text AS value, revision, updated_by, updated_at
                FROM admin_runtime_settings
                WHERE key = ?
                """, (rs, rowNum) -> {
            Timestamp updated = rs.getTimestamp("updated_at");
            return new SettingsRow(
                    rs.getString("value"),
                    rs.getLong("revision"),
                    rs.getObject("updated_by", UUID.class),
                    updated == null ? null : updated.toInstant());
        }, key);
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    /** Insert with revision 1 only when no row exists yet; false means a concurrent insert won. */
    private boolean insertSetting(String key, String json, UUID actorId, Timestamp updatedAt) {
        int inserted = jdbcTemplate.update("""
                INSERT INTO admin_runtime_settings (key, value, revision, updated_by, updated_at)
                VALUES (?, ?::jsonb, 1, ?, ?)
                ON CONFLICT (key) DO NOTHING
                """, key, json, actorId, updatedAt);
        return inserted == 1;
    }

    private boolean updateSetting(String key, String json, UUID actorId, Timestamp updatedAt,
                                  long expectedRevision) {
        int updated = jdbcTemplate.update("""
                UPDATE admin_runtime_settings
                SET value = ?::jsonb,
                    revision = revision + 1,
                    updated_by = ?,
                    updated_at = ?
                WHERE key = ? AND revision = ?
                """, json, actorId, updatedAt, key, expectedRevision);
        return updated == 1;
    }

    private int deleteSetting(String key, long expectedRevision) {
        return jdbcTemplate.update("""
                DELETE FROM admin_runtime_settings
                WHERE key = ? AND revision = ?
                """, key, expectedRevision);
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize admin runtime setting", e);
        }
    }

    private static Boolean booleanOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value.isBoolean() ? value.booleanValue() : null;
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (!value.isTextual()) {
            return null;
        }
        return normalize(value.textValue());
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Reason is required");
        }
        String trimmed = reason.trim();
        if (trimmed.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Reason must be at most 500 characters");
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Reason must not contain NUL bytes");
        }
        return trimmed;
    }
}
