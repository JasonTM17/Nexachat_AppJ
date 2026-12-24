package com.nexachat.feature.chat.map.service;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import com.nexachat.R;
import com.nexachat.core.media.BoundedLruCache;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.osmdroid.config.Configuration;
import org.osmdroid.tileprovider.modules.SqlTileWriter;
import org.osmdroid.tileprovider.tilesource.TileSourceFactory;
import com.nexachat.feature.chat.map.model.LocationThumbnailMath;
import com.nexachat.feature.chat.map.model.MapTileConfiguration;
/**
 * Loads a static z16 OpenStreetMap tile thumbnail with a composited pin marker
 * for shared-location chat bubbles.
 *
 * <p>Tiles are read from the shared osmdroid disk cache first, then fetched
 * directly from OpenStreetMap using an unauthenticated HTTP client carrying the
 * app User-Agent — never through the NexaChat API proxy — so E2EE coordinates
 * never leave the device toward our servers. Any failure keeps the thumbnail
 * {@link View#GONE} so the card falls back cleanly to its existing icon row.
 */
public final class LocationThumbnailLoader {

    private static final int MAX_CACHED_THUMBNAILS = 24;
    private static final int MAX_TILE_BYTES = 327_680;
    private static final int CONNECT_TIMEOUT_MS = 4_000;
    private static final int READ_TIMEOUT_MS = 5_000;
    private static final int PIN_COLOR = 0xFFD93025;
    private static final long TILE_EXPIRY_MS = 7L * 24L * 60L * 60L * 1000L;

    private static final BoundedLruCache<String, Bitmap> CACHE =
            new BoundedLruCache<>(MAX_CACHED_THUMBNAILS);
    private static final AtomicLong GENERATION = new AtomicLong();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "location-thumbnail");
        thread.setDaemon(true);
        return thread;
    });
    @Nullable private static volatile SqlTileWriter diskCache;

    private LocationThumbnailLoader() {
    }

    public static void clear() {
        // Bumping the generation also invalidates loads already in flight, so a
        // thumbnail fetched before a logout cannot repopulate the cache after it.
        GENERATION.incrementAndGet();
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    /**
     * Binds a cached or asynchronously composited map thumbnail into {@code target}.
     * Sets {@code target}'s tag to {@code tagKey} so recycled rows never show a stale map.
     */
    public static void bind(
            @NonNull ImageView target,
            double lat,
            double lon,
            @NonNull String tagKey) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) {
            target.setTag(null);
            target.setImageDrawable(null);
            target.setVisibility(View.GONE);
            return;
        }
        Context appContext = target.getContext().getApplicationContext();
        String cacheKey = LocationThumbnailMath.cacheKey(lat, lon, LocationThumbnailMath.DEFAULT_ZOOM);
        target.setTag(tagKey);
        bind(target, cacheKey, tagKey,
                () -> loadAndComposite(appContext, lat, lon),
                EXECUTOR,
                action -> new Handler(Looper.getMainLooper()).post(action));
    }

    public static void bind(
            @NonNull ImageView target,
            @NonNull String cacheKey,
            @NonNull String tagKey,
            @NonNull Supplier<Bitmap> loader,
            @NonNull Executor worker,
            @NonNull Consumer<Runnable> postToMain) {
        long generation = GENERATION.get();
        synchronized (CACHE) {
            Bitmap cached = CACHE.get(cacheKey);
            if (cached != null) {
                target.setImageBitmap(cached);
                target.setVisibility(View.VISIBLE);
                return;
            }
        }
        target.setImageDrawable(null);
        target.setVisibility(View.GONE);
        worker.execute(() -> {
            if (generation != GENERATION.get() || !tagKey.equals(target.getTag())) {
                return;
            }
            Bitmap rendered = loader.get();
            if (rendered == null || generation != GENERATION.get()) {
                return;
            }
            synchronized (CACHE) {
                if (generation != GENERATION.get()) {
                    return;
                }
                CACHE.put(cacheKey, rendered);
            }
            postToMain.accept(() -> {
                if (generation == GENERATION.get() && tagKey.equals(target.getTag())) {
                    target.setImageBitmap(rendered);
                    target.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    @Nullable
    private static Bitmap loadAndComposite(@NonNull Context context, double lat, double lon) {
        MapTileConfiguration.ensureConfigured(context);
        LocationThumbnailMath.TileCoord coord = LocationThumbnailMath.tileFor(
                lat, lon, LocationThumbnailMath.DEFAULT_ZOOM);
        Bitmap tile = loadFromOsmdroidCache(coord);
        if (tile == null) {
            tile = fetchAndCacheTile(coord);
        }
        if (tile == null) {
            return null;
        }
        return compositePin(context, tile, coord.px(), coord.py());
    }

    @Nullable
    private static Bitmap loadFromOsmdroidCache(@NonNull LocationThumbnailMath.TileCoord coord) {
        try {
            SqlTileWriter writer = getDiskCache();
            if (writer == null) {
                return null;
            }
            long index = SqlTileWriter.getIndex(
                    LocationThumbnailMath.DEFAULT_ZOOM, coord.xtile(), coord.ytile());
            Drawable drawable = writer.loadTile(TileSourceFactory.MAPNIK, index);
            if (drawable instanceof BitmapDrawable bitmapDrawable) {
                return bitmapDrawable.getBitmap();
            }
        } catch (Throwable ignored) {
            // Disk cache unavailable or uninitialized; fall through to direct HTTP fetch.
        }
        return null;
    }

    @Nullable
    private static Bitmap fetchAndCacheTile(@NonNull LocationThumbnailMath.TileCoord coord) {
        String url = LocationThumbnailMath.tileUrl(
                LocationThumbnailMath.DEFAULT_ZOOM, coord.xtile(), coord.ytile());
        String ua = Configuration.getInstance().getUserAgentValue();
        if (ua == null || ua.isBlank()) {
            ua = "NexaChat-Android";
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", ua);
            conn.setInstanceFollowRedirects(false);
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            byte[] bytes;
            try (InputStream in = conn.getInputStream()) {
                bytes = readBounded(in, MAX_TILE_BYTES);
            }
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (decoded == null) {
                return null;
            }
            try {
                SqlTileWriter writer = getDiskCache();
                if (writer != null) {
                    long index = SqlTileWriter.getIndex(
                            LocationThumbnailMath.DEFAULT_ZOOM, coord.xtile(), coord.ytile());
                    writer.saveFile(TileSourceFactory.MAPNIK, index,
                            new ByteArrayInputStream(bytes),
                            System.currentTimeMillis() + TILE_EXPIRY_MS);
                }
            } catch (Throwable ignored) {
                // Disk cache write is best-effort.
            }
            return decoded;
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    @Nullable
    private static byte[] readBounded(@NonNull InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    @Nullable
    private static SqlTileWriter getDiskCache() {
        SqlTileWriter current = diskCache;
        if (current != null) {
            return current;
        }
        synchronized (LocationThumbnailLoader.class) {
            if (diskCache == null) {
                diskCache = new SqlTileWriter();
            }
            return diskCache;
        }
    }

    @Nullable
    private static Bitmap compositePin(
            @NonNull Context context,
            @NonNull Bitmap tile,
            float px,
            float py) {
        int width = Math.max(LocationThumbnailMath.TILE_SIZE, tile.getWidth());
        int height = Math.max(LocationThumbnailMath.TILE_SIZE, tile.getHeight());
        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawBitmap(tile, 0f, 0f, null);

        float scaledX = px * (width / (float) LocationThumbnailMath.TILE_SIZE);
        float scaledY = py * (height / (float) LocationThumbnailMath.TILE_SIZE);
        float density = context.getResources().getDisplayMetrics().density;
        float radius = 4f * density;

        Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowPaint.setColor(Color.argb(90, 0, 0, 0));
        canvas.drawCircle(scaledX, scaledY, radius, shadowPaint);

        Drawable pinDrawable = ContextCompat.getDrawable(context, R.drawable.ic_location);
        if (pinDrawable != null) {
            Drawable tinted = DrawableCompat.wrap(pinDrawable.mutate());
            DrawableCompat.setTint(tinted, PIN_COLOR);
            int pinSize = Math.round(32f * density);
            int left = Math.round(scaledX - pinSize / 2f);
            int top = Math.round(scaledY - pinSize);
            tinted.setBounds(left, top, left + pinSize, top + pinSize);
            tinted.draw(canvas);
        } else {
            Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            dotPaint.setColor(PIN_COLOR);
            canvas.drawCircle(scaledX, scaledY, radius * 1.5f, dotPaint);
        }
        // Crop to the card's ~1.73:1 aspect ratio centered on the pin's vertical offset so
        // points near the top or bottom edge of a 256px tile are never clipped by centerCrop.
        int cropHeight = Math.min(height, Math.round(width * 120f / 208f));
        int cropTop = Math.max(0, Math.min(height - cropHeight, Math.round(scaledY - cropHeight / 2f)));
        return Bitmap.createBitmap(out, 0, cropTop, width, cropHeight);
    }
}
