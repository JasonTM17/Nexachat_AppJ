package com.nexachat.admin.controller;

import com.nexachat.call.service.CallRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/** C5-07: storage health measures the configured storage root, not the process CWD. */
@ExtendWith(MockitoExtension.class)
public class AdminSystemControllerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private CallRegistry callRegistry;
    @Mock
    private AlertScanQueue scanQueue;
    @Mock
    private ContentSafetyScanQueue contentSafetyQueue;

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void storageStatusReportsTheUsableSpaceOfTheConfiguredStorageRoot() {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        Path root = Path.of("configured-uploads");
        AdminSystemController controller = spy(controller(root.toString()));
        doReturn(63L * 1024 * 1024 + 2048).when(controller).usableSpace(root);

        AdminSystemController.ServiceStatus storage = storageService(controller.health());

        assertThat(storage.status()).isEqualTo("UP");
        assertThat(storage.detail()).isEqualTo("usable=63MiB");
        verify(controller).usableSpace(root);
    }

    @Test
    public void storageStatusIsDownWhenTheConfiguredRootHasNoUsableSpace() throws Exception {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        // A path with no volume behind it reads as zero usable space; the old
        // code would have measured the process directory instead and said UP.
        Path missingRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "nexachat-storage-status-missing-" + UUID.randomUUID());
        AdminSystemController controller = controller(missingRoot.toString());

        AdminSystemController.ServiceStatus storage = storageService(controller.health());

        assertThat(storage.status()).isEqualTo("DOWN");
        assertThat(storage.detail()).isEqualTo("usable=0MiB");
    }

    @Test
    void remoteStorageExposesProviderWithoutProbingLocalDisk() {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        when(contentSafetyQueue.depth()).thenReturn(1);
        AdminSystemController.AppInfo app = new AdminSystemController.AppInfo(
                "nexachat", "v1.2.101", "abc1234");
        for (String provider : List.of("s3", "azure")) {
            AdminSystemController controller = spy(new AdminSystemController(
                    jdbcTemplate, callRegistry, scanQueue, contentSafetyQueue, null,
                    properties(true, false), "configured-uploads", provider, app));

            AdminSystemController.SystemHealth health = controller.health();

            verify(controller, never()).usableSpace(any());
            assertThat(health.storage()).isEqualTo(new AdminSystemController.StorageStatus(
                    provider, "UNPROBED", "provider=" + provider + " probe=skipped", null));
            AdminSystemController.ServiceStatus storage = storageService(health);
            assertThat(storage.status()).isEqualTo("UNPROBED");
            assertThat(storage.detail()).isEqualTo("provider=" + provider + " probe=skipped");
            // UNPROBED is informational; other services are up, so the overall
            // status must not be degraded merely because local disk was skipped.
            assertThat(health.status()).isEqualTo("UP");
            assertThat(health.app()).isEqualTo(app);
        }
    }

    @Test
    public void flywayStatusOrdersLatestByInstalledRankRatherThanLexicographicVersion() {
        signInAsAdmin();
        when(jdbcTemplate.queryForObject(anyString(), org.mockito.ArgumentMatchers.eq(Integer.class)))
                .thenReturn(1);
        when(jdbcTemplate.queryForMap(anyString()))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0, String.class);
                    assertThat(sql.replaceAll("\\s+", " "))
                            .contains("ORDER BY installed_rank DESC LIMIT 1");
                    return Map.of("applied", 56L, "latest", "56");
                });

        AdminSystemController.ServiceStatus flyway = controller(Path.of("uploads").toString())
                .health().services().stream()
                .filter(s -> "flyway".equals(s.name()))
                .findFirst().orElseThrow();

        assertThat(flyway.detail()).isEqualTo("applied=56 latest=56");
    }

    @Test
    void healthIncludesAlertAndContentSafetyQueueCountersAndFlags() {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        when(contentSafetyQueue.depth()).thenReturn(3);
        when(contentSafetyQueue.dropped()).thenReturn(2L);
        when(contentSafetyQueue.scanned()).thenReturn(40L);
        when(contentSafetyQueue.signalsChanged()).thenReturn(5L);
        when(contentSafetyQueue.failures()).thenReturn(1L);
        when(scanQueue.depth()).thenReturn(1);
        when(scanQueue.dropped()).thenReturn(0L);
        when(scanQueue.scanned()).thenReturn(10L);
        when(scanQueue.alertsCreated()).thenReturn(2L);
        when(scanQueue.optOutSkips()).thenReturn(1L);
        when(scanQueue.failures()).thenReturn(0L);
        AdminSystemController controller = new AdminSystemController(
                jdbcTemplate, callRegistry, scanQueue, contentSafetyQueue, null,
                properties(true, true), "uploads", "local", app());

        AdminSystemController.SystemHealth health = controller.health();

        assertThat(health.contentSafetyQueue()).isEqualTo(
                new AdminSystemController.ContentSafetyQueueStatus(3, 2, 40, 5, 1, true, true));
        assertThat(health.alertQueue()).isEqualTo(
                new AdminSystemController.AlertQueueStatus(1, 0, 10, 2, 1, 0, true, true));
        AdminSystemController.ServiceStatus contentPipeline =
                service(health, "content-safety-pipeline");
        assertThat(contentPipeline.status()).isEqualTo("DEGRADED");
        assertThat(contentPipeline.detail())
                .contains("depth=3", "dropped=2", "scanned=40", "signals=5", "failures=1");
        AdminSystemController.ServiceStatus alertPipeline = service(health, "alert-pipeline");
        assertThat(alertPipeline.status()).isEqualTo("UP");
        assertThat(alertPipeline.detail())
                .contains("depth=1", "dropped=0", "scanned=10", "failures=0");
    }

    @Test
    void disabledScanningMarksBothPipelinesDegraded() {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        AdminSystemController controller = new AdminSystemController(
                jdbcTemplate, callRegistry, scanQueue, contentSafetyQueue, null,
                properties(false, false), "uploads", "local", app());
        AdminSystemController.SystemHealth health = controller.health();

        assertThat(health.alertQueue().enabled()).isFalse();
        assertThat(health.contentSafetyQueue().enabled()).isFalse();
        assertThat(service(health, "alert-pipeline").status()).isEqualTo("DEGRADED");
        assertThat(service(health, "content-safety-pipeline").status()).isEqualTo("DEGRADED");
    }

    @Test
    void alertQueueReportsEffectiveRuntimeOverrideWhileContentQueueStaysOnProperties() {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        AdminOpsSettingsService runtimeSettings = org.mockito.Mockito.mock(
                AdminOpsSettingsService.class);
        when(runtimeSettings.runtimeAlertPipeline()).thenReturn(
                new AdminOpsSettingsService.RuntimeAlertPipeline(false, true, false));
        // Env defaults say enabled=true, dryRun=false; the runtime override wins for the alert queue.
        AdminSystemController controller = new AdminSystemController(
                jdbcTemplate, callRegistry, scanQueue, contentSafetyQueue, null,
                runtimeSettings, properties(true, false), "uploads", "local", app());

        AdminSystemController.SystemHealth health = controller.health();

        assertThat(health.alertQueue().enabled()).isFalse();
        assertThat(health.alertQueue().dryRun()).isTrue();
        assertThat(service(health, "alert-pipeline").status()).isEqualTo("DEGRADED");
        // ContentSafetyScanQueue still reads AdminProperties directly, so its card reports that.
        assertThat(health.contentSafetyQueue().enabled()).isTrue();
        assertThat(health.contentSafetyQueue().dryRun()).isFalse();
    }

    @Test
    void runtimeOverrideFailureFallsBackToAdminPropertiesDefaults() {
        signInAsAdmin();
        stubUpstreamServiceChecks();
        AdminOpsSettingsService runtimeSettings = org.mockito.Mockito.mock(
                AdminOpsSettingsService.class);
        when(runtimeSettings.runtimeAlertPipeline()).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("db down"));
        AdminSystemController controller = new AdminSystemController(
                jdbcTemplate, callRegistry, scanQueue, contentSafetyQueue, null,
                runtimeSettings, properties(true, false), "uploads", "local", app());

        AdminSystemController.SystemHealth health = controller.health();

        assertThat(health.alertQueue().enabled()).isTrue();
        assertThat(health.alertQueue().dryRun()).isFalse();
        assertThat(service(health, "alert-pipeline").status()).isEqualTo("UP");
    }

    @Test
    void appInfoReadsSafeBuildMetadataFromPropertiesAndEnvironment() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("spring.application.name", "nexachat-api");
        env.setProperty("nexachat.build.version", "v1.2.101");
        env.setProperty("NEXACHAT_BUILD_SHA", "abc1234def567890");

        AdminSystemController.AppInfo info = AdminSystemController.appInfo(env);

        assertThat(info).isEqualTo(new AdminSystemController.AppInfo(
                "nexachat-api", "v1.2.101", "abc1234def567890"));
    }

    @Test
    void appInfoDropsUnsafeValuesAndFallsBackToRenderCommit() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("nexachat.build.version", "bad value with spaces");
        env.setProperty("RENDER_GIT_COMMIT", "0123456789abcdef");

        AdminSystemController.AppInfo info = AdminSystemController.appInfo(env);

        assertThat(info.name()).isEqualTo("nexachat");
        assertThat(info.version()).isNull();
        assertThat(info.build()).isEqualTo("0123456789abcdef");
    }

    private AdminSystemController controller(String storageRoot) {
        return new AdminSystemController(jdbcTemplate, callRegistry, scanQueue, storageRoot);
    }

    private static AdminProperties properties(boolean enabled, boolean dryRun) {
        return new AdminProperties(null,
                new AdminProperties.Alerts(enabled, dryRun, 1000, 32, 500, 120, 3, 10,
                        new AdminProperties.Alerts.Retention(false, true, 90, 200, 3_600_000),
                        true),
                new AdminProperties.Reveal(10), null);
    }

    private static AdminSystemController.AppInfo app() {
        return new AdminSystemController.AppInfo("nexachat", "v1.2.101", "abc1234");
    }

    private AdminSystemController.ServiceStatus storageService(
            AdminSystemController.SystemHealth health) {
        return service(health, "storage");
    }

    private AdminSystemController.ServiceStatus service(
            AdminSystemController.SystemHealth health, String name) {
        return health.services().stream()
                .filter(service -> name.equals(service.name()))
                .findFirst()
                .orElseThrow();
    }

    private void stubUpstreamServiceChecks() {
        when(jdbcTemplate.queryForObject(anyString(), org.mockito.ArgumentMatchers.eq(Integer.class)))
                .thenReturn(1);
        when(jdbcTemplate.queryForMap(anyString()))
                .thenReturn(Map.of("applied", 195L, "latest", "V62"));
    }

    private void signInAsAdmin() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new com.nexachat.common.dto.JwtPrincipal(UUID.randomUUID()), null,
                List.of(() -> "ROLE_ADMIN")));
    }
}
