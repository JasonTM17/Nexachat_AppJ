package com.nexachat.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.social.config.AppUpdateProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminOpsProperties;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.model.OpsReleaseMetadata;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
class AdminOpsStatusServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String AZURE = "https://azure.test";
    private static final String RENDER = "https://render.test";
    private static final String SITE = "https://site.test";

    private JdbcTemplate jdbc;
    private AdminOpsSettingsService settings;
    private OpsBackupInspector backupInspector;
    private AlertScanQueue queue;
    private ContentSafetyScanQueue contentQueue;
    private FakeProbeClient probe;
    private CannedClock clock;
    private AdminOpsStatusService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        settings = mock(AdminOpsSettingsService.class);
        backupInspector = mock(OpsBackupInspector.class);
        queue = mock(AlertScanQueue.class);
        contentQueue = mock(ContentSafetyScanQueue.class);
        probe = new FakeProbeClient();
        clock = new CannedClock(NOW);

        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1);
        when(jdbc.queryForMap(anyString())).thenReturn(Map.of(
                "current_version", "92", "applied_count", 92L, "failed_count", 0L));
        when(queue.depth()).thenReturn(2);
        when(queue.capacity()).thenReturn(1000);
        when(queue.dropped()).thenReturn(0L);
        when(queue.scanned()).thenReturn(40L);
        when(queue.alertsCreated()).thenReturn(3L);
        when(queue.optOutSkips()).thenReturn(2L);
        when(queue.failures()).thenReturn(0L);
        when(contentQueue.depth()).thenReturn(0);
        when(contentQueue.dropped()).thenReturn(0L);
        when(contentQueue.scanned()).thenReturn(0L);
        when(contentQueue.signalsChanged()).thenReturn(0L);
        when(contentQueue.failures()).thenReturn(0L);

        AdminOpsSettingsService.AlertPipelineDefaults defaults =
                new AdminOpsSettingsService.AlertPipelineDefaults(true, false, true);
        when(settings.defaults()).thenReturn(defaults);
        when(settings.effectiveAlertPipeline()).thenReturn(alertSettings(true, false, true, defaults));
        when(settings.effectiveReleaseExpectation()).thenReturn(new AdminOpsSettingsService.ReleaseExpectationView(
                "3d1273be4", "v1.2.102", null, 0L, "own_instance", null, null));

        when(backupInspector.inspect()).thenReturn(freshBackup());
        probe.respond(AZURE + "/api/v1/meta/runtime",
                new OpsProbeClient.HttpResult(200, runtimeJson("3d1273be4", "v1.2.102")));
        probe.respond(RENDER + "/api/v1/meta/runtime",
                new OpsProbeClient.HttpResult(200, runtimeJson("3d1273be4", "v1.2.102")));
        probe.respond(SITE + "/api/social/v1/config",
                new OpsProbeClient.HttpResult(200,
                        "{\"webEnabled\":true,\"appUpdate\":{\"latestVersionName\":\"1.2.102\",\"latestVersionCode\":1020102}}"));
        probe.respond(SITE + "/social/social-update.js",
                new OpsProbeClient.HttpResult(200, "export const WEB_RELEASE_VERSION = '1.2.102';"));

        MockEnvironment env = new MockEnvironment();
        env.setProperty("NEXACHAT_BUILD_SHA", "3d1273be4");
        env.setProperty("nexachat.build.version", "v1.2.102");
        env.setProperty("NEXACHAT_BUILD_BUILT_AT", "2026-12-23T01:02:03Z");
        service = newService(new AdminOpsProperties(AZURE, RENDER, SITE, null, null,
                30, 1000, 1000, 14, 24, 90), new OpsReleaseMetadata(env));
    }

    @Test
    void healthyStatusAggregatesReleaseFlywayQueueAppUpdatePeersAndBackup() {
        AdminOpsStatusService.OpsStatus status = service.status();

        assertThat(status.checkedAt()).isEqualTo(NOW);
        assertThat(status.release().releaseSha()).isEqualTo("3d1273be4");
        assertThat(status.release().version()).isEqualTo("v1.2.102");
        assertThat(status.release().builtAt()).isEqualTo("2026-12-23T01:02:03Z");
        assertThat(status.expectedRelease().sha()).isEqualTo("3d1273be4");
        assertThat(status.flyway().status()).isEqualTo("UP");
        assertThat(status.flyway().currentVersion()).isEqualTo("92");
        assertThat(status.flyway().appliedCount()).isEqualTo(92L);
        assertThat(status.flyway().failedCount()).isZero();
        assertThat(status.database().status()).isEqualTo("UP");
        assertThat(status.appUpdate().enabled()).isTrue();
        assertThat(status.appUpdate().latestVersionName()).isEqualTo("1.2.102");
        assertThat(status.appUpdate().latestVersionCode()).isEqualTo(1020102);
        assertThat(status.alertPipelineQueue().depth()).isEqualTo(2);
        assertThat(status.alertPipelineQueue().capacity()).isEqualTo(1000);
        assertThat(status.alertPipelineQueue().scanned()).isEqualTo(40L);
        assertThat(status.alertPipelineQueue().retentionEnabled()).isFalse();
        assertThat(status.alertPipelineQueue().retentionDryRun()).isTrue();
        assertThat(status.peers()).hasSize(3);
        assertThat(status.peers()).allSatisfy(peer -> {
            assertThat(peer.status()).isEqualTo("UP");
            assertThat(peer.tls().daysRemaining()).isEqualTo(60L);
            assertThat(peer.tls().expiringSoon()).isFalse();
            assertThat(peer.matchesExpected()).isTrue();
        });
        AdminOpsStatusService.PeerStatus site = status.peers().stream()
                .filter(p -> "vercel".equals(p.name())).findFirst().orElseThrow();
        assertThat(site.webReleaseVersion()).isEqualTo("1.2.102");
        assertThat(site.appUpdate().latestVersionName()).isEqualTo("1.2.102");
        assertThat(site.appUpdate().latestVersionCode()).isEqualTo(1020102);
        assertThat(status.backup().configured()).isTrue();
        assertThat(status.backup().status()).isEqualTo("OK");
        assertThat(status.driftFlags()).isEmpty();
        assertThat(status.healthy()).isTrue();
    }

    @Test
    void driftFlagsCoverDeployVersionCertBackupAlertFlywayAndPeerDown() {
        when(jdbc.queryForMap(anyString())).thenReturn(Map.of(
                "current_version", "92", "applied_count", 92L, "failed_count", 1L));
        AdminOpsSettingsService.AlertPipelineDefaults defaults =
                new AdminOpsSettingsService.AlertPipelineDefaults(true, false, true);
        when(settings.effectiveAlertPipeline()).thenReturn(alertSettings(false, true, false, defaults));
        when(backupInspector.inspect()).thenReturn(new OpsBackupInspector.BackupStatus(
                true, "STALE", "prod-old", NOW.minusSeconds(30 * 3600), 30.0, true, 24,
                new OpsBackupInspector.RestoreDrillStatus(true, "ABSENT", null, null, false),
                "manifest_older_than_threshold"));
        probe.respond(AZURE + "/api/v1/meta/runtime",
                new OpsProbeClient.HttpResult(200, runtimeJson("deadbeef1", "v1.2.101")));
        probe.respond(RENDER + "/api/v1/meta/runtime", new OpsProbeClient.HttpResult(503, "down"));
        probe.respond(SITE + "/social/social-update.js",
                new OpsProbeClient.HttpResult(200, "export const WEB_RELEASE_VERSION = '1.2.100';"));
        probe.respond(SITE + "/api/social/v1/config",
                new OpsProbeClient.HttpResult(503, "down"));
        probe.cert(AZURE, new OpsProbeClient.CertificateInfo("OK", NOW.plusSeconds(5L * 24 * 3600)));

        AdminOpsStatusService.OpsStatus status = service.status();

        assertThat(status.healthy()).isFalse();
        assertThat(status.driftFlags()).contains(
                "deploy_drift", "version_drift", "peer_down", "cert_expiring",
                "backup_stale", "restore_drill_missing", "alert_pipeline_disabled",
                "alert_pipeline_dry_run", "flyway_failed");
        AdminOpsStatusService.PeerStatus render = status.peers().stream()
                .filter(p -> "render".equals(p.name())).findFirst().orElseThrow();
        assertThat(render.status()).isEqualTo("DOWN");
        assertThat(render.detail()).isEqualTo("http_503");
        AdminOpsStatusService.PeerStatus azure = status.peers().stream()
                .filter(p -> "azure".equals(p.name())).findFirst().orElseThrow();
        assertThat(azure.runtime().releaseSha()).isEqualTo("deadbeef1");
        assertThat(azure.matchesExpected()).isFalse();
        assertThat(azure.tls().expiringSoon()).isTrue();
        assertThat(azure.tls().daysRemaining()).isEqualTo(5L);
    }

    @Test
    void reportsContentSafetyQueueSnapshotAndQueueBackpressureDriftFlags() {
        when(queue.dropped()).thenReturn(2L);
        when(queue.failures()).thenReturn(3L);
        when(contentQueue.depth()).thenReturn(4);
        when(contentQueue.dropped()).thenReturn(1L);
        when(contentQueue.scanned()).thenReturn(9L);
        when(contentQueue.signalsChanged()).thenReturn(2L);
        when(contentQueue.failures()).thenReturn(5L);

        AdminOpsStatusService.OpsStatus status = service.status();

        assertThat(status.contentSafetyQueue()).isEqualTo(
                new AdminOpsStatusService.ContentSafetyQueueStatus(4, 1L, 9L, 2L, 5L, true, false));
        assertThat(status.driftFlags()).contains(
                "alert_queue_dropped", "alert_queue_failures",
                "content_safety_queue_dropped", "content_safety_queue_failures");
        assertThat(status.healthy()).isFalse();
    }

    @Test
    void downPeersAndDatabaseFailuresNeverThrow() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        when(jdbc.queryForMap(anyString()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        when(settings.effectiveAlertPipeline())
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        when(settings.effectiveReleaseExpectation())
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        probe.respond(AZURE + "/api/v1/meta/runtime",
                new OpsProbeClient.HttpResult(OpsProbeClient.UNREACHABLE, null));
        probe.respond(RENDER + "/api/v1/meta/runtime",
                new OpsProbeClient.HttpResult(OpsProbeClient.UNREACHABLE, null));
        probe.respond(SITE + "/api/social/v1/config",
                new OpsProbeClient.HttpResult(OpsProbeClient.UNREACHABLE, null));
        probe.respond(SITE + "/social/social-update.js",
                new OpsProbeClient.HttpResult(OpsProbeClient.UNREACHABLE, null));

        AdminOpsStatusService.OpsStatus status = service.status();

        assertThat(status.database().status()).isEqualTo("DOWN");
        assertThat(status.flyway().status()).isEqualTo("DOWN");
        assertThat(status.alertPipeline().source()).isEqualTo("defaults");
        assertThat(status.expectedRelease().source()).isEqualTo("own_instance");
        assertThat(status.peers()).allSatisfy(peer -> assertThat(peer.status()).isEqualTo("UNREACHABLE"));
        assertThat(status.driftFlags()).contains("peer_down", "flyway_failed", "database_down");
    }

    @Test
    void cachesOutboundPeerProbesButReevaluatesExpectedReleaseDriftEachCall() {
        service.status();
        int callsAfterFirst = probe.httpCalls.get();
        service.status();
        assertThat(probe.httpCalls.get()).isEqualTo(callsAfterFirst);

        // Changing the expected release does not need a new outbound probe.
        when(settings.effectiveReleaseExpectation()).thenReturn(
                new AdminOpsSettingsService.ReleaseExpectationView(
                        "aaaaaaaa", "v1.2.102", "v1.2.102", 1L, "runtime", UUID.randomUUID(), NOW));
        AdminOpsStatusService.OpsStatus overridden = service.status();
        assertThat(probe.httpCalls.get()).isEqualTo(callsAfterFirst);
        assertThat(overridden.driftFlags()).contains("deploy_drift");
        assertThat(overridden.peers().stream().filter(p -> "azure".equals(p.name()))
                .findFirst().orElseThrow().matchesExpected()).isFalse();

        // After the cache TTL the peers are probed again.
        clock.advanceSeconds(31);
        service.status();
        assertThat(probe.httpCalls.get()).isGreaterThan(callsAfterFirst);
    }

    @Test
    void expectedReleaseVersionOnlyComparesVersionAndIgnoresUnknownPeerFields() {
        when(settings.effectiveReleaseExpectation()).thenReturn(
                new AdminOpsSettingsService.ReleaseExpectationView(
                        null, "v1.2.102", null, 1L, "runtime", UUID.randomUUID(), NOW));
        probe.respond(AZURE + "/api/v1/meta/runtime",
                new OpsProbeClient.HttpResult(200, "{\"releaseSha\":\"unknown\",\"version\":\"1.2.102\"}"));

        AdminOpsStatusService.OpsStatus status = service.status();

        assertThat(status.driftFlags()).isEmpty();
        AdminOpsStatusService.PeerStatus azure = status.peers().stream()
                .filter(p -> "azure".equals(p.name())).findFirst().orElseThrow();
        assertThat(azure.matchesExpected()).isTrue();
    }

    private AdminOpsStatusService newService(AdminOpsProperties props, OpsReleaseMetadata metadata) {
        AppUpdateProperties appUpdate = new AppUpdateProperties(true, 1020102, "1.2.102", 0,
                "", 15, "", "", "");
        AdminProperties adminProperties = new AdminProperties(null, null, null, null);
        return new AdminOpsStatusService(jdbc, settings, metadata, probe, backupInspector,
                props, queue, contentQueue, adminProperties, appUpdate, new ObjectMapper(), clock);
    }

    private static AdminOpsSettingsService.AlertPipelineSettings alertSettings(
            boolean enabled, boolean dryRun, boolean referenceOnly,
            AdminOpsSettingsService.AlertPipelineDefaults defaults) {
        return new AdminOpsSettingsService.AlertPipelineSettings(
                enabled, dryRun, referenceOnly, 1L, "runtime",
                new AdminOpsSettingsService.AlertPipelineOverrides(enabled, dryRun, referenceOnly),
                defaults, UUID.randomUUID(), NOW);
    }

    private static OpsBackupInspector.BackupStatus freshBackup() {
        return new OpsBackupInspector.BackupStatus(true, "OK", "prod-2026-12-23", NOW.minusSeconds(3600),
                1.0, false, 24,
                new OpsBackupInspector.RestoreDrillStatus(true, "OK", NOW.minusSeconds(86400 * 5L), 5L, false),
                "fresh");
    }

    private static String runtimeJson(String sha, String version) {
        return "{\"releaseSha\":\"" + sha + "\",\"version\":\"" + version + "\",\"builtAt\":\"2026-12-23T01:00:00Z\"}";
    }

    private static final class FakeProbeClient implements OpsProbeClient {
        private final Map<String, HttpResult> responses = new HashMap<>();
        private final Map<String, CertificateInfo> certs = new HashMap<>();
        private final AtomicInteger httpCalls = new AtomicInteger();

        void respond(String url, HttpResult result) {
            responses.put(url, result);
        }

        void cert(String url, CertificateInfo info) {
            certs.put(url, info);
        }

        @Override
        public HttpResult get(String url) {
            httpCalls.incrementAndGet();
            return responses.getOrDefault(url, new HttpResult(404, "not found"));
        }

        @Override
        public CertificateInfo certificate(String url) {
            return certs.getOrDefault(url, new CertificateInfo("OK", NOW.plusSeconds(60L * 24 * 3600)));
        }
    }

    private static final class CannedClock extends Clock {
        private Instant now;

        CannedClock(Instant start) {
            this.now = start;
        }

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
