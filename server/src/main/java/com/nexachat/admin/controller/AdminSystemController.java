package com.nexachat.admin.controller;

import com.nexachat.call.service.CallRegistry;
import com.nexachat.e2ee.service.E2eeSettingsService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/**
 * Operator-facing health snapshot for the System page: the same signals the
 * platform already exposes through Actuator, condensed for the console so an
 * operator never needs raw Actuator access to triage.
 */
@RestController
@RequestMapping("/api/v1/admin/system")
public class AdminSystemController {

    private static final Pattern SAFE_BUILD_TOKEN = Pattern.compile("[A-Za-z0-9._+-]{1,64}");
    private static final Pattern SAFE_PROVIDER = Pattern.compile("[a-z0-9_-]{1,20}");

    private final JdbcTemplate jdbcTemplate;
    private final CallRegistry callRegistry;
    private final AlertScanQueue scanQueue;
    private final ContentSafetyScanQueue contentSafetyQueue;
    private final Path storageRoot;
    private final String storageProvider;
    private final E2eeSettingsService e2eeSettingsService;
    private final AdminOpsSettingsService opsSettingsService;
    private final AdminProperties properties;
    private final AppInfo appInfo;

    public AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                                 AlertScanQueue scanQueue,
                                 @Value("${nexachat.storage.root:./data/uploads}") String storageRoot) {
        this(jdbcTemplate, callRegistry, scanQueue, null, null, null, null, storageRoot, "local",
                appInfo(null));
    }

    @Autowired
    public AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                                 AlertScanQueue scanQueue,
                                 @Value("${nexachat.storage.root:./data/uploads}") String storageRoot,
                                 ObjectProvider<E2eeSettingsService> e2eeSettingsProvider,
                                 ObjectProvider<ContentSafetyScanQueue> contentSafetyQueueProvider,
                                 ObjectProvider<AdminOpsSettingsService> opsSettingsProvider,
                                 @Value("${nexachat.storage.provider:local}") String storageProvider,
                                 AdminProperties properties,
                                 Environment environment) {
        this(jdbcTemplate, callRegistry, scanQueue,
                contentSafetyQueueProvider != null ? contentSafetyQueueProvider.getIfAvailable() : null,
                e2eeSettingsProvider != null ? e2eeSettingsProvider.getIfAvailable() : null,
                opsSettingsProvider != null ? opsSettingsProvider.getIfAvailable() : null,
                properties, storageRoot, storageProvider, appInfo(environment));
    }

    AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                          AlertScanQueue scanQueue, ContentSafetyScanQueue contentSafetyQueue,
                          E2eeSettingsService e2eeSettingsService, AdminProperties properties,
                          String storageRoot, String storageProvider, AppInfo appInfo) {
        this(jdbcTemplate, callRegistry, scanQueue, contentSafetyQueue, e2eeSettingsService, null,
                properties, storageRoot, storageProvider, appInfo);
    }

    AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                          AlertScanQueue scanQueue, ContentSafetyScanQueue contentSafetyQueue,
                          E2eeSettingsService e2eeSettingsService,
                          AdminOpsSettingsService opsSettingsService,
                          AdminProperties properties,
                          String storageRoot, String storageProvider, AppInfo appInfo) {
        this.jdbcTemplate = jdbcTemplate;
        this.callRegistry = callRegistry;
        this.scanQueue = scanQueue;
        this.contentSafetyQueue = contentSafetyQueue;
        this.e2eeSettingsService = e2eeSettingsService;
        this.opsSettingsService = opsSettingsService;
        this.properties = properties;
        this.storageRoot = Path.of(storageRoot);
        this.storageProvider = normalizeProvider(storageProvider);
        this.appInfo = appInfo != null ? appInfo : appInfo(null);
    }

    public record ServiceStatus(String name, String status, String detail) {
    }

    public record AppInfo(String name, String version, String build) {
    }

    public record StorageStatus(String provider, String status, String detail, Long usableMiB) {
    }

    public record AlertQueueStatus(int depth, long dropped, long scanned, long alertsCreated,
                                   long optOutSkips, long failures, boolean enabled, boolean dryRun) {
    }

    public record ContentSafetyQueueStatus(int depth, long dropped, long scanned,
                                            long signalsChanged, long failures,
                                            boolean enabled, boolean dryRun) {
    }

    public record SystemHealth(String status, Instant checkedAt, long uptimeSeconds,
                               AppInfo app, StorageStatus storage,
                               AlertQueueStatus alertQueue,
                               ContentSafetyQueueStatus contentSafetyQueue,
                               List<ServiceStatus> services) {
    }

    @GetMapping("/health")
    public SystemHealth health() {
        AdminGuard.requireStaff();
        StorageStatus storage = storageStatus();
        AlertQueueStatus alertQueue = alertQueueStatus();
        ContentSafetyQueueStatus contentSafetyQueue = contentSafetyQueueStatus();
        List<ServiceStatus> services = new ArrayList<>();
        services.add(databaseStatus());
        services.add(flywayStatus());
        services.add(new ServiceStatus("storage", storage.status(), storage.detail()));
        services.add(callStatus());
        services.add(alertPipelineStatus(alertQueue));
        services.add(contentSafetyPipelineStatus(contentSafetyQueue));
        services.add(e2eeStatus());
        // UNPROBED is an informational state for remote object stores that this
        // endpoint cannot probe; it must not make the whole deployment DEGRADED.
        boolean allUp = services.stream()
                .allMatch(s -> "UP".equals(s.status()) || "UNPROBED".equals(s.status()));
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        return new SystemHealth(allUp ? "UP" : "DEGRADED", Instant.now(), uptime,
                appInfo, storage, alertQueue, contentSafetyQueue, List.copyOf(services));
    }

    private ServiceStatus databaseStatus() {
        try {
            Integer one = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return new ServiceStatus("database", "UP", "select 1 -> " + one);
        } catch (RuntimeException e) {
            return new ServiceStatus("database", "DOWN", "query failed");
        }
    }

    private ServiceStatus flywayStatus() {
        try {
            Map<String, Object> row = jdbcTemplate.queryForMap("""
                    SELECT count(*) AS applied,
                           (SELECT version
                            FROM flyway_schema_history
                            WHERE success AND version IS NOT NULL
                            ORDER BY installed_rank DESC
                            LIMIT 1) AS latest
                    FROM flyway_schema_history WHERE success
                    """);
            return new ServiceStatus("flyway", "UP",
                    "applied=" + row.get("applied") + " latest=" + row.get("latest"));
        } catch (RuntimeException e) {
            return new ServiceStatus("flyway", "DOWN", "history unreadable");
        }
    }

    private StorageStatus storageStatus() {
        if (!"local".equals(storageProvider)) {
            // The uploads volume is not the active store for s3/azure; probing
            // the local disk would report healthy while object storage is down.
            return new StorageStatus(storageProvider, "UNPROBED",
                    "provider=" + storageProvider + " probe=skipped", null);
        }
        try {
            // C5-07: the uploads volume is what fills up, so usable space is
            // measured on the configured storage root — not the process's
            // working directory, which is unrelated to where uploads land.
            long usable = usableSpace(storageRoot);
            long usableMiB = usable / (1024 * 1024);
            return new StorageStatus("local", usable > 0 ? "UP" : "DOWN",
                    "usable=" + usableMiB + "MiB", usableMiB);
        } catch (SecurityException e) {
            return new StorageStatus("local", "DOWN", "unreadable", null);
        }
    }

    public long usableSpace(Path root) {
        return root.toFile().getUsableSpace();
    }

    private ServiceStatus callStatus() {
        int active = callRegistry == null ? 0 : callRegistry.activeCallSessions().size();
        return new ServiceStatus("calls", "UP", "active=" + active);
    }

    private AlertQueueStatus alertQueueStatus() {
        // The alert queue honors the runtime DB override (AdminOpsSettingsService)
        // on its enqueue/drain hot path, so health must report those effective
        // flags rather than stale AdminProperties defaults.
        AdminOpsSettingsService.RuntimeAlertPipeline pipeline = activeAlertPipeline();
        boolean enabled = pipeline.enabled();
        boolean dryRun = pipeline.dryRun();
        if (scanQueue == null) {
            return new AlertQueueStatus(0, 0, 0, 0, 0, 0, enabled, dryRun);
        }
        return new AlertQueueStatus(scanQueue.depth(), scanQueue.dropped(), scanQueue.scanned(),
                scanQueue.alertsCreated(), scanQueue.optOutSkips(), scanQueue.failures(),
                enabled, dryRun);
    }

    private AdminOpsSettingsService.RuntimeAlertPipeline activeAlertPipeline() {
        if (opsSettingsService != null) {
            try {
                AdminOpsSettingsService.RuntimeAlertPipeline runtime =
                        opsSettingsService.runtimeAlertPipeline();
                if (runtime != null) {
                    return runtime;
                }
            } catch (RuntimeException ignored) {
                // Fall back to the static env defaults so health never fails here.
            }
        }
        return new AdminOpsSettingsService.RuntimeAlertPipeline(
                alertsEnabled(), alertsDryRun(), alertsReferenceOnly());
    }

    private ServiceStatus alertPipelineStatus(AlertQueueStatus queue) {
        if (scanQueue == null) {
            return new ServiceStatus("alert-pipeline", "DOWN", "queue unavailable");
        }
        return new ServiceStatus("alert-pipeline",
                queueStatus(queue.enabled(), queue.dropped(), queue.failures()),
                "depth=" + queue.depth() + " dropped=" + queue.dropped()
                        + " scanned=" + queue.scanned() + " failures=" + queue.failures());
    }

    private ContentSafetyQueueStatus contentSafetyQueueStatus() {
        // ContentSafetyScanQueue currently reads only AdminProperties on its
        // drain path, so these flags mirror what it actually honors.
        boolean enabled = alertsEnabled();
        boolean dryRun = alertsDryRun();
        if (contentSafetyQueue == null) {
            return new ContentSafetyQueueStatus(0, 0, 0, 0, 0, enabled, dryRun);
        }
        return new ContentSafetyQueueStatus(contentSafetyQueue.depth(),
                contentSafetyQueue.dropped(), contentSafetyQueue.scanned(),
                contentSafetyQueue.signalsChanged(), contentSafetyQueue.failures(),
                enabled, dryRun);
    }

    private ServiceStatus contentSafetyPipelineStatus(ContentSafetyQueueStatus queue) {
        if (contentSafetyQueue == null) {
            return new ServiceStatus("content-safety-pipeline", "DOWN", "queue unavailable");
        }
        return new ServiceStatus("content-safety-pipeline",
                queueStatus(queue.enabled(), queue.dropped(), queue.failures()),
                "depth=" + queue.depth() + " dropped=" + queue.dropped()
                        + " scanned=" + queue.scanned() + " signals=" + queue.signalsChanged()
                        + " failures=" + queue.failures());
    }

    private static String queueStatus(boolean enabled, long dropped, long failures) {
        if (!enabled || dropped > 0 || failures > 0) {
            return "DEGRADED";
        }
        return "UP";
    }

    private boolean alertsEnabled() {
        return properties == null || properties.alerts() == null || properties.alerts().enabled();
    }

    private boolean alertsDryRun() {
        return properties != null && properties.alerts() != null && properties.alerts().dryRun();
    }

    private boolean alertsReferenceOnly() {
        return properties == null || properties.alerts() == null
                || properties.alerts().referenceOnly();
    }

    private ServiceStatus e2eeStatus() {
        if (e2eeSettingsService == null) {
            return new ServiceStatus("e2ee", "UP", "policy=env-default");
        }
        try {
            E2eeSettingsService.EffectivePolicy p = e2eeSettingsService.effectivePolicy();
            return new ServiceStatus("e2ee", "UP",
                    "activation=" + (p.activationEnabled() ? "on" : "off")
                            + " ui=" + (p.settingsUiEnabled() ? "on" : "off")
                            + " requireV2=" + p.requireV2()
                            + " maxDevices=" + p.maxActiveDevices());
        } catch (RuntimeException e) {
            return new ServiceStatus("e2ee", "DEGRADED", "policy unreadable");
        }
    }

    private static String normalizeProvider(String raw) {
        if (raw == null) {
            return "local";
        }
        String provider = raw.trim().toLowerCase(Locale.ROOT);
        if (provider.isEmpty()) {
            return "local";
        }
        return SAFE_PROVIDER.matcher(provider).matches() ? provider : "unknown";
    }

    static AppInfo appInfo(Environment environment) {
        String name = environment == null ? null : environment.getProperty("spring.application.name");
        String version = environment == null ? null : firstNonBlank(
                environment.getProperty("nexachat.build.version"),
                environment.getProperty("NEXACHAT_APP_VERSION"));
        if (version == null) {
            version = packageImplementationVersion();
        }
        String build = environment == null ? null : firstNonBlank(
                environment.getProperty("nexachat.build.sha"),
                environment.getProperty("NEXACHAT_BUILD_SHA"),
                environment.getProperty("RENDER_GIT_COMMIT"));
        String safeName = sanitizeToken(name);
        String safeVersion = sanitizeToken(version);
        String safeBuild = sanitizeToken(build);
        return new AppInfo(safeName != null ? safeName : "nexachat", safeVersion, safeBuild);
    }

    private static String packageImplementationVersion() {
        Package pkg = AdminSystemController.class.getPackage();
        return pkg == null ? null : pkg.getImplementationVersion();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String sanitizeToken(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return SAFE_BUILD_TOKEN.matcher(trimmed).matches() ? trimmed : null;
    }
}
