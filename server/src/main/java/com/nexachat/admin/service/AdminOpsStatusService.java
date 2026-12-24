package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.service.AppUpdateStateService;
import com.nexachat.social.service.SocialSettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.admin.config.AdminOpsProperties;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.model.OpsReleaseMetadata;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/**
 * Aggregates the Admin Ops/Release status snapshot: own release metadata, local
 * DB/Flyway health, app-update metadata, effective alert pipeline settings and
 * queue state, peer tier checks (Azure primary API, Render backup API, Vercel
 * site), TLS certificate expiry, backup manifest freshness and restore-drill
 * evidence, plus a flat list of drift flags.
 *
 * <p>Outbound peer probes run in parallel virtual threads with short bounded
 * timeouts and are cached for {@code probeCacheSeconds}; a down peer is always
 * reported in the payload, never as an endpoint failure.
 */
@Service
public class AdminOpsStatusService {

    private static final Logger log = LoggerFactory.getLogger(AdminOpsStatusService.class);
    private static final Pattern WEB_RELEASE_PATTERN =
            Pattern.compile("WEB_RELEASE_VERSION\\s*=\\s*['\"]([^'\"]+)['\"]");

    public record DatabaseStatus(String status, Long latencyMs, String detail) {
    }

    public record FlywayStatus(String status, String currentVersion, Long appliedCount,
                               Long failedCount, String detail) {
    }

    public record AppUpdateStatus(boolean enabled, String latestVersionName,
                                  Integer latestVersionCode, Integer minSupportedVersionCode,
                                  Integer gracePeriodDays) {
    }

    public record QueueStatus(int depth, int capacity, long dropped, long scanned,
                              long alertsCreated, long optOutSkips, long failures,
                              boolean retentionEnabled, boolean retentionDryRun,
                              int retentionDays) {
    }

    public record ContentSafetyQueueStatus(int depth, long dropped, long scanned,
                                           long signalsChanged, long failures,
                                           boolean enabled, boolean dryRun) {
    }

    public record TlsStatus(String status, Instant notAfter, Long daysRemaining,
                            boolean expiringSoon) {
    }

    public record PeerAppUpdate(String latestVersionName, Integer latestVersionCode) {
    }

    public record PeerStatus(String name, String role, String url, String status,
                             OpsReleaseMetadata.ReleaseMetadata runtime, TlsStatus tls,
                             String webReleaseVersion, PeerAppUpdate appUpdate,
                             Boolean matchesExpected, String detail) {
    }

    public record OpsStatus(
            Instant checkedAt,
            OpsReleaseMetadata.ReleaseMetadata release,
            AdminOpsSettingsService.ReleaseExpectationView expectedRelease,
            FlywayStatus flyway,
            DatabaseStatus database,
            AppUpdateStatus appUpdate,
            AdminOpsSettingsService.AlertPipelineSettings alertPipeline,
            QueueStatus alertPipelineQueue,
            ContentSafetyQueueStatus contentSafetyQueue,
            List<PeerStatus> peers,
            OpsBackupInspector.BackupStatus backup,
            List<String> driftFlags,
            boolean healthy) {
    }

    private record PeerProbeSnapshot(List<PeerStatus> peers, long expiresAtMs) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final AdminOpsSettingsService settingsService;
    private final OpsReleaseMetadata releaseMetadata;
    private final OpsProbeClient probeClient;
    private final OpsBackupInspector backupInspector;
    private final AdminOpsProperties properties;
    private final AlertScanQueue alertScanQueue;
    private final ContentSafetyScanQueue contentSafetyQueue;
    private final AdminProperties adminProperties;
    private final AppUpdateProperties appUpdateProperties;
    private final AppUpdateStateService appUpdateStateService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    private volatile PeerProbeSnapshot cachedPeers;

    @Autowired
    public AdminOpsStatusService(JdbcTemplate jdbcTemplate,
                                 AdminOpsSettingsService settingsService,
                                 OpsReleaseMetadata releaseMetadata,
                                 OpsProbeClient probeClient,
                                 OpsBackupInspector backupInspector,
                                 AdminOpsProperties properties,
                                 AlertScanQueue alertScanQueue,
                                 ContentSafetyScanQueue contentSafetyQueue,
                                 AdminProperties adminProperties,
                                 AppUpdateProperties appUpdateProperties,
                                 AppUpdateStateService appUpdateStateService,
                                 ObjectMapper objectMapper) {
        this(jdbcTemplate, settingsService, releaseMetadata, probeClient, backupInspector,
                properties, alertScanQueue, contentSafetyQueue, adminProperties,
                appUpdateProperties, appUpdateStateService, objectMapper, Clock.systemUTC());
    }

    AdminOpsStatusService(JdbcTemplate jdbcTemplate,
                          AdminOpsSettingsService settingsService,
                          OpsReleaseMetadata releaseMetadata,
                          OpsProbeClient probeClient,
                          OpsBackupInspector backupInspector,
                          AdminOpsProperties properties,
                          AlertScanQueue alertScanQueue,
                          AdminProperties adminProperties,
                          AppUpdateProperties appUpdateProperties,
                          ObjectMapper objectMapper,
                          Clock clock) {
        this(jdbcTemplate, settingsService, releaseMetadata, probeClient, backupInspector,
                properties, alertScanQueue, null, adminProperties, appUpdateProperties,
                null, objectMapper, clock);
    }

    AdminOpsStatusService(JdbcTemplate jdbcTemplate,
                          AdminOpsSettingsService settingsService,
                          OpsReleaseMetadata releaseMetadata,
                          OpsProbeClient probeClient,
                          OpsBackupInspector backupInspector,
                          AdminOpsProperties properties,
                          AlertScanQueue alertScanQueue,
                          ContentSafetyScanQueue contentSafetyQueue,
                          AdminProperties adminProperties,
                          AppUpdateProperties appUpdateProperties,
                          ObjectMapper objectMapper,
                          Clock clock) {
        this(jdbcTemplate, settingsService, releaseMetadata, probeClient, backupInspector,
                properties, alertScanQueue, contentSafetyQueue, adminProperties,
                appUpdateProperties, null, objectMapper, clock);
    }

    AdminOpsStatusService(JdbcTemplate jdbcTemplate,
                          AdminOpsSettingsService settingsService,
                          OpsReleaseMetadata releaseMetadata,
                          OpsProbeClient probeClient,
                          OpsBackupInspector backupInspector,
                          AdminOpsProperties properties,
                          AlertScanQueue alertScanQueue,
                          ContentSafetyScanQueue contentSafetyQueue,
                          AdminProperties adminProperties,
                          AppUpdateProperties appUpdateProperties,
                          AppUpdateStateService appUpdateStateService,
                          ObjectMapper objectMapper,
                          Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.settingsService = settingsService;
        this.releaseMetadata = releaseMetadata;
        this.probeClient = probeClient;
        this.backupInspector = backupInspector;
        this.properties = properties;
        this.alertScanQueue = alertScanQueue;
        this.contentSafetyQueue = contentSafetyQueue;
        this.adminProperties = adminProperties;
        this.appUpdateProperties = appUpdateProperties;
        this.appUpdateStateService = appUpdateStateService;
        this.objectMapper = objectMapper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public OpsStatus status() {
        Instant now = clock.instant();
        OpsReleaseMetadata.ReleaseMetadata own = ownRelease();
        DatabaseStatus database = databaseStatus();
        FlywayStatus flyway = flywayStatus();
        AppUpdateStatus appUpdate = appUpdateStatus();
        AdminOpsSettingsService.AlertPipelineSettings alertPipeline = safeAlertPipeline();
        QueueStatus queueStatus = queueStatus();
        ContentSafetyQueueStatus contentSafety = contentSafetyQueueStatus();
        AdminOpsSettingsService.ReleaseExpectationView expected = safeExpectedRelease(own);
        OpsBackupInspector.BackupStatus backup = inspectBackup();
        List<PeerStatus> rawPeers = cachedPeerProbes();
        List<PeerStatus> peers = evaluatePeers(rawPeers, expected, now);
        List<String> driftFlags = driftFlags(peers, expected, alertPipeline, flyway,
                database, backup, queueStatus, contentSafety);
        return new OpsStatus(now, own, expected, flyway, database, appUpdate, alertPipeline,
                queueStatus, contentSafety, peers, backup, driftFlags, driftFlags.isEmpty());
    }

    // ---- Local components ------------------------------------------------

    private OpsReleaseMetadata.ReleaseMetadata ownRelease() {
        if (releaseMetadata == null || releaseMetadata.metadata() == null) {
            return OpsReleaseMetadata.ReleaseMetadata.unknown();
        }
        return releaseMetadata.metadata();
    }

    private DatabaseStatus databaseStatus() {
        long start = System.nanoTime();
        try {
            Integer one = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            return new DatabaseStatus(one != null ? "UP" : "DOWN", latencyMs,
                    one != null ? "select 1 -> " + one : "no result");
        } catch (RuntimeException e) {
            return new DatabaseStatus("DOWN", null, "query_failed");
        }
    }

    private FlywayStatus flywayStatus() {
        try {
            Map<String, Object> row = jdbcTemplate.queryForMap("""
                    SELECT
                      (SELECT version FROM flyway_schema_history
                       WHERE success AND version IS NOT NULL
                       ORDER BY installed_rank DESC LIMIT 1) AS current_version,
                      (SELECT count(*) FROM flyway_schema_history WHERE success) AS applied_count,
                      (SELECT count(*) FROM flyway_schema_history WHERE NOT success) AS failed_count
                    """);
            String current = row.get("current_version") == null
                    ? null : String.valueOf(row.get("current_version"));
            Long applied = toLong(row.get("applied_count"));
            Long failed = toLong(row.get("failed_count"));
            long failedCount = failed == null ? 0L : failed;
            String status = failedCount > 0 ? "DEGRADED" : "UP";
            return new FlywayStatus(status, current, applied, failedCount,
                    "applied=" + (applied == null ? "unknown" : applied)
                            + " latest=" + (current == null ? "unknown" : current)
                            + " failed=" + failedCount);
        } catch (RuntimeException e) {
            return new FlywayStatus("DOWN", null, null, null, "history_unreadable");
        }
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private AppUpdateStatus appUpdateStatus() {
        SocialSettingsService.AppUpdateInfo live =
                appUpdateStateService != null ? appUpdateStateService.currentAppUpdate() : null;
        if (live != null) {
            String name = live.latestVersionName();
            return new AppUpdateStatus(
                    true,
                    name == null || name.isBlank() ? null : name,
                    live.latestVersionCode(),
                    live.minSupportedVersionCode(),
                    live.gracePeriodDays());
        }
        if (appUpdateProperties == null) {
            return new AppUpdateStatus(false, null, null, null, null);
        }
        String name = appUpdateProperties.latestVersionName();
        return new AppUpdateStatus(
                appUpdateProperties.enabled(),
                name == null || name.isBlank() ? null : name,
                appUpdateProperties.latestVersionCode(),
                appUpdateProperties.minSupportedVersionCode(),
                appUpdateProperties.gracePeriodDays());
    }

    private AdminOpsSettingsService.AlertPipelineSettings safeAlertPipeline() {
        try {
            return settingsService.effectiveAlertPipeline();
        } catch (RuntimeException e) {
            log.warn("Admin ops alert pipeline settings unavailable ({})",
                    e.getClass().getSimpleName());
            AdminOpsSettingsService.AlertPipelineDefaults defaults = settingsService.defaults();
            return new AdminOpsSettingsService.AlertPipelineSettings(
                    defaults.enabled(), defaults.dryRun(), defaults.referenceOnly(),
                    0L, "defaults",
                    new AdminOpsSettingsService.AlertPipelineOverrides(null, null, null),
                    defaults, null, null);
        }
    }

    private QueueStatus queueStatus() {
        AdminProperties.Alerts alerts = adminProperties == null ? null : adminProperties.alerts();
        AdminProperties.Alerts.Retention retention = alerts == null ? null : alerts.retention();
        boolean retentionEnabled = retention != null && retention.enabled();
        boolean retentionDryRun = retention == null || retention.dryRun();
        int retentionDays = retention == null ? 0 : retention.retentionDays();
        if (alertScanQueue == null) {
            return new QueueStatus(0, 0, 0, 0, 0, 0, 0,
                    retentionEnabled, retentionDryRun, retentionDays);
        }
        return new QueueStatus(
                alertScanQueue.depth(),
                alertScanQueue.capacity(),
                alertScanQueue.dropped(),
                alertScanQueue.scanned(),
                alertScanQueue.alertsCreated(),
                alertScanQueue.optOutSkips(),
                alertScanQueue.failures(),
                retentionEnabled, retentionDryRun, retentionDays);
    }

    private ContentSafetyQueueStatus contentSafetyQueueStatus() {
        AdminProperties.Alerts alerts = adminProperties == null ? null : adminProperties.alerts();
        boolean enabled = alerts == null || alerts.enabled();
        boolean dryRun = alerts != null && alerts.dryRun();
        if (contentSafetyQueue == null) {
            return new ContentSafetyQueueStatus(0, 0, 0, 0, 0, enabled, dryRun);
        }
        return new ContentSafetyQueueStatus(
                contentSafetyQueue.depth(),
                contentSafetyQueue.dropped(),
                contentSafetyQueue.scanned(),
                contentSafetyQueue.signalsChanged(),
                contentSafetyQueue.failures(),
                enabled, dryRun);
    }

    private AdminOpsSettingsService.ReleaseExpectationView safeExpectedRelease(
            OpsReleaseMetadata.ReleaseMetadata own) {
        try {
            return settingsService.effectiveReleaseExpectation();
        } catch (RuntimeException e) {
            log.warn("Admin ops expected release unavailable ({})", e.getClass().getSimpleName());
            return new AdminOpsSettingsService.ReleaseExpectationView(
                    own.hasReleaseSha() ? own.releaseSha() : null,
                    own.hasVersion() ? own.version() : null,
                    null, 0L, "own_instance", null, null);
        }
    }

    private OpsBackupInspector.BackupStatus inspectBackup() {
        try {
            return backupInspector.inspect();
        } catch (RuntimeException e) {
            return new OpsBackupInspector.BackupStatus(false, "UNKNOWN", null, null, null,
                    false, properties.backupStaleHours(),
                    new OpsBackupInspector.RestoreDrillStatus(false, "UNKNOWN", null, null, false),
                    "inspection_failed");
        }
    }

    // ---- Peer probes -----------------------------------------------------

    private List<PeerStatus> cachedPeerProbes() {
        int ttlMs = properties.probeCacheSeconds() * 1000;
        long nowMs = clock.millis();
        PeerProbeSnapshot snapshot = cachedPeers;
        if (snapshot != null && ttlMs > 0 && nowMs < snapshot.expiresAtMs()) {
            return snapshot.peers();
        }
        synchronized (this) {
            nowMs = clock.millis();
            snapshot = cachedPeers;
            if (snapshot != null && ttlMs > 0 && nowMs < snapshot.expiresAtMs()) {
                return snapshot.peers();
            }
            List<PeerStatus> fresh = probePeersInParallel();
            cachedPeers = new PeerProbeSnapshot(fresh, nowMs + ttlMs);
            return fresh;
        }
    }

    private List<PeerStatus> probePeersInParallel() {
        List<Callable<PeerStatus>> tasks = List.of(
                () -> probeApiPeer("azure", "primary", properties.azureApiUrl()),
                () -> probeApiPeer("render", "backup", properties.renderApiUrl()),
                this::probeSitePeer);
        long overallTimeoutMs = properties.connectTimeoutMs() + properties.readTimeoutMs() + 2_000L;
        List<PeerStatus> results = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<PeerStatus>> futures = new ArrayList<>();
            for (Callable<PeerStatus> task : tasks) {
                futures.add(executor.submit(task));
            }
            for (int i = 0; i < futures.size(); i++) {
                PeerStatus fallback = fallbackPeer(i);
                try {
                    PeerStatus result = futures.get(i).get(overallTimeoutMs, TimeUnit.MILLISECONDS);
                    results.add(result != null ? result : fallback);
                } catch (TimeoutException e) {
                    futures.get(i).cancel(true);
                    results.add(withDetail(fallback, "probe_timeout"));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    futures.get(i).cancel(true);
                    results.add(withDetail(fallback, "probe_interrupted"));
                } catch (ExecutionException | RuntimeException e) {
                    results.add(withDetail(fallback, "probe_failed"));
                }
            }
        }
        return List.copyOf(results);
    }

    private PeerStatus probeApiPeer(String name, String role, String baseUrl) {
        try {
            OpsProbeClient.HttpResult result = probeClient.get(baseUrl + "/api/v1/meta/runtime");
            TlsStatus tls = tlsStatus(baseUrl);
            if (result == null || result.status() == OpsProbeClient.UNREACHABLE) {
                return new PeerStatus(name, role, baseUrl, "UNREACHABLE",
                        OpsReleaseMetadata.ReleaseMetadata.unknown(), tls, null, null, null,
                        "transport_error");
            }
            if (!result.ok()) {
                return new PeerStatus(name, role, baseUrl, "DOWN",
                        OpsReleaseMetadata.ReleaseMetadata.unknown(), tls, null, null, null,
                        "http_" + result.status());
            }
            OpsReleaseMetadata.ReleaseMetadata runtime = parseRuntime(result.body());
            if (runtime == null) {
                return new PeerStatus(name, role, baseUrl, "DOWN",
                        OpsReleaseMetadata.ReleaseMetadata.unknown(), tls, null, null, null,
                        "invalid_payload");
            }
            return new PeerStatus(name, role, baseUrl, "UP", runtime, tls, null, null, null,
                    "ok");
        } catch (RuntimeException e) {
            return new PeerStatus(name, role, baseUrl, "UNREACHABLE",
                    OpsReleaseMetadata.ReleaseMetadata.unknown(), tlsUnavailable(baseUrl),
                    null, null, null, "probe_failed");
        }
    }

    private OpsReleaseMetadata.ReleaseMetadata parseRuntime(String body) {
        try {
            if (body == null || body.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isObject()) {
                return null;
            }
            String sha = sanitizeRuntimeToken(text(root, "releaseSha"), false);
            String version = sanitizeRuntimeToken(text(root, "version"), false);
            String builtAt = sanitizeRuntimeToken(text(root, "builtAt"), true);
            return new OpsReleaseMetadata.ReleaseMetadata(
                    sha != null ? sha.toLowerCase(Locale.ROOT) : "unknown",
                    version != null ? version : "unknown",
                    builtAt != null ? builtAt : "unknown");
        } catch (JsonProcessingException | RuntimeException e) {
            return null;
        }
    }

    private static String sanitizeRuntimeToken(String value, boolean timestamp) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || "unknown".equalsIgnoreCase(trimmed)) {
            return null;
        }
        String pattern = timestamp ? "[A-Za-z0-9._:+-]{1,64}" : "[A-Za-z0-9._+-]{1,128}";
        return trimmed.matches(pattern) ? trimmed : null;
    }

    private PeerStatus probeSitePeer() {
        String siteUrl = properties.siteUrl();
        TlsStatus tls = tlsUnavailable(siteUrl);
        try {
            tls = tlsStatus(siteUrl);
            OpsProbeClient.HttpResult configResult =
                    probeClient.get(siteUrl + "/api/social/v1/config");
            boolean configOk = configResult != null && configResult.ok();
            PeerAppUpdate appUpdate = null;
            if (configOk) {
                appUpdate = parseSiteAppUpdate(configResult.body());
            }
            OpsProbeClient.HttpResult updateJs = probeClient.get(siteUrl + "/social/social-update.js");
            boolean jsOk = updateJs != null && updateJs.ok();
            String webReleaseVersion = jsOk ? parseWebReleaseVersion(updateJs.body()) : null;
            String status;
            String detail;
            if (jsOk || configOk) {
                status = "UP";
                detail = configOk && jsOk ? "ok" : (configOk ? "update_script_unavailable" : "config_unavailable");
            } else {
                boolean unreachable = (configResult == null
                        || configResult.status() == OpsProbeClient.UNREACHABLE)
                        && (updateJs == null || updateJs.status() == OpsProbeClient.UNREACHABLE);
                status = unreachable ? "UNREACHABLE" : "DOWN";
                detail = unreachable ? "transport_error"
                        : "http_" + (configResult != null && configResult.status() > 0
                                ? configResult.status() : "error");
            }
            return new PeerStatus("vercel", "site", siteUrl, status,
                    OpsReleaseMetadata.ReleaseMetadata.unknown(), tls, webReleaseVersion,
                    appUpdate, null, detail);
        } catch (RuntimeException e) {
            return new PeerStatus("vercel", "site", siteUrl, "UNREACHABLE",
                    OpsReleaseMetadata.ReleaseMetadata.unknown(), tls, null, null, null,
                    "probe_failed");
        }
    }

    private PeerAppUpdate parseSiteAppUpdate(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode update = root == null ? null : root.get("appUpdate");
            if (update == null || update.isNull() || !update.isObject()) {
                return null;
            }
            String name = text(update, "latestVersionName");
            JsonNode codeNode = update.get("latestVersionCode");
            Integer code = codeNode != null && codeNode.isInt() ? codeNode.intValue() : null;
            if (name == null && code == null) {
                return null;
            }
            return new PeerAppUpdate(name, code);
        } catch (JsonProcessingException | RuntimeException e) {
            return null;
        }
    }

    private String parseWebReleaseVersion(String body) {
        if (body == null) {
            return null;
        }
        Matcher matcher = WEB_RELEASE_PATTERN.matcher(body);
        if (!matcher.find()) {
            return null;
        }
        String value = matcher.group(1).trim();
        return sanitizeRuntimeToken(value, false);
    }

    private static String text(JsonNode root, String field) {
        if (root == null || !root.has(field) || root.get(field).isNull()) {
            return null;
        }
        JsonNode value = root.get(field);
        if (!value.isTextual()) {
            return null;
        }
        String text = value.textValue().trim();
        return text.isEmpty() ? null : text;
    }

    private TlsStatus tlsStatus(String baseUrl) {
        OpsProbeClient.CertificateInfo info = probeClient.certificate(baseUrl);
        if (info == null) {
            return new TlsStatus("UNAVAILABLE", null, null, false);
        }
        if (!"OK".equals(info.status()) || info.notAfter() == null) {
            return new TlsStatus(info.status() == null ? "UNAVAILABLE" : info.status(),
                    null, null, false);
        }
        long days = Duration.between(clock.instant(), info.notAfter()).toDays();
        boolean expiringSoon = days < properties.certExpiryWarnDays();
        return new TlsStatus("OK", info.notAfter(), days, expiringSoon);
    }

    private TlsStatus tlsUnavailable(String baseUrl) {
        OpsProbeClient.CertificateInfo info;
        try {
            info = probeClient.certificate(baseUrl);
        } catch (RuntimeException e) {
            info = null;
        }
        if (info == null || !"OK".equals(info.status()) || info.notAfter() == null) {
            return new TlsStatus(info == null || info.status() == null ? "UNAVAILABLE" : info.status(),
                    null, null, false);
        }
        long days = Duration.between(clock.instant(), info.notAfter()).toDays();
        return new TlsStatus("OK", info.notAfter(), days,
                days < properties.certExpiryWarnDays());
    }

    private PeerStatus fallbackPeer(int index) {
        return switch (index) {
            case 0 -> new PeerStatus("azure", "primary", properties.azureApiUrl(), "UNREACHABLE",
                    OpsReleaseMetadata.ReleaseMetadata.unknown(),
                    new TlsStatus("UNAVAILABLE", null, null, false), null, null, null,
                    "probe_unavailable");
            case 1 -> new PeerStatus("render", "backup", properties.renderApiUrl(), "UNREACHABLE",
                    OpsReleaseMetadata.ReleaseMetadata.unknown(),
                    new TlsStatus("UNAVAILABLE", null, null, false), null, null, null,
                    "probe_unavailable");
            default -> new PeerStatus("vercel", "site", properties.siteUrl(), "UNREACHABLE",
                    OpsReleaseMetadata.ReleaseMetadata.unknown(),
                    new TlsStatus("UNAVAILABLE", null, null, false), null, null, null,
                    "probe_unavailable");
        };
    }

    private static PeerStatus withDetail(PeerStatus peer, String detail) {
        return new PeerStatus(peer.name(), peer.role(), peer.url(), peer.status(), peer.runtime(),
                peer.tls(), peer.webReleaseVersion(), peer.appUpdate(), peer.matchesExpected(),
                detail);
    }

    // ---- Drift evaluation ------------------------------------------------

    private List<PeerStatus> evaluatePeers(List<PeerStatus> rawPeers,
                                           AdminOpsSettingsService.ReleaseExpectationView expected,
                                           Instant now) {
        List<PeerStatus> evaluated = new ArrayList<>(rawPeers.size());
        String expectedSha = expected == null ? null : expected.sha();
        String expectedVersion = expected == null ? null : expected.version();
        boolean shaKnown = isKnownSha(expectedSha);
        boolean versionKnown = isKnown(expectedVersion);
        for (PeerStatus peer : rawPeers) {
            Boolean matches = null;
            if ("site".equals(peer.role())) {
                if (versionKnown && peer.webReleaseVersion() != null) {
                    matches = normalizeVersion(expectedVersion)
                            .equals(normalizeVersion(peer.webReleaseVersion()));
                }
            } else if ("UP".equals(peer.status()) && peer.runtime() != null) {
                Boolean shaMatch = null;
                Boolean versionMatch = null;
                if (shaKnown && peer.runtime().hasReleaseSha()) {
                    shaMatch = expectedSha.equalsIgnoreCase(peer.runtime().releaseSha());
                }
                if (versionKnown && peer.runtime().hasVersion()) {
                    versionMatch = normalizeVersion(expectedVersion)
                            .equals(normalizeVersion(peer.runtime().version()));
                }
                if (shaMatch != null || versionMatch != null) {
                    matches = (shaMatch == null || shaMatch)
                            && (versionMatch == null || versionMatch);
                }
            }
            evaluated.add(new PeerStatus(peer.name(), peer.role(), peer.url(), peer.status(),
                    peer.runtime(), refreshTlsExpiring(peer.tls(), now), peer.webReleaseVersion(),
                    peer.appUpdate(), matches, peer.detail()));
        }
        return List.copyOf(evaluated);
    }

    private TlsStatus refreshTlsExpiring(TlsStatus tls, Instant now) {
        if (tls == null || tls.notAfter() == null) {
            return tls;
        }
        long days = Duration.between(now, tls.notAfter()).toDays();
        return new TlsStatus(tls.status(), tls.notAfter(), days,
                days < properties.certExpiryWarnDays());
    }

    private List<String> driftFlags(List<PeerStatus> peers,
                                    AdminOpsSettingsService.ReleaseExpectationView expected,
                                    AdminOpsSettingsService.AlertPipelineSettings alertPipeline,
                                    FlywayStatus flyway, DatabaseStatus database,
                                    OpsBackupInspector.BackupStatus backup,
                                    QueueStatus queueStatus,
                                    ContentSafetyQueueStatus contentSafety) {
        Set<String> flags = new LinkedHashSet<>();
        String expectedSha = expected == null ? null : expected.sha();
        String expectedVersion = expected == null ? null : expected.version();
        boolean shaKnown = isKnownSha(expectedSha);
        boolean versionKnown = isKnown(expectedVersion);
        boolean deployDrift = false;
        boolean versionDrift = false;
        boolean peerDown = false;
        boolean certExpiring = false;
        for (PeerStatus peer : peers) {
            if (!"UP".equals(peer.status())) {
                peerDown = true;
            }
            if ("site".equals(peer.role())) {
                if (versionKnown && peer.webReleaseVersion() != null
                        && !normalizeVersion(expectedVersion)
                        .equals(normalizeVersion(peer.webReleaseVersion()))) {
                    versionDrift = true;
                }
            } else if ("UP".equals(peer.status()) && peer.runtime() != null) {
                if (shaKnown && peer.runtime().hasReleaseSha()
                        && !expectedSha.equalsIgnoreCase(peer.runtime().releaseSha())) {
                    deployDrift = true;
                }
                if (versionKnown && peer.runtime().hasVersion()
                        && !normalizeVersion(expectedVersion)
                        .equals(normalizeVersion(peer.runtime().version()))) {
                    versionDrift = true;
                }
            }
            if (peer.tls() != null && peer.tls().daysRemaining() != null
                    && peer.tls().daysRemaining() < properties.certExpiryWarnDays()) {
                certExpiring = true;
            }
        }
        boolean backupStale = backup != null && backup.configured() && backup.stale();
        boolean restoreMissing = false;
        boolean restoreStale = false;
        if (backup != null && backup.configured() && backup.restoreDrill() != null
                && backup.restoreDrill().configured()) {
            String drillStatus = backup.restoreDrill().status();
            if ("ABSENT".equals(drillStatus)) {
                restoreMissing = true;
            } else if ("STALE".equals(drillStatus)) {
                restoreStale = true;
            }
        }
        boolean alertDisabled = alertPipeline != null && !alertPipeline.enabled();
        boolean alertDryRun = alertPipeline != null && alertPipeline.dryRun();
        boolean alertQueueDropped = queueStatus != null && queueStatus.dropped() > 0;
        boolean alertQueueFailures = queueStatus != null && queueStatus.failures() > 0;
        boolean contentQueueDropped = contentSafety != null && contentSafety.dropped() > 0;
        boolean contentQueueFailures = contentSafety != null && contentSafety.failures() > 0;
        boolean flywayFailed = flyway == null || !"UP".equals(flyway.status())
                || (flyway.failedCount() != null && flyway.failedCount() > 0);
        boolean databaseDown = database == null || !"UP".equals(database.status());

        if (deployDrift) flags.add("deploy_drift");
        if (versionDrift) flags.add("version_drift");
        if (peerDown) flags.add("peer_down");
        if (certExpiring) flags.add("cert_expiring");
        if (backupStale) flags.add("backup_stale");
        if (restoreMissing) flags.add("restore_drill_missing");
        if (restoreStale) flags.add("restore_drill_stale");
        if (alertDisabled) flags.add("alert_pipeline_disabled");
        if (alertDryRun) flags.add("alert_pipeline_dry_run");
        if (alertQueueDropped) flags.add("alert_queue_dropped");
        if (alertQueueFailures) flags.add("alert_queue_failures");
        if (contentQueueDropped) flags.add("content_safety_queue_dropped");
        if (contentQueueFailures) flags.add("content_safety_queue_failures");
        if (flywayFailed) flags.add("flyway_failed");
        if (databaseDown) flags.add("database_down");
        return List.copyOf(flags);
    }

    private static boolean isKnown(String value) {
        return value != null && !value.isBlank() && !"unknown".equalsIgnoreCase(value.trim());
    }

    private static boolean isKnownSha(String sha) {
        return isKnown(sha) && sha.trim().matches("[0-9a-fA-F]{7,64}");
    }

    private static String normalizeVersion(String value) {
        String trimmed = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        while (trimmed.startsWith("v") && trimmed.length() > 1
                && Character.isDigit(trimmed.charAt(1))) {
            trimmed = trimmed.substring(1);
        }
        return trimmed;
    }
}
