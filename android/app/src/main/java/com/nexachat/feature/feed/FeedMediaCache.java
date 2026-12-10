package com.nexachat.feature.feed;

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
import androidx.media3.datasource.cache.CacheWriter;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import java.io.File;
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

    /** Warms the initial bytes of an adjacent Reel clip in {@link SimpleCache} asynchronously. */
    public static void prefetchPrefixAsync(
            @NonNull Context context,
            @NonNull OkHttpClient okHttpClient,
            @Nullable String absoluteUrl) {
        if (absoluteUrl == null || absoluteUrl.isBlank()) {
            return;
        }
        Context appContext = context.getApplicationContext();
        PREFETCH_EXECUTOR.execute(() -> {
            SimpleCache cache = getOrCreateCache(appContext);
            if (cache == null) {
                return;
            }
            DataSource.Factory factory = createDataSourceFactory(appContext, okHttpClient);
            if (!(factory instanceof CacheDataSource.Factory cacheFactory)) {
                return;
            }
            CacheDataSource cacheDataSource = cacheFactory.createDataSourceForDownloading();
            DataSpec spec = new DataSpec.Builder()
                    .setUri(Uri.parse(absoluteUrl))
                    .setLength(PREFETCH_BYTES)
                    .build();
            try {
                new CacheWriter(cacheDataSource, spec, null, null).cache();
            } catch (Throwable ignored) {
                LOGGER.fine("Prefetch skipped for " + absoluteUrl);
            }
        });
    }

    @Nullable
    static SimpleCache getOrCreateCache(@NonNull Context appContext) {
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
