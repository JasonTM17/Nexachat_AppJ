package com.nexachat.feature.feed.repository;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheKeyFactory;
import androidx.media3.datasource.cache.CacheWriter;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;
import okhttp3.OkHttpClient;
/**
 * Process-scoped Media3 {@link SimpleCache} for public feed & short-video clips (100 MiB LRU).
 * Wraps {@link OkHttpMediaDataSource.Factory} so authenticated Range requests and private-cacheable
 * clips replay from disk immediately without re-downloading.
 */
@OptIn(markerClass = UnstableApi.class)
public final class FeedMediaCache {

    private static final Logger LOGGER = Logger.getLogger("FeedMediaCache");
    private static final long MAX_CACHE_BYTES = 100L * 1024L * 1024L;
    private static final long PREFETCH_BYTES = 512L * 1024L;

    private static final Object LOCK = new Object();
    @Nullable private static volatile SimpleCache instance;
    private static final ExecutorService PREFETCH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "nexachat-reels-prefetch");
        thread.setDaemon(true);
        return thread;
    });
    private static final Object PREFETCH_LOCK = new Object();
    private static final Runnable PREFETCH_DRAIN = FeedMediaCache::drainPrefetch;
    @Nullable private static String pendingPrefetchUrl;
    @Nullable private static OkHttpClient pendingPrefetchClient;
    @Nullable private static WeakReference<Context> pendingPrefetchContext;
    @Nullable private static String runningPrefetchUrl;
    @Nullable private static CacheWriter runningPrefetchWriter;

    private FeedMediaCache() {
    }

    @NonNull
    public static DataSource.Factory createDataSourceFactory(
            @NonNull Context context, @NonNull OkHttpClient okHttpClient) {
        OkHttpMediaDataSource.Factory upstream = new OkHttpMediaDataSource.Factory(okHttpClient);
        SimpleCache cache = getOrCreateCache(context.getApplicationContext());
        if (cache == null) {
            return upstream;
        }
        return new CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    /**
     * Warms the initial bytes of an upcoming Reel clip in {@link SimpleCache} asynchronously.
     * Only the latest requested target is kept: rapid swiping replaces stale queued clips instead
     * of downloading every crossed page, and fully cached prefixes return without network I/O.
     */
    public static void prefetchPrefixAsync(
            @NonNull Context context,
            @NonNull OkHttpClient okHttpClient,
            @Nullable String absoluteUrl) {
        if (absoluteUrl == null || absoluteUrl.isBlank()) {
            return;
        }
        Context appContext = context.getApplicationContext();
        if (appContext == null) {
            return;
        }
        CacheWriter staleWriter = null;
        synchronized (PREFETCH_LOCK) {
            // A newer target supersedes the in-flight clip too, so its bandwidth goes to the
            // pooled active/next players instead of a page the viewer already swiped past.
            if (runningPrefetchWriter != null && !absoluteUrl.equals(runningPrefetchUrl)) {
                staleWriter = runningPrefetchWriter;
            }
            pendingPrefetchUrl = absoluteUrl;
            pendingPrefetchClient = okHttpClient;
            pendingPrefetchContext = new WeakReference<>(appContext);
        }
        if (staleWriter != null) {
            staleWriter.cancel();
        }
        PREFETCH_EXECUTOR.execute(PREFETCH_DRAIN);
    }

    private static void drainPrefetch() {
        String url;
        OkHttpClient okHttpClient;
        Context appContext;
        synchronized (PREFETCH_LOCK) {
            url = pendingPrefetchUrl;
            okHttpClient = pendingPrefetchClient;
            appContext = pendingPrefetchContext == null ? null : pendingPrefetchContext.get();
            pendingPrefetchUrl = null;
            pendingPrefetchClient = null;
            pendingPrefetchContext = null;
            if (url == null || okHttpClient == null || appContext == null
                    || url.equals(runningPrefetchUrl)) {
                return;
            }
            runningPrefetchUrl = url;
            runningPrefetchWriter = null;
        }
        try {
            prefetchPrefixNow(appContext, okHttpClient, url);
        } finally {
            synchronized (PREFETCH_LOCK) {
                if (url.equals(runningPrefetchUrl)) {
                    runningPrefetchUrl = null;
                    runningPrefetchWriter = null;
                }
            }
        }
    }

    private static void prefetchPrefixNow(
            @NonNull Context appContext, @NonNull OkHttpClient okHttpClient, @NonNull String absoluteUrl) {
        try {
            SimpleCache cache = getOrCreateCache(appContext);
            if (cache == null) {
                return;
            }
            DataSource.Factory factory = createDataSourceFactory(appContext, okHttpClient);
            if (!(factory instanceof CacheDataSource.Factory cacheFactory)) {
                return;
            }
            DataSpec spec = new DataSpec.Builder()
                    .setUri(Uri.parse(absoluteUrl))
                    .setLength(PREFETCH_BYTES)
                    .build();
            CacheKeyFactory keyFactory = cacheFactory.getCacheKeyFactory();
            String key = (keyFactory != null ? keyFactory : CacheKeyFactory.DEFAULT).buildCacheKey(spec);
            if (cache.getCachedBytes(key, 0L, PREFETCH_BYTES) >= PREFETCH_BYTES) {
                return;
            }
            CacheDataSource cacheDataSource = cacheFactory.createDataSourceForDownloading();
            CacheWriter writer = new CacheWriter(cacheDataSource, spec, null, null);
            synchronized (PREFETCH_LOCK) {
                if (!absoluteUrl.equals(runningPrefetchUrl)) {
                    return; // superseded before the download began
                }
                runningPrefetchWriter = writer;
            }
            writer.cache();
        } catch (Throwable ignored) {
            LOGGER.fine("Prefetch skipped for " + absoluteUrl);
        }
    }

    @Nullable
    public static SimpleCache getOrCreateCache(@NonNull Context appContext) {
        SimpleCache current = instance;
        if (current != null) {
            return current;
        }
        synchronized (LOCK) {
            if (instance != null) {
                return instance;
            }
            try {
                File dir = new File(appContext.getCacheDir(), "feed-media-cache");
                instance = new SimpleCache(
                        dir,
                        new LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
                        new StandaloneDatabaseProvider(appContext));
                return instance;
            } catch (Throwable error) {
                LOGGER.warning("Feed SimpleCache unavailable; falling back to streaming: "
                        + error.getMessage());
                return null;
            }
        }
    }

    /** Releases the shared Media3 SimpleCache handle so disk eviction can wipe its folder cleanly. */
    public static void releaseCacheIfInitialized() {
        synchronized (LOCK) {
            SimpleCache current = instance;
            if (current != null) {
                try {
                    current.release();
                } catch (Throwable ignored) {
                    // Best-effort release at logout or account deletion.
                }
                instance = null;
            }
        }
    }
}
