package com.nexachat.feature.chat.map.model;

import android.content.Context;
import androidx.annotation.NonNull;
import com.nexachat.BuildConfig;
import com.nexachat.core.media.MediaCacheConfig;
import java.io.File;
import org.osmdroid.config.Configuration;
/**
 * Lazily applies the osmdroid configuration on first map use instead of during
 * {@code Application.onCreate}. The identifying user-agent is the abuse signal OSM's usage
 * policy asks for, and tile storage stays bounded inside the app's own cache directory.
 *
 * <p>Safe to call from any thread. Map screens call it before inflating a layout containing a
 * {@code MapView}; the background thumbnail loader calls it before touching the tile cache.
 */
public final class MapTileConfiguration {

    private static final Object LOCK = new Object();
    private static volatile boolean configured;

    private MapTileConfiguration() {
    }

    public static void ensureConfigured(@NonNull Context context) {
        if (configured) {
            return;
        }
        Context appContext = context.getApplicationContext();
        Context base = appContext == null ? context : appContext;
        synchronized (LOCK) {
            if (configured) {
                return;
            }
            File cacheDir = base.getCacheDir();
            var config = Configuration.getInstance();
            config.load(base, base.getSharedPreferences("osmdroid", Context.MODE_PRIVATE));
            config.setOsmdroidBasePath(cacheDir);
            config.setOsmdroidTileCache(new File(cacheDir, MediaCacheConfig.OSM_TILE_DIRECTORY_NAME));
            config.setTileFileSystemCacheMaxBytes(48L * 1024 * 1024);
            config.setTileFileSystemCacheTrimBytes(40L * 1024 * 1024);
            config.setUserAgentValue(BuildConfig.APPLICATION_ID + "/" + BuildConfig.VERSION_NAME
                    + " (https://nexachat.io.vn)");
            configured = true;
        }
    }
}
