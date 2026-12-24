package com.nexachat.core.media;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import com.bumptech.glide.Glide;
import com.nexachat.feature.chat.map.service.LocationThumbnailLoader;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.Cache;
import okhttp3.OkHttpClient;
/** Wipes downloaded attachment/media disk state on permanent account removal. */
@Singleton
public final class MediaCacheCleaner {

    private static final String MEDIA_UPLOADS_DIR = "media-uploads";

    private final Context context;
    private final OkHttpClient okHttpClient;

    @Inject
    public MediaCacheCleaner(
            @ApplicationContext @NonNull Context context,
            @NonNull OkHttpClient okHttpClient) {
        this.context = Objects.requireNonNull(context, "context").getApplicationContext();
        this.okHttpClient = Objects.requireNonNull(okHttpClient, "okHttpClient");
    }

    @NonNull
    public Completable clearForAccountDeletion() {
        return Completable.fromAction(() -> clearNow(true)).subscribeOn(Schedulers.io());
    }

    /**
     * Clears downloaded attachment cache, decrypted working copies, Glide RAM/disk cache,
     * and the in-memory BlurHash registry at logout or account switch, while leaving queued
     * outbox upload files untouched unless the full account is being deleted.
     */
    @NonNull
    public Completable clearForSessionBoundary() {
        return Completable.fromAction(() -> clearNow(false)).subscribeOn(Schedulers.io());
    }

    /**
     * Wipes the transient decrypted attachment working copies left in cache by a
     * previous process, plus the legacy pre-hardening OkHttp cache dir (which held
     * plaintext attachment bytes). Called on app start so cold at-rest storage
     * holds only the encrypted store.
     */
    @NonNull
    public Completable clearTransientAttachmentCopies() {
        return Completable.fromAction(() -> {
            File cacheDir = context.getCacheDir();
            deleteTree(MediaCacheConfig.transientAttachmentDirectory(cacheDir));
            // Legacy dir from pre-hardening installs; never written anymore, but
            // upgraded installs must shed its plaintext promptly, not only on
            // account deletion.
            deleteTree(MediaCacheConfig.okHttpDirectory(cacheDir));
            // Legacy plaintext video preview frames; never written anymore.
            deleteTree(MediaCacheConfig.videoFrameCacheDirectory(cacheDir));
            deleteVoiceRecordings(MediaCacheConfig.attachmentDirectory(cacheDir));
        }).subscribeOn(Schedulers.io());
    }

    private void clearNow(boolean clearQueuedUploads) {
        Cache cache = okHttpClient.cache();
        if (cache != null) {
            try {
                cache.evictAll();
            } catch (Exception ignored) {
                // Best-effort after the server already committed deletion.
            }
        }
        AttachmentBlurHashRegistry.clear();
        File cacheDir = context.getCacheDir();
        deleteTree(MediaCacheConfig.glideDirectory(cacheDir));
        // Legacy dir from pre-hardening installs; never written anymore.
        deleteTree(MediaCacheConfig.okHttpDirectory(cacheDir));
        // Encrypted attachment store and any decrypted working copies.
        deleteTree(MediaCacheConfig.attachmentDirectory(cacheDir));
        deleteTree(MediaCacheConfig.transientAttachmentDirectory(cacheDir));
        try {
            com.nexachat.feature.feed.repository.FeedMediaCache.releaseCacheIfInitialized();
        } catch (Throwable ignored) {
            // Safe when Media3 cache classes are unused in unit tests.
        }
        deleteTree(new File(cacheDir, "feed-media-cache"));
        deleteTree(new File(cacheDir, "camera-capture"));
        // Location tiles and thumbnails reveal viewed or shared coordinates;
        // they follow the same session-boundary wipe as the other media caches.
        deleteTree(new File(cacheDir, MediaCacheConfig.OSM_TILE_DIRECTORY_NAME));
        LocationThumbnailLoader.clear();
        if (clearQueuedUploads) {
            deleteTree(new File(cacheDir, MEDIA_UPLOADS_DIR));
        }
        try {
            Glide.get(context).clearDiskCache();
        } catch (Exception ignored) {
            // Glide may be uninitialized in tests.
        }
        try {
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    Glide.get(context).clearMemory();
                } catch (Exception ignored) {
                    // Glide may be uninitialized in tests.
                }
            });
        } catch (Exception ignored) {
            // Looper unavailable in pure JVM tests.
        }
    }

    private static void deleteVoiceRecordings(@NonNull File dir) {
        if (!dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isFile() && child.getName().startsWith("voice_") && child.getName().endsWith(".m4a")) {
                if (!child.delete()) {
                    child.deleteOnExit();
                }
            }
        }
    }

    private static void deleteTree(@NonNull File root) {
        if (!root.exists()) {
            return;
        }
        File[] children = root.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    deleteTree(child);
                } else if (!child.delete()) {
                    child.deleteOnExit();
                }
            }
        }
        if (!root.delete()) {
            root.deleteOnExit();
        }
    }
}
