package com.nexachat.core.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.cache.DiskLruCacheWrapper;
import com.bumptech.glide.signature.ObjectKey;
import com.nexachat.core.common.AppConfig;
import dagger.hilt.android.EntryPointAccessors;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Shows a first-frame preview for a video message.
 *
 * <p>Remote videos are read through the authenticated client with HTTP range
 * requests, so only the container header and one key frame are downloaded
 * instead of the whole file. Frames are kept in a small in-memory cache keyed
 * by URL, and an extracted frame is also written to a bounded Glide disk cache
 * keyed by the video URI so a later app run — or a recycled row scrolled back —
 * shows the preview without touching the network at all. A failure leaves the
 * caller's placeholder in place.
 */
public final class VideoThumbnailLoader {

    private static final int MAX_CACHED_FRAMES = 24;
    private static final int MAX_FRAME_EDGE_PX = 640;
    private static final long FRAME_TIME_US = 500_000L;
    private static final int FRAME_JPEG_QUALITY = 85;
    private static final String FRAME_KEY_PREFIX = "video-frame|";

    private static final BoundedLruCache<String, Bitmap> CACHE =
            new BoundedLruCache<>(MAX_CACHED_FRAMES);
    // The cache monitor guards both frame entries and the session generation.
    private static long generation;
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "video-thumbnail");
        thread.setDaemon(true);
        return thread;
    });
    /** Lazily built Glide disk cache for extracted frames; guarded by {@link #DISK_LOCK}. */
    private static final Object DISK_LOCK = new Object();
    @Nullable private static DiskCache diskCache;

    private VideoThumbnailLoader() {}

    /** Drops decrypted preview frames when the account session ends. */
    public static void clear() {
        synchronized (CACHE) {
            generation++;
            CACHE.clear();
        }
    }

    /**
     * Session boundary: drops the in-memory frames and empties the on-disk frame cache,
     * so a shared device never shows the previous account's video previews.
     */
    public static void clearCachedFrames(@NonNull Context context) {
        clear();
        DiskCache frames = frameDiskCache(context);
        if (frames == null) {
            return;
        }
        try {
            frames.clear();
        } catch (RuntimeException ignored) {
            // A half-written entry is not worth failing logout over; the directory is
            // still swept by the media cache cleaner on the next session boundary.
        }
    }

    /**
     * Loads the preview for {@code url} into {@code target}. The caller must have
     * tagged {@code target} with the same {@code url}; a recycled row whose tag
     * changed meanwhile is left untouched.
     */
    public static void load(@NonNull ImageView target, @NonNull String url) {
        Context context = target.getContext().getApplicationContext();
        load(target, url, () -> frame(context, url), EXECUTOR,
                action -> new Handler(Looper.getMainLooper()).post(action));
    }

    /**
     * Memory, then disk, then network. The disk entry is written only after a
     * successful extraction, so a failed range fetch caches nothing.
     */
    @Nullable
    private static Bitmap frame(@NonNull Context context, @NonNull String url) {
        DiskCache frames = frameDiskCache(context);
        if (frames != null) {
            Bitmap persisted = readFrame(frames, url);
            if (persisted != null) {
                return persisted;
            }
        }
        Bitmap extracted = extract(context, url);
        if (extracted != null && frames != null) {
            writeFrame(frames, url, extracted);
        }
        return extracted;
    }

    @Nullable
    private static DiskCache frameDiskCache(@NonNull Context context) {
        synchronized (DISK_LOCK) {
            if (diskCache == null) {
                try {
                    File directory =
                            MediaCacheConfig.videoFrameCacheDirectory(context.getCacheDir());
                    diskCache = DiskLruCacheWrapper.get(
                            directory, MediaCacheConfig.GLIDE_VIDEO_FRAME_CACHE_BYTES);
                } catch (RuntimeException ignored) {
                    // No writable cache directory: previews stay memory-only.
                    return null;
                }
            }
            return diskCache;
        }
    }

    /** Glide cache key for one preview: the API-origin video URL, never a bearer token. */
    @NonNull
    static ObjectKey frameKey(@NonNull String url) {
        return new ObjectKey(FRAME_KEY_PREFIX + url);
    }

    @Nullable
    private static Bitmap readFrame(@NonNull DiskCache frames, @NonNull String url) {
        try {
            File file = frames.get(frameKey(url));
            if (file == null || !file.isFile()) {
                return null;
            }
            Bitmap decoded = BitmapFactory.decodeFile(file.getAbsolutePath());
            if (decoded == null) {
                // Unreadable entry (partial write, changed format): drop and refetch.
                frames.delete(frameKey(url));
            }
            return decoded;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void writeFrame(
            @NonNull DiskCache frames, @NonNull String url, @NonNull Bitmap frame) {
        try {
            frames.put(frameKey(url), file -> {
                try (OutputStream out = new FileOutputStream(file)) {
                    return frame.compress(Bitmap.CompressFormat.JPEG, FRAME_JPEG_QUALITY, out);
                } catch (IOException | RuntimeException ignored) {
                    // Returning false makes Glide discard the half-written entry.
                    return false;
                }
            });
        } catch (RuntimeException ignored) {
            // Cache write failures never fail the preview.
        }
    }

    // Injectable scheduling and decoding allow the session boundary to be tested
    // without Android media or real network requests.
    static void load(ImageView target, String url, Supplier<Bitmap> decoder,
            Executor worker, Consumer<Runnable> postToMain) {
        final long requestGeneration;
        synchronized (CACHE) {
            requestGeneration = generation;
            Bitmap cached = CACHE.get(url);
            if (cached != null) {
                target.setImageBitmap(cached);
                return;
            }
        }
        worker.execute(() -> {
            synchronized (CACHE) {
                if (generation != requestGeneration) {
                    return;
                }
            }
            Bitmap frame = decoder.get();
            if (frame == null) {
                return;
            }
            synchronized (CACHE) {
                if (generation != requestGeneration) {
                    return;
                }
                CACHE.put(url, frame);
            }
            postToMain.accept(() -> {
                synchronized (CACHE) {
                    if (generation == requestGeneration && url.equals(target.getTag())) {
                        target.setImageBitmap(frame);
                    }
                }
            });
        });
    }

    @Nullable
    private static Bitmap extract(Context context, String url) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            if (!isApiOrigin(url)) {
                // The authenticated client attaches the bearer token to every
                // request, so it must never be pointed at another host — or at
                // a non-http(s) scheme such as file:/content: from server data.
                return null;
            }
            OkHttpClient client = EntryPointAccessors
                    .fromApplication(context, MediaOkHttpEntryPoint.class)
                    .okHttpClient();
            retriever.setDataSource(new RangeDataSource(client, url));
            Bitmap frame = retriever.getFrameAtTime(
                    FRAME_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            return frame == null ? null : downscale(frame);
        } catch (RuntimeException ex) {
            return null;
        } finally {
            try {
                retriever.release();
            } catch (IOException | RuntimeException ignored) {
                // Nothing left to release.
            }
        }
    }

    /** True only for http(s) URLs on the API's scheme, host and port. */
    static boolean isApiOrigin(String url) {
        return isSameOrigin(HttpUrl.parse(url), HttpUrl.parse(AppConfig.API_BASE_URL));
    }

    static boolean isSameOrigin(@Nullable HttpUrl target, @Nullable HttpUrl api) {
        return AppConfig.isSameOrigin(target, api);
    }

    private static Bitmap downscale(Bitmap source) {
        int longest = Math.max(source.getWidth(), source.getHeight());
        if (longest <= MAX_FRAME_EDGE_PX) {
            return source;
        }
        float scale = (float) MAX_FRAME_EDGE_PX / longest;
        Bitmap scaled = Bitmap.createScaledBitmap(source,
                Math.max(1, Math.round(source.getWidth() * scale)),
                Math.max(1, Math.round(source.getHeight() * scale)), true);
        if (scaled != source) {
            source.recycle();
        }
        return scaled;
    }

    /**
     * Random-access reader over an authenticated URL using {@code Range} requests.
     * The whole fetch is capped at {@code maxBytes}: a declared size above the cap
     * is rejected on the HEAD probe, and reads past the cap abort mid-stream.
     */
    static final class RangeFetcher {
        private final OkHttpClient client;
        private final String url;
        private final long maxBytes;
        private long size = -2L;
        private long bytesRead;

        RangeFetcher(OkHttpClient client, String url, long maxBytes) {
            this.client = client;
            this.url = url;
            this.maxBytes = maxBytes;
        }

        synchronized long getSize() throws IOException {
            if (size != -2L) {
                return size;
            }
            Request request = new Request.Builder().url(url).head().build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    throw new IOException("HTTP " + response.code());
                }
                String length = response.header("Content-Length");
                long declared = length == null ? -1L : Long.parseLong(length);
                if (declared > maxBytes) {
                    throw new IOException(
                            "media too large: " + declared + " > " + maxBytes + " bytes");
                }
                size = declared;
            } catch (NumberFormatException ex) {
                size = -1L;
            }
            return size;
        }

        synchronized int readAt(long position, byte[] buffer, int offset, int length)
                throws IOException {
            if (length == 0) {
                return 0;
            }
            long total = getSize();
            if (total >= 0 && position >= total) {
                return -1;
            }
            long budget = maxBytes - bytesRead;
            if (budget <= 0) {
                throw new IOException("media fetch exceeded " + maxBytes + " bytes");
            }
            long last = position + length - 1;
            if (total >= 0) {
                last = Math.min(last, total - 1);
            } else {
                // Unknown total: never request more than the remaining budget.
                last = Math.min(last, position + budget - 1);
            }
            Request request = new Request.Builder()
                    .url(url)
                    .header("Range", "bytes=" + position + "-" + last)
                    .build();
            try (Response response = client.newCall(request).execute()) {
                ResponseBody body = response.body();
                if (response.code() != 206 || body == null) {
                    // A server that ignores Range would stream the whole file from byte 0.
                    throw new IOException("Range not honoured: HTTP " + response.code());
                }
                int read = 0;
                // The server may ignore the Range end and stream more than asked;
                // the counted stream aborts past the remaining budget.
                try (InputStream stream = new BoundedInputStream(body.byteStream(), budget)) {
                    while (read < length) {
                        int count = stream.read(buffer, offset + read, length - read);
                        if (count < 0) {
                            break;
                        }
                        read += count;
                    }
                }
                bytesRead += read;
                return read == 0 ? -1 : read;
            }
        }

        void close() {
            // Requests are closed per read.
        }
    }

    /** {@link MediaDataSource} adapter over {@link RangeFetcher}. */
    private static final class RangeDataSource extends MediaDataSource {
        private final RangeFetcher fetcher;

        RangeDataSource(OkHttpClient client, String url) {
            this.fetcher = new RangeFetcher(client, url, MediaCacheConfig.MAX_MEDIA_FETCH_BYTES);
        }

        @Override
        public synchronized long getSize() throws IOException {
            return fetcher.getSize();
        }

        @Override
        public int readAt(long position, byte[] buffer, int offset, int length) throws IOException {
            return fetcher.readAt(position, buffer, offset, length);
        }

        @Override
        public void close() {
            fetcher.close();
        }
    }
}
