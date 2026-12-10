package com.nexachat.core.media;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.util.LruCache;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.R;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Decodes BlurHash placeholders off the UI thread and caches the result as drawables.
 *
 * <p>Decoding a 32x32 placeholder costs a few milliseconds of pure arithmetic, which
 * is enough to drop frames when a fast scroll binds a screenful of rows at once. The
 * decode runs on a bounded two-thread pool; the finished drawable is posted back only
 * when the target still wants it:
 *
 * <ul>
 *   <li>the identity token captured at request time matches {@link ImageView#getTag()}
 *       (a recycled row or a newer request tags the view differently), and
 *   <li>the hash recorded for that view is still the requested one.
 * </ul>
 *
 * <p>The cache holds drawables built from the <em>application</em> context resources,
 * so no Activity or view is retained. {@link #clear()} drops everything at a session
 * boundary; an in-flight decode from the previous session cannot refill it.
 */
public final class BlurHashCache {

    /** Placeholder edge in pixels; a preview never needs more detail than this. */
    public static final int PLACEHOLDER_EDGE_PX = 32;

    public static final int MAX_ENTRIES = 128;

    private static final int MIN_HASH_LENGTH = 6;
    private static final int MAX_HASH_LENGTH = 64;

    /** Guards the cache, the generation counter and the per-view request record. */
    private static final Object LOCK = new Object();
    /** Created on first use so a JVM unit-test run without the framework still loads. */
    @Nullable private static LruCache<String, BitmapDrawable> cache;
    /** Last hash requested per view; weak keys keep recycled views collectable. */
    private static final Map<ImageView, String> PENDING = new WeakHashMap<>();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "blurhash-decode");
        thread.setDaemon(true);
        return thread;
    });
    private static final long generation_init = 0L;
    private static final AtomicLong TOKEN_GEN = new AtomicLong(0L);
    private static long generation;

    private BlurHashCache() { }

    /**
     * Stamps a fresh request token on {@code target} at {@code R.id.tag_blurhash_token}
     * before starting Glide and async BlurHash decode.
     */
    public static long beginRequest(@NonNull ImageView target) {
        long token = TOKEN_GEN.incrementAndGet();
        target.setTag(R.id.tag_blurhash_token, token);
        return token;
    }

    /**
     * Marks full-resolution image delivery complete so any late background BlurHash
     * decode posting afterwards sees a negative token and aborts without overwriting.
     */
    public static void markFullResReady(@NonNull ImageView target, long expectedToken) {
        Object current = target.getTag(R.id.tag_blurhash_token);
        if (current instanceof Long value && value == expectedToken) {
            target.setTag(R.id.tag_blurhash_token, -expectedToken);
        }
    }

    /**
     * Loads {@code blurHash} asynchronously guarded by {@code R.id.tag_blurhash_token}.
     */
    public static void loadWithKeyedToken(
            @NonNull ImageView target,
            @Nullable String blurHash,
            long token) {
        loadInternal(target, blurHash, Long.valueOf(token), true);
    }

    /**
     * Synchronous cache-hit only: returns the placeholder for {@code blurHash}
     * when it has already been decoded, {@code null} otherwise. Pair with
     * {@link #load(ImageView, String)} so a miss decodes off the UI thread
     * instead of blocking scroll.
     */
    @Nullable
    public static BitmapDrawable peek(@Nullable String blurHash) {
        if (!isUsable(blurHash)) {
            return null;
        }
        synchronized (LOCK) {
            LruCache<String, BitmapDrawable> entries = cache();
            return entries == null ? null : entries.get(blurHash);
        }
    }

    /**
     * Shows the placeholder for {@code blurHash} in {@code target}, now if it is already
     * cached, otherwise as soon as the background decode finishes.
     *
     * <p>The view's current tag is the identity token, matching the tag the media
     * binders already set for their Glide request.
     */
    public static void load(@NonNull ImageView target, @Nullable String blurHash) {
        load(target, blurHash, target.getTag());
    }

    /**
     * Same as {@link #load(ImageView, String)} with an explicit identity token. A
     * {@code null} token is allowed: the view then only has to keep its tag {@code null}
     * and the same requested hash.
     */
    public static void load(
            @NonNull ImageView target,
            @Nullable String blurHash,
            @Nullable Object token) {
        loadInternal(target, blurHash, token, false);
    }

    private static void loadInternal(
            @NonNull ImageView target,
            @Nullable String blurHash,
            @Nullable Object token,
            boolean keyedTag) {
        if (!isUsable(blurHash)) {
            return;
        }
        final long requestGeneration;
        BitmapDrawable cached;
        synchronized (LOCK) {
            requestGeneration = generation;
            LruCache<String, BitmapDrawable> entries = cache();
            cached = entries == null ? null : entries.get(blurHash);
            PENDING.put(target, blurHash);
        }
        if (cached != null) {
            if (isCurrent(target, blurHash, token, keyedTag)) {
                target.setImageDrawable(cached);
            }
            return;
        }
        Resources resources = applicationResources(target);
        if (resources == null) {
            return;
        }
        final String hash = blurHash;
        EXECUTOR.execute(() -> {
            synchronized (LOCK) {
                if (generation != requestGeneration) {
                    return;
                }
            }
            BitmapDrawable decoded = decode(resources, hash);
            if (decoded == null) {
                return;
            }
            synchronized (LOCK) {
                if (generation != requestGeneration) {
                    return;
                }
                LruCache<String, BitmapDrawable> entries = cache();
                if (entries != null) {
                    entries.put(hash, decoded);
                }
            }
            // Post through the view itself so the callback runs on the main thread
            // without holding a Looper or Handler reference.
            target.post(() -> {
                if (isCurrent(target, hash, token, keyedTag)) {
                    target.setImageDrawable(decoded);
                }
            });
        });
    }

    /** Drops every decoded placeholder and invalidates in-flight decodes. */
    public static void clear() {
        synchronized (LOCK) {
            generation++;
            LruCache<String, BitmapDrawable> entries = cache();
            if (entries != null) {
                entries.evictAll();
            }
            PENDING.clear();
        }
    }

    public static int size() {
        synchronized (LOCK) {
            LruCache<String, BitmapDrawable> entries = cache();
            return entries == null ? 0 : entries.size();
        }
    }

    /**
     * The drawable cache, created once. {@code null} only when the framework LRU is
     * unavailable (a JVM unit test), where placeholders are simply not cached.
     */
    @Nullable
    private static LruCache<String, BitmapDrawable> cache() {
        if (cache != null) {
            return cache;
        }
        try {
            cache = new LruCache<String, BitmapDrawable>(MAX_ENTRIES) {
                @Override
                protected int sizeOf(String key, BitmapDrawable value) {
                    return 1;
                }
            };
        } catch (RuntimeException ignored) {
            return null;
        }
        return cache;
    }

    /** True for a hash this cache accepts: correct shape and decodable base83. */
    static boolean isUsable(@Nullable String hash) {
        return hash != null
                && hash.length() >= MIN_HASH_LENGTH
                && hash.length() <= MAX_HASH_LENGTH
                && BlurHashDecoder.isValid(hash);
    }

    @Nullable
    private static BitmapDrawable decode(@NonNull Resources resources, @NonNull String hash) {
        try {
            int[] pixels = BlurHashDecoder.decode(
                    hash, PLACEHOLDER_EDGE_PX, PLACEHOLDER_EDGE_PX);
            Bitmap bitmap = Bitmap.createBitmap(
                    pixels, PLACEHOLDER_EDGE_PX, PLACEHOLDER_EDGE_PX, Bitmap.Config.ARGB_8888);
            return new BitmapDrawable(resources, bitmap);
        } catch (RuntimeException | OutOfMemoryError ignored) {
            return null;
        }
    }

    static boolean isCurrent(
            @NonNull ImageView target,
            @NonNull String hash,
            @Nullable Object token,
            boolean keyedTag) {
        synchronized (LOCK) {
            if (!hash.equals(PENDING.get(target))) {
                return false;
            }
        }
        Object current = keyedTag
                ? target.getTag(R.id.tag_blurhash_token)
                : target.getTag();
        return current == token || (token != null && token.equals(current));
    }

    /**
     * Application resources, so a cached drawable never keeps an Activity alive. A
     * mock or detached view without a context simply skips the placeholder.
     */
    @Nullable
    private static Resources applicationResources(@NonNull ImageView target) {
        try {
            if (target.getContext() == null) {
                return null;
            }
            return target.getContext().getApplicationContext().getResources();
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
