package com.nexachat.admin;

import com.nexachat.call.CallRegistry;
import com.nexachat.e2ee.E2eeSettingsService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

/**
 * Operator-facing health snapshot for the System page: the same signals the
 * platform already exposes through Actuator, condensed for the console so an
 * operator never needs raw Actuator access to triage.
 */
@RestController
@RequestMapping("/api/v1/admin/system")
public class AdminSystemController {

    private final JdbcTemplate jdbcTemplate;
    private final CallRegistry callRegistry;
    private final AlertScanQueue scanQueue;
    private final Path storageRoot;
    private final E2eeSettingsService e2eeSettingsService;

    public AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                                 AlertScanQueue scanQueue,
                                 @Value("${nexachat.storage.root:./data/uploads}") String storageRoot) {
        this(jdbcTemplate, callRegistry, scanQueue, storageRoot, (E2eeSettingsService) null);
    }

    @Autowired
    public AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                                 AlertScanQueue scanQueue,
                                 @Value("${nexachat.storage.root:./data/uploads}") String storageRoot,
                                 ObjectProvider<E2eeSettingsService> e2eeSettingsProvider) {
        this(jdbcTemplate, callRegistry, scanQueue, storageRoot,
                e2eeSettingsProvider != null ? e2eeSettingsProvider.getIfAvailable() : null);
    }

    private AdminSystemController(JdbcTemplate jdbcTemplate, CallRegistry callRegistry,
                                  AlertScanQueue scanQueue, String storageRoot,
                                  E2eeSettingsService e2eeSettingsService) {
        this.jdbcTemplate = jdbcTemplate;
        this.callRegistry = callRegistry;
        this.scanQueue = scanQueue;
        this.storageRoot = Path.of(storageRoot);
        this.e2eeSettingsService = e2eeSettingsService;
    }

    public record ServiceStatus(String name, String status, String detail) {
    }

    public record SystemHealth(String status, Instant checkedAt, long uptimeSeconds,
                               java.util.List<ServiceStatus> services) {
    }

    @GetMapping("/health")
    public SystemHealth health() {
        AdminGuard.requireStaff();
        java.util.List<ServiceStatus> services = new java.util.ArrayList<>();
        services.add(databaseStatus());
        services.add(flywayStatus());
        services.add(storageStatus());
        services.add(callStatus());
        services.add(scanStatus());
        services.add(e2eeStatus());
        boolean allUp = services.stream().allMatch(s -> "UP".equals(s.status()));
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        return new SystemHealth(allUp ? "UP" : "DEGRADED", Instant.now(), uptime,
                java.util.List.copyOf(services));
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

    private ServiceStatus storageStatus() {
        try {
            // C5-07: the uploads volume is what fills up, so usable space is
            // measured on the configured storage root — not the process's
            // working directory, which is unrelated to where uploads land.
            long usable = usableSpace(storageRoot);
            return new ServiceStatus("storage", usable > 0 ? "UP" : "DOWN",
                    "usable=" + (usable / (1024 * 1024)) + "MiB");
        } catch (SecurityException e) {
            return new ServiceStatus("storage", "DOWN", "unreadable");
        }
    }

    long usableSpace(Path root) {
        return root.toFile().getUsableSpace();
    }

    private ServiceStatus callStatus() {
        int active = callRegistry == null ? 0 : callRegistry.activeCallSessions().size();
        return new ServiceStatus("calls", "UP", "active=" + active);
    }

    private ServiceStatus scanStatus() {
        if (scanQueue == null) {
            return new ServiceStatus("alert-pipeline", "DOWN", "queue unavailable");
        }
        return new ServiceStatus("alert-pipeline", "UP",
                "depth=" + scanQueue.depth() + " dropped=" + scanQueue.dropped());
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
}
