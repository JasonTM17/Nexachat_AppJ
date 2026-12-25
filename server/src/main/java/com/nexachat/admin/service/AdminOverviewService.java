package com.nexachat.admin.service;


import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
import com.nexachat.call.service.CallRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Real-query system overview for the admin dashboard. Answers are cached for
 * {@value #CACHE_TTL_SECONDS} seconds per window: the dashboard polls this
 * endpoint, and the heaviest aggregates (per-day series, database size) must
 * not fan out per click on a busy instance. Each requested window keeps its
 * own entry so switching between 7/30/90 days does not thrash a single slot.
 */
@Service
public class AdminOverviewService {

    private static final long CACHE_TTL_SECONDS = 30;
    private static final long STORAGE_CACHE_TTL_SECONDS = 300;
    private static final List<Integer> ALLOWED_DAYS = List.of(7, 30, 90);

    public record Kpis(long registrationsToday, long dau, long wau, long messagesToday,
                       long activeCalls, long databaseBytes, long uploadsBytes,
                       long pendingAlerts, double errorRate,
                       QueueHealth queue, ContentSafetyQueueHealth contentSafetyQueue,
                       long openSafetyReports, long openFeedReports, long overdueReports,
                       long activeContentSignals, long activeSafetySignals) {
    }

    public record QueueHealth(int depth, long dropped, long scanned, long alertsCreated,
                              boolean enabled, boolean dryRun) {
    }

    public record ContentSafetyQueueHealth(int depth, long dropped, long scanned,
                                           long signalsChanged, long failures,
                                           boolean enabled, boolean dryRun) {
    }

    public record SeriesPoint(String date, long registrations, long messages) {
    }

    public record Overview(Kpis kpis, int days, List<SeriesPoint> series, Instant generatedAt) {
    }

    private record Cached(Instant at, Overview overview) {
    }

    private record CachedStorage(Instant at, long databaseBytes, long uploadsBytes) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final CallRegistry callRegistry;
    private final MeterRegistry meterRegistry;
    private final AlertScanQueue scanQueue;
    private final ContentSafetyScanQueue contentSafetyQueue;
    private final AdminProperties properties;
    private final Path uploadsRoot;
    private final String storageProvider;
    private final AdminOpsSettingsService opsSettingsService;
    private final Map<Integer, Cached> cache = new ConcurrentHashMap<>();
    private volatile CachedStorage storageCache;

    public AdminOverviewService(JdbcTemplate jdbcTemplate,
                                CallRegistry callRegistry,
                                MeterRegistry meterRegistry,
                                AlertScanQueue scanQueue,
                                AdminProperties properties,
                                @Value("${nexachat.storage.root:./data/uploads}") String storageRoot) {
        this(jdbcTemplate, callRegistry, meterRegistry, scanQueue, properties, storageRoot,
                "local", (ContentSafetyScanQueue) null, null);
    }

    public AdminOverviewService(JdbcTemplate jdbcTemplate,
                                CallRegistry callRegistry,
                                MeterRegistry meterRegistry,
                                AlertScanQueue scanQueue,
                                AdminProperties properties,
                                @Value("${nexachat.storage.root:./data/uploads}") String storageRoot,
                                @Value("${nexachat.storage.provider:local}") String storageProvider) {
        this(jdbcTemplate, callRegistry, meterRegistry, scanQueue, properties, storageRoot,
                storageProvider, (ContentSafetyScanQueue) null, null);
    }

    public AdminOverviewService(JdbcTemplate jdbcTemplate,
                                CallRegistry callRegistry,
                                MeterRegistry meterRegistry,
                                AlertScanQueue scanQueue,
                                AdminProperties properties,
                                @Value("${nexachat.storage.root:./data/uploads}") String storageRoot,
                                @Value("${nexachat.storage.provider:local}") String storageProvider,
                                ObjectProvider<ContentSafetyScanQueue> contentSafetyQueueProvider) {
        this(jdbcTemplate, callRegistry, meterRegistry, scanQueue, properties, storageRoot,
                storageProvider,
                contentSafetyQueueProvider != null
                        ? contentSafetyQueueProvider.getIfAvailable() : null,
                null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AdminOverviewService(JdbcTemplate jdbcTemplate,
                                CallRegistry callRegistry,
                                MeterRegistry meterRegistry,
                                AlertScanQueue scanQueue,
                                AdminProperties properties,
                                @Value("${nexachat.storage.root:./data/uploads}") String storageRoot,
                                @Value("${nexachat.storage.provider:local}") String storageProvider,
                                ObjectProvider<ContentSafetyScanQueue> contentSafetyQueueProvider,
                                ObjectProvider<AdminOpsSettingsService> opsSettingsProvider) {
        this(jdbcTemplate, callRegistry, meterRegistry, scanQueue, properties, storageRoot,
                storageProvider,
                contentSafetyQueueProvider != null
                        ? contentSafetyQueueProvider.getIfAvailable() : null,
                opsSettingsProvider != null ? opsSettingsProvider.getIfAvailable() : null);
    }

    private AdminOverviewService(JdbcTemplate jdbcTemplate,
                                 CallRegistry callRegistry,
                                 MeterRegistry meterRegistry,
                                 AlertScanQueue scanQueue,
                                 AdminProperties properties,
                                 String storageRoot,
                                 String storageProvider,
                                 ContentSafetyScanQueue contentSafetyQueue,
                                 AdminOpsSettingsService opsSettingsService) {
        this.jdbcTemplate = jdbcTemplate;
        this.callRegistry = callRegistry;
        this.meterRegistry = meterRegistry;
        this.scanQueue = scanQueue;
        this.contentSafetyQueue = contentSafetyQueue;
        this.properties = properties;
        this.uploadsRoot = Path.of(storageRoot);
        this.storageProvider = storageProvider != null ? storageProvider : "local";
        this.opsSettingsService = opsSettingsService;
    }

    @Transactional(readOnly = true)
    public Overview overview(int days) {
        int safeDays = ALLOWED_DAYS.contains(days) ? days : 7;
        Instant now = Instant.now();
        Cached cached = cache.get(safeDays);
        if (cached != null && cached.at().plusSeconds(CACHE_TTL_SECONDS).isAfter(now)) {
            return cached.overview();
        }
        Overview overview = new Overview(kpis(), safeDays, series(safeDays), now);
        cache.put(safeDays, new Cached(now, overview));
        return overview;
    }

    private record UserCounts(long registrationsToday, long dau, long wau) {
    }

    private record ReportCounts(long openSafety, long openFeed, long overdue) {
    }

    private Kpis kpis() {
        UserCounts users = userCounts();
        long messagesToday = scalar(
                "SELECT count(*) FROM messages"
                        + " WHERE created_at >= date_trunc('day', now() AT TIME ZONE 'UTC')"
                        + " AT TIME ZONE 'UTC'");
        long activeCalls = callRegistry == null ? 0 : callRegistry.activeCallSessions().size();
        CachedStorage storage = storageTotals();
        long pendingAlerts = scalar("SELECT count(*) FROM message_alerts WHERE status = 'OPEN'");
        ReportCounts reports = reportCounts();
        return new Kpis(users.registrationsToday(), users.dau(), users.wau(), messagesToday,
                activeCalls, storage.databaseBytes(), storage.uploadsBytes(), pendingAlerts,
                httpErrorRate(), queueHealth(), contentSafetyQueueHealth(), reports.openSafety(),
                reports.openFeed(), reports.overdue(), activeContentSignals(),
                activeSafetySignals());
    }

    private CachedStorage storageTotals() {
        Instant now = Instant.now();
        CachedStorage cached = storageCache;
        if (cached != null && cached.at().plusSeconds(STORAGE_CACHE_TTL_SECONDS).isAfter(now)) {
            return cached;
        }
        CachedStorage fresh = new CachedStorage(
                now,
                scalar("SELECT pg_database_size(current_database())"),
                uploadsBytes());
        storageCache = fresh;
        return fresh;
    }

    private UserCounts userCounts() {
        UserCounts counts = jdbcTemplate.queryForObject("""
                SELECT
                    count(*) FILTER (
                        WHERE created_at >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'
                    ) AS registrations_today,
                    count(*) FILTER (
                        WHERE deleted_at IS NULL AND last_seen_at >= now() - interval '24 hours'
                    ) AS dau,
                    count(*) FILTER (
                        WHERE deleted_at IS NULL AND last_seen_at >= now() - interval '7 days'
                    ) AS wau
                FROM users
                WHERE account_kind = 'HUMAN'
                """, (rs, rowNum) -> new UserCounts(
                rs.getLong("registrations_today"),
                rs.getLong("dau"),
                rs.getLong("wau")));
        return counts == null ? new UserCounts(0L, 0L, 0L) : counts;
    }

    /**
     * Queue-workload KPIs alongside the legacy alert count. In the default
     * reference-only mode new message risk is stored only in
     * {@code safety_signals} and public-feed risk in
     * {@code content_safety_signals}; these counts make both visible without
     * exposing signal content or sender identity.
     */
    private ReportCounts reportCounts() {
        ReportCounts counts = jdbcTemplate.queryForObject("""
                SELECT
                    count(*) FILTER (
                        WHERE target_type IN ('USER', 'MESSAGE', 'CONVERSATION')
                    ) AS open_safety,
                    count(*) FILTER (
                        WHERE target_type IN ('POST', 'COMMENT', 'NOTE')
                    ) AS open_feed,
                    count(*) FILTER (
                        WHERE created_at < now() - interval '24 hours'
                    ) AS overdue
                FROM reports
                WHERE status = 'OPEN'
                """, (rs, rowNum) -> new ReportCounts(
                rs.getLong("open_safety"),
                rs.getLong("open_feed"),
                rs.getLong("overdue")));
        return counts == null ? new ReportCounts(0L, 0L, 0L) : counts;
    }

    private long activeContentSignals() {
        return scalar("""
                SELECT count(*) FROM content_safety_signals s
                LEFT JOIN public_posts p ON s.source_type = 'POST' AND p.id = s.source_id
                LEFT JOIN public_comments c ON s.source_type = 'COMMENT' AND c.id = s.source_id
                LEFT JOIN public_posts cp ON s.source_type = 'COMMENT' AND cp.id = c.post_id
                WHERE s.created_at > now() - interval '7 days'
                  AND (
                      (s.source_type = 'POST' AND p.id IS NOT NULL
                       AND p.deleted_at IS NULL AND p.hidden_at IS NULL)
                      OR (s.source_type = 'COMMENT' AND c.id IS NOT NULL
                          AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                          AND cp.id IS NOT NULL AND cp.deleted_at IS NULL
                          AND cp.hidden_at IS NULL)
                  )
                """);
    }

    private long activeSafetySignals() {
        return scalar("""
                SELECT count(*) FROM safety_signals s JOIN messages m ON s.message_id = m.id
                WHERE s.created_at > now() - interval '7 days'
                  AND s.edited_at IS NOT DISTINCT FROM m.edited_at
                  AND m.deleted_at IS NULL AND NOT m.peer_suppressed AND m.encryption IS NULL
                  AND m.type = 'TEXT' AND m.content IS NOT NULL
                  AND (m.expires_at IS NULL OR m.expires_at > now())
                  AND NOT EXISTS (SELECT 1 FROM conversations c
                                  WHERE c.id = m.conversation_id AND c.e2ee_enabled)
                  AND NOT EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                                  WHERE o.conversation_id = m.conversation_id
                                    AND o.user_id = m.sender_id)
                """);
    }

    private QueueHealth queueHealth() {
        // AlertScanQueue/AlertScanService honor the runtime DB override when
        // wired, so the overview card must show those effective flags.
        AdminOpsSettingsService.RuntimeAlertPipeline pipeline = activeAlertPipeline();
        if (scanQueue == null) {
            return new QueueHealth(0, 0, 0, 0, pipeline.enabled(), pipeline.dryRun());
        }
        return new QueueHealth(scanQueue.depth(), scanQueue.dropped(), scanQueue.scanned(),
                scanQueue.alertsCreated(), pipeline.enabled(), pipeline.dryRun());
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
                // Fall back to env defaults so the dashboard never fails here.
            }
        }
        return new AdminOpsSettingsService.RuntimeAlertPipeline(
                alertsEnabled(), alertsDryRun(), alertsReferenceOnly());
    }

    private ContentSafetyQueueHealth contentSafetyQueueHealth() {
        // ContentSafetyScanQueue still reads only AdminProperties, so report
        // the flags it actually honors.
        if (contentSafetyQueue == null) {
            return new ContentSafetyQueueHealth(0, 0, 0, 0, 0, alertsEnabled(), alertsDryRun());
        }
        return new ContentSafetyQueueHealth(contentSafetyQueue.depth(),
                contentSafetyQueue.dropped(), contentSafetyQueue.scanned(),
                contentSafetyQueue.signalsChanged(), contentSafetyQueue.failures(),
                alertsEnabled(), alertsDryRun());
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

    /**
     * Per-day registrations and message counts over the trailing window. All
     * day buckets are UTC — {@code first} is a UTC date, so the bucketing and
     * the series bound must resolve in UTC too rather than in the DB session
     * timezone, where {@code ::date} and {@code CURRENT_DATE} otherwise drift.
     */
    private List<SeriesPoint> series(int days) {
        LocalDate first = LocalDate.now(ZoneOffset.UTC).minusDays(days - 1L);
        // Bounds compare the raw timestamptz column to a UTC-midnight constant so
        // PostgreSQL can use created_at indexes instead of scanning the whole table.
        List<SeriesPoint> points = jdbcTemplate.query("""
                        WITH days AS (
                            SELECT generate_series(?::date, (now() AT TIME ZONE 'UTC')::date,
                                                   interval '1 day')::date AS day
                        ), regs AS (
                            SELECT (created_at AT TIME ZONE 'UTC')::date AS day, count(*) AS n
                            FROM users
                            WHERE account_kind = 'HUMAN'
                              AND created_at >= (?::date::timestamp AT TIME ZONE 'UTC') GROUP BY 1
                        ), msgs AS (
                            SELECT (created_at AT TIME ZONE 'UTC')::date AS day, count(*) AS n
                            FROM messages
                            WHERE created_at >= (?::date::timestamp AT TIME ZONE 'UTC') GROUP BY 1
                        )
                        SELECT days.day, COALESCE(regs.n, 0) AS registrations,
                               COALESCE(msgs.n, 0) AS messages
                        FROM days
                        LEFT JOIN regs ON regs.day = days.day
                        LEFT JOIN msgs ON msgs.day = days.day
                        ORDER BY days.day
                        """,
                (rs, rowNum) -> new SeriesPoint(
                        rs.getDate(1).toString(), rs.getLong(2), rs.getLong(3)),
                Date.valueOf(first), Date.valueOf(first), Date.valueOf(first));
        return points;
    }

    /**
     * 5xx share of instrumented HTTP requests since boot. Reads the
     * {@code http.server.requests} timers; zero traffic reports 0 rather than NaN.
     */
    private double httpErrorRate() {
        if (meterRegistry == null) {
            return 0.0;
        }
        double total = 0;
        double errors = 0;
        for (Timer timer : meterRegistry.find("http.server.requests").timers()) {
            double count = timer.count();
            total += count;
            String status = timer.getId().getTag("status");
            if (status != null && status.startsWith("5")) {
                errors += count;
            }
        }
        return total <= 0 ? 0.0 : errors / total;
    }

    private long uploadsBytes() {
        if ("s3".equalsIgnoreCase(storageProvider) || "azure".equalsIgnoreCase(storageProvider)) {
            if (jdbcTemplate == null) {
                return 0L;
            }
            try {
                Long total = jdbcTemplate.queryForObject("""
                        SELECT COALESCE((SELECT SUM(size_bytes) FROM message_attachments), 0)
                             + COALESCE((SELECT SUM(size_bytes) FROM public_images), 0)
                        """, Long.class);
                return total != null ? total : 0L;
            } catch (RuntimeException ex) {
                return 0L;
            }
        }
        if (!Files.isDirectory(uploadsRoot)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.walk(uploadsRoot, 16)) {
            return paths.filter(Files::isRegularFile)
                    .mapToLong(path -> {
                        try {
                            return Files.size(path);
                        } catch (IOException e) {
                            return 0L;
                        }
                    }).sum();
        } catch (IOException | UncheckedIOException | SecurityException e) {
            // Files.walk throws UncheckedIOException lazily when a directory is
            // unreadable or disappears mid-walk; the dashboard must degrade to 0
            // instead of turning the whole overview into a 500.
            return 0L;
        }
    }

    private long scalar(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }
}
