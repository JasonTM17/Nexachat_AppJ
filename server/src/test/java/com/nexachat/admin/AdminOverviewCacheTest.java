package com.nexachat.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.service.AdminOverviewService;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/**
 * The overview cache must keep one slot per allowed window so switching
 * between 7/30/90 days does not recompute the KPIs and series every time.
 */
class AdminOverviewCacheTest {

    @Test
    void cachesEachWindowIndependently() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AtomicLong scalarQueries = new AtomicLong();
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenAnswer(inv -> {
            scalarQueries.incrementAndGet();
            return 1L;
        });
        AdminOverviewService service = new AdminOverviewService(
                jdbc, null, null, null, new AdminProperties(null, null, null, null),
                "non-existent-overview-cache-dir");

        AdminOverviewService.Overview seven = service.overview(7);
        long afterSeven = scalarQueries.get();
        assertThat(afterSeven).isGreaterThan(0);

        AdminOverviewService.Overview thirty = service.overview(30);
        long afterThirty = scalarQueries.get();
        assertThat(afterThirty).isGreaterThan(afterSeven);
        assertThat(thirty.days()).isEqualTo(30);

        // Returning to an already-cached window must not touch the database.
        assertThat(service.overview(7)).isSameAs(seven);
        assertThat(scalarQueries.get()).isEqualTo(afterThirty);
        assertThat(service.overview(30)).isSameAs(thirty);
        assertThat(scalarQueries.get()).isEqualTo(afterThirty);
        // Invalid windows normalize to 7 and reuse that cache entry.
        AdminOverviewService.Overview normalized = service.overview(15);
        assertThat(normalized.days()).isEqualTo(7);
        assertThat(scalarQueries.get()).isEqualTo(afterThirty);
    }

    @Test
    @SuppressWarnings("unchecked")
    void alertQueueReportsEffectiveRuntimeOverrideWhileContentQueueStaysOnProperties() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        AlertScanQueue alertQueue = mock(AlertScanQueue.class);
        when(alertQueue.depth()).thenReturn(2);
        when(alertQueue.dropped()).thenReturn(0L);
        when(alertQueue.scanned()).thenReturn(5L);
        when(alertQueue.alertsCreated()).thenReturn(1L);
        ContentSafetyScanQueue contentQueue = mock(ContentSafetyScanQueue.class);
        when(contentQueue.depth()).thenReturn(3);
        when(contentQueue.dropped()).thenReturn(0L);
        when(contentQueue.scanned()).thenReturn(7L);
        when(contentQueue.signalsChanged()).thenReturn(2L);
        when(contentQueue.failures()).thenReturn(0L);
        ObjectProvider<ContentSafetyScanQueue> contentProvider = mock(ObjectProvider.class);
        when(contentProvider.getIfAvailable()).thenReturn(contentQueue);
        AdminOpsSettingsService runtimeSettings = mock(AdminOpsSettingsService.class);
        when(runtimeSettings.runtimeAlertPipeline()).thenReturn(
                new AdminOpsSettingsService.RuntimeAlertPipeline(false, true, true));
        ObjectProvider<AdminOpsSettingsService> opsProvider = mock(ObjectProvider.class);
        when(opsProvider.getIfAvailable()).thenReturn(runtimeSettings);
        AdminProperties properties = new AdminProperties(null,
                new AdminProperties.Alerts(true, false, 1000, 32, 500, 120, 3, 10,
                        new AdminProperties.Alerts.Retention(false, true, 90, 200, 3_600_000),
                        true),
                new AdminProperties.Reveal(10), null);
        AdminOverviewService service = new AdminOverviewService(
                jdbc, null, null, alertQueue, properties,
                "non-existent-overview-cache-dir", "local", contentProvider, opsProvider);

        AdminOverviewService.Kpis kpis = service.overview(7).kpis();

        // Alert queue honors runtime DB settings; content-safety queue still reads env props.
        assertThat(kpis.queue().enabled()).isFalse();
        assertThat(kpis.queue().dryRun()).isTrue();
        assertThat(kpis.contentSafetyQueue().enabled()).isTrue();
        assertThat(kpis.contentSafetyQueue().dryRun()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void surfacesContentSafetyQueueCounters() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        ContentSafetyScanQueue queue = mock(ContentSafetyScanQueue.class);
        when(queue.depth()).thenReturn(4);
        when(queue.dropped()).thenReturn(2L);
        when(queue.scanned()).thenReturn(30L);
        when(queue.signalsChanged()).thenReturn(6L);
        when(queue.failures()).thenReturn(1L);
        ObjectProvider<ContentSafetyScanQueue> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(queue);
        AdminProperties properties = new AdminProperties(null,
                new AdminProperties.Alerts(true, true, 1000, 32, 500, 120, 3, 10,
                        new AdminProperties.Alerts.Retention(false, true, 90, 200, 3_600_000),
                        true),
                new AdminProperties.Reveal(10), null);
        AdminOverviewService service = new AdminOverviewService(
                jdbc, null, null, null, properties,
                "non-existent-overview-cache-dir", "local", provider);

        AdminOverviewService.ContentSafetyQueueHealth health =
                service.overview(7).kpis().contentSafetyQueue();

        assertThat(health).isEqualTo(new AdminOverviewService.ContentSafetyQueueHealth(
                4, 2, 30, 6, 1, true, true));
    }
}
