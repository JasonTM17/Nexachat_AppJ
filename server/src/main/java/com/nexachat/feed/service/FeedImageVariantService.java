package com.nexachat.feed.service;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import com.nexachat.feed.support.FeedStore;
/**
 * On-demand resized JPEG variants for feed still images.
 *
 * <p>The controller resolves visibility on every request through
 * {@link FeedImageService#loadImageMetadata} before calling this service, so
 * the bounded in-memory cache only ever holds bytes the caller was already
 * authorized to read and never keys authorization state by user. Access
 * failures never reach the cache; restricted-audience responses still carry
 * {@code no-store, private} from the controller.
 *
 * <p>Rendering is best effort: WebP sources, corrupt or unsupported bytes,
 * unsafe decoded dimensions, images no wider than the requested variant, and
 * encoder failures return {@link Optional#empty()} so the controller can fall
 * back to the existing full-size response without throwing.
 */
@Service
public class FeedImageVariantService {

    /** Bump when resizing or JPEG encoding changes so ETags and cached bytes roll over. */
    public static final int ENCODER_VERSION = 1;

    /** Strict allowlist of card/thumbnail widths accepted by the image endpoint. */
    public static final Set<Integer> ALLOWED_WIDTHS = Set.of(320, 480, 640, 960);

    public static final float JPEG_QUALITY = 0.82f;

    /** Bound decoded source size before allocating pixel buffers. */
    public static final long MAX_SOURCE_PIXELS = 24_000_000L;

    /** Upper bound for the feed variant cache; the effective default is also capped by heap size. */
    public static final long MAX_CACHE_BYTES_CAP = 64L * 1024 * 1024;
    /** Share of the JVM max heap the feed variant cache may retain by default. */
    public static final double CACHE_HEAP_PERCENT = 0.03;
    public static final long DEFAULT_MAX_CACHE_BYTES = heapAwareCacheBudget(
            Runtime.getRuntime().maxMemory(), MAX_CACHE_BYTES_CAP, CACHE_HEAP_PERCENT);
    public static final int DEFAULT_MAX_CACHE_ENTRIES = 512;
    /** Concurrent on-demand renders allowed per JVM by default (fair queue beyond this). */
    public static final int DEFAULT_MAX_CONCURRENT_RENDERS = 2;

    private final long maxCacheBytes;
    private final int maxCacheEntries;
    private final int maxConcurrentRenders;
    private final Semaphore renderPermits;
    private final Map<VariantKey, byte[]> cache;
    private final Object cacheLock = new Object();
    private final ConcurrentHashMap<VariantKey, CompletableFuture<Optional<byte[]>>> inFlight =
            new ConcurrentHashMap<>();
    private long cachedBytes;

    /**
     * Production constructor: cache budget defaults to
     * {@code min(64 MiB, 3% of max heap)} so a small Render/Azure heap never
     * reserves a fixed 64 MiB of retained {@code byte[]}; an explicit positive
     * property overrides it. Concurrent renders default to 2 and are overridden
     * to 1 on the Render profile.
     */
    @Autowired
    public FeedImageVariantService(
            @Value("${nexachat.media.variants.feed-max-cache-bytes:0}") long maxCacheBytes,
            @Value("${nexachat.media.variants.max-cache-entries:512}") int maxCacheEntries,
            @Value("${nexachat.media.variants.max-concurrent-renders:2}") int maxConcurrentRenders) {
        long effectiveCacheBytes = maxCacheBytes > 0 ? maxCacheBytes : DEFAULT_MAX_CACHE_BYTES;
        if (effectiveCacheBytes <= 0 || maxCacheEntries <= 0) {
            throw new IllegalArgumentException("variant cache bounds must be positive");
        }
        if (maxConcurrentRenders <= 0) {
            throw new IllegalArgumentException("variant render concurrency must be positive");
        }
        this.maxCacheBytes = effectiveCacheBytes;
        this.maxCacheEntries = maxCacheEntries;
        this.maxConcurrentRenders = maxConcurrentRenders;
        this.renderPermits = new Semaphore(maxConcurrentRenders, true);
        this.cache = new LinkedHashMap<>(16, 0.75f, true);
    }

    /** Test/fallback default: heap-aware cache budget and default render bound. */
    public FeedImageVariantService() {
        this(0L, DEFAULT_MAX_CACHE_ENTRIES, DEFAULT_MAX_CONCURRENT_RENDERS);
    }

    public FeedImageVariantService(long maxCacheBytes, int maxCacheEntries) {
        this(maxCacheBytes, maxCacheEntries, DEFAULT_MAX_CONCURRENT_RENDERS);
    }

    /**
     * Heap-aware default cache budget: {@code min(cap, percent * maxHeap)}
     * with a 1-byte floor so pathological tiny heaps still construct.
     */
    public static long heapAwareCacheBudget(long maxHeapBytes, long capBytes, double heapPercent) {
        long fromHeap = (long) (Math.max(0L, maxHeapBytes) * heapPercent);
        return Math.max(1L, Math.min(capBytes, fromHeap));
    }

    /**
     * Parses the optional {@code w} query parameter. Absent or blank means
     * full-size, allowed widths must be exact members of {@link #ALLOWED_WIDTHS}.
     */
    public static Integer parseWidth(String rawWidth) {
        if (rawWidth == null || rawWidth.isBlank()) {
            return null;
        }
        final int width;
        try {
            width = Integer.parseInt(rawWidth.trim());
        } catch (NumberFormatException invalid) {
            throw invalidWidth();
        }
        if (!ALLOWED_WIDTHS.contains(width)) {
            throw invalidWidth();
        }
        return width;
    }

    private static ApiException invalidWidth() {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                "w must be one of 320, 480, 640, 960");
    }

    /** Strong validator covering the immutable media id, variant width, and encoder version. */
    public static String variantEtag(UUID imageId, int width) {
        return "\"" + imageId + "-w" + width + "-v" + ENCODER_VERSION + "\"";
    }

    /**
     * Whether this row can possibly produce a resized variant of {@code width}.
     * Known dimensions and MIME type decide immediately; legacy rows with null
     * dimensions are inspected during decode.
     */
    public static boolean supportsVariant(FeedStore.ImageRow metadata, int width) {
        if (metadata == null) {
            return false;
        }
        String mime = metadata.mimeType();
        if (!"image/jpeg".equals(mime) && !"image/png".equals(mime)) {
            return false;
        }
        Integer originalWidth = metadata.width();
        return originalWidth == null || originalWidth > width;
    }

    /**
     * Returns cached variant bytes or renders once per key. Concurrent callers
     * for the same key share one render; failed renders are not cached.
     */
    public Optional<byte[]> getOrRender(UUID imageId, int width, Supplier<Optional<byte[]>> renderer) {
        VariantKey key = new VariantKey(imageId, width, ENCODER_VERSION);
        Optional<byte[]> cached = cached(key);
        if (cached.isPresent()) {
            return cached;
        }
        CompletableFuture<Optional<byte[]>> mine = new CompletableFuture<>();
        CompletableFuture<Optional<byte[]>> leader = inFlight.putIfAbsent(key, mine);
        if (leader != null) {
            try {
                return leader.join();
            } catch (CompletionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw failure;
            }
        }
        try {
            cached = cached(key);
            if (cached.isPresent()) {
                mine.complete(cached);
                return cached;
            }
            Optional<byte[]> rendered = renderWithPermit(renderer);
            if (rendered.isPresent()) {
                cacheVariant(key, rendered.get());
            }
            mine.complete(rendered);
            return rendered;
        } catch (RuntimeException | Error failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    /**
     * Runs the renderer under the fair global render semaphore so a cold burst
     * of distinct keys queues instead of decoding unbounded images at once.
     * Interruption is restored and treated as a best-effort empty result, which
     * makes the controller fall back to the full-size original.
     */
    private Optional<byte[]> renderWithPermit(Supplier<Optional<byte[]>> renderer) {
        try {
            renderPermits.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
        try {
            Optional<byte[]> rendered = renderer.get();
            return rendered == null ? Optional.empty() : rendered;
        } finally {
            renderPermits.release();
        }
    }

    /**
     * Decodes and resizes supported JPEG/PNG bytes to a flattened RGB JPEG.
     * Returns empty when the source is not a bounded JPEG/PNG, no wider than
     * {@code targetWidth}, or cannot be encoded; callers serve the original.
     */
    public Optional<byte[]> encodeVariant(byte[] original, String mimeType, int targetWidth) {
        if (original == null || original.length == 0
                || original.length > StorageService.MAX_FILE_SIZE_BYTES) {
            return Optional.empty();
        }
        if (!"image/jpeg".equals(mimeType) && !"image/png".equals(mimeType)) {
            return Optional.empty();
        }
        if (!ALLOWED_WIDTHS.contains(targetWidth)) {
            return Optional.empty();
        }
        try {
            BufferedImage source = decodeBounded(original);
            if (source == null || source.getWidth() <= targetWidth) {
                return Optional.empty();
            }
            int targetHeight = (int) Math.max(1L,
                    Math.round((double) source.getHeight() * targetWidth / source.getWidth()));
            if (targetHeight <= 0 || targetHeight > FeedImageService.MAX_IMAGE_DIMENSION) {
                return Optional.empty();
            }
            BufferedImage rgb = scaleToOpaqueRgb(source, targetWidth, targetHeight);
            byte[] encoded = encodeJpeg(rgb);
            if (encoded.length == 0 || encoded.length > StorageService.MAX_FILE_SIZE_BYTES) {
                return Optional.empty();
            }
            return Optional.of(encoded);
        } catch (IOException | RuntimeException failure) {
            return Optional.empty();
        }
    }

    private static BufferedImage decodeBounded(byte[] original) throws IOException {
        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(original))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!"JPEG".equalsIgnoreCase(format) && !"png".equalsIgnoreCase(format)) {
                    return null;
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (!safeDimensions(width, height)) {
                    return null;
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null || !safeDimensions(decoded.getWidth(), decoded.getHeight())) {
                    return null;
                }
                return decoded;
            } finally {
                reader.dispose();
            }
        }
    }

    private static boolean safeDimensions(int width, int height) {
        return width > 0 && height > 0
                && width <= FeedImageService.MAX_IMAGE_DIMENSION
                && height <= FeedImageService.MAX_IMAGE_DIMENSION
                && (long) width * height <= MAX_SOURCE_PIXELS;
    }

    private static BufferedImage scaleToOpaqueRgb(BufferedImage source, int width, int height) {
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            // Flatten PNG transparency onto white before JPEG encoding drops alpha.
            graphics.setComposite(AlphaComposite.Src);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setComposite(AlphaComposite.SrcOver);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static byte[] encodeJpeg(BufferedImage image) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            return new byte[0];
        }
        ImageWriter writer = writers.next();
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ImageOutputStream output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.write(null, new IIOImage(image, null, null), param);
            output.flush();
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private Optional<byte[]> cached(VariantKey key) {
        synchronized (cacheLock) {
            byte[] bytes = cache.get(key);
            return bytes == null ? Optional.empty() : Optional.of(bytes);
        }
    }

    private void cacheVariant(VariantKey key, byte[] bytes) {
        if (bytes.length == 0 || bytes.length > maxCacheBytes) {
            return;
        }
        synchronized (cacheLock) {
            byte[] previous = cache.put(key, bytes);
            if (previous != null) {
                cachedBytes -= previous.length;
            }
            cachedBytes += bytes.length;
            Iterator<Map.Entry<VariantKey, byte[]>> eldest = cache.entrySet().iterator();
            while ((cache.size() > maxCacheEntries || cachedBytes > maxCacheBytes) && eldest.hasNext()) {
                byte[] removed = eldest.next().getValue();
                cachedBytes -= removed.length;
                eldest.remove();
            }
        }
    }

    public int cachedEntryCount() {
        synchronized (cacheLock) {
            return cache.size();
        }
    }

    public long cachedByteCount() {
        synchronized (cacheLock) {
            return cachedBytes;
        }
    }

    public long maxCacheBytes() {
        return maxCacheBytes;
    }

    public int maxConcurrentRenders() {
        return maxConcurrentRenders;
    }

    private record VariantKey(UUID imageId, int width, int encoderVersion) {
    }
}
