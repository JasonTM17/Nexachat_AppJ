package com.nexachat.notes.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import java.awt.image.BufferedImage;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import com.nexachat.notes.NotesImageVariantFixtures;
public class NotesImageVariantServiceTest {

    private final NotesImageVariantService service = new NotesImageVariantService();

    @Test
    public void parseWidthAllowsOnlyExactWhitelistAndTreatsBlankAsAbsent() {
        assertThat(NotesImageVariantService.parseWidth(null)).isNull();
        assertThat(NotesImageVariantService.parseWidth("")).isNull();
        assertThat(NotesImageVariantService.parseWidth("   ")).isNull();
        for (int width : new int[] {320, 640, 960}) {
            assertThat(NotesImageVariantService.parseWidth(String.valueOf(width))).isEqualTo(width);
        }
        for (String invalid : new String[] {"0", "-320", "160", "480", "641", "1080", "320px", "abc", "320.0"}) {
            ApiException error = catchThrowableOfType(ApiException.class,
                    () -> NotesImageVariantService.parseWidth(invalid));
            assertThat(error).as("width %s", invalid).isNotNull();
            assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(error.getMessage()).contains("320, 640, 960");
        }
    }

    @Test
    public void supportsVariantKeyOnlyForJpegAndPngStorageKeys() {
        assertThat(NotesImageVariantService.supportsVariantKey("notes/abc.jpg")).isTrue();
        assertThat(NotesImageVariantService.supportsVariantKey("notes/abc.jpeg")).isTrue();
        assertThat(NotesImageVariantService.supportsVariantKey("notes/abc.PNG")).isTrue();
        assertThat(NotesImageVariantService.supportsVariantKey("notes/abc.webp")).isFalse();
        assertThat(NotesImageVariantService.supportsVariantKey("notes/abc")).isFalse();
        assertThat(NotesImageVariantService.supportsVariantKey("notes/abc.")).isFalse();
        assertThat(NotesImageVariantService.supportsVariantKey(null)).isFalse();
    }

    @Test
    public void variantEtagCoversKeyWidthAndEncoderVersion() {
        assertThat(NotesImageVariantService.variantEtag("notes/abc.jpg", 320))
                .isEqualTo("\"notes/abc.jpg-w320-v1\"");
        assertThat(NotesImageVariantService.variantEtag("notes/abc.jpg", 640))
                .isNotEqualTo(NotesImageVariantService.variantEtag("notes/abc.jpg", 320));
        assertThat(NotesImageVariantService.variantEtag("notes/other.jpg", 320))
                .isNotEqualTo(NotesImageVariantService.variantEtag("notes/abc.jpg", 320));
    }

    @Test
    public void encodeVariantResizesJpegPreservingAspectRatioAndReducesBytes() throws Exception {
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        Optional<byte[]> result = service.encodeVariant(original, "image/jpeg", 640);

        assertThat(result).isPresent();
        byte[] variant = result.get();
        BufferedImage decoded = NotesImageVariantFixtures.decode(variant);
        assertThat(decoded.getWidth()).isEqualTo(640);
        assertThat(decoded.getHeight()).isEqualTo(800);
        assertThat(variant.length).isLessThan(original.length);
        assertThat(variant[0] & 0xff).isEqualTo(0xff);
        assertThat(variant[1] & 0xff).isEqualTo(0xd8);
        assertThat(variant).isNotEqualTo(original);

        Optional<byte[]> card = service.encodeVariant(original, "image/jpeg", 320);
        assertThat(card).isPresent();
        BufferedImage cardDecoded = NotesImageVariantFixtures.decode(card.get());
        assertThat(cardDecoded.getWidth()).isEqualTo(320);
        assertThat(cardDecoded.getHeight()).isEqualTo(400);
        assertThat(card.get().length).isLessThan(variant.length);
    }

    @Test
    public void encodeVariantFlattensPngTransparencyOntoWhite() throws Exception {
        byte[] original = NotesImageVariantFixtures.pngWithTransparency(800, 600);
        Optional<byte[]> result = service.encodeVariant(original, "image/png", 640);

        assertThat(result).isPresent();
        BufferedImage decoded = NotesImageVariantFixtures.decode(result.get());
        assertThat(decoded.getWidth()).isEqualTo(640);
        assertThat(decoded.getHeight()).isEqualTo(480);
        int transparentArea = decoded.getRGB(20, 20);
        int r = (transparentArea >> 16) & 0xff;
        int g = (transparentArea >> 8) & 0xff;
        int b = transparentArea & 0xff;
        assertThat(r).as("flattened alpha red channel").isGreaterThan(225);
        assertThat(g).as("flattened alpha green channel").isGreaterThan(225);
        assertThat(b).as("flattened alpha blue channel").isGreaterThan(225);
        int redArea = decoded.getRGB(520, 240);
        assertThat((redArea >> 16) & 0xff).isGreaterThan(180);
        assertThat((redArea >> 8) & 0xff).isLessThan(90);
        assertThat(redArea & 0xff).isLessThan(90);
    }

    @Test
    public void encodeVariantFallsBackForUnsupportedCorruptOversizedAndNarrowSources() throws Exception {
        byte[] jpeg = NotesImageVariantFixtures.jpeg(1080, 1350);
        assertThat(service.encodeVariant(jpeg, "image/webp", 640)).isEmpty();
        assertThat(service.encodeVariant(NotesImageVariantFixtures.bytes("not an image"), "image/jpeg", 640))
                .isEmpty();
        assertThat(service.encodeVariant(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01},
                "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(NotesImageVariantFixtures.oversizedJpegHeader(), "image/jpeg", 640))
                .isEmpty();
        assertThat(service.encodeVariant(jpeg, "image/jpeg", 1080)).isEmpty();
        byte[] narrower = NotesImageVariantFixtures.jpeg(480, 600);
        assertThat(service.encodeVariant(narrower, "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(narrower, "image/png", 640)).isEmpty();
        assertThat(service.encodeVariant(new byte[0], "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(jpeg, "image/jpeg", 641)).isEmpty();
        assertThat(service.encodeVariant(null, "image/jpeg", 640)).isEmpty();
        // A variant that would be larger than the stored original falls back to the original.
        byte[] flat = NotesImageVariantFixtures.flatPng(400, 100);
        assertThat(service.encodeVariant(flat, "image/png", 320)).isEmpty();
    }

    @Test
    public void cacheReusesRenderedVariantAndEvictsByEntryLimit() {
        String key = "notes/first.jpg";
        String otherKey = "notes/second.jpg";
        NotesImageVariantService bounded = new NotesImageVariantService(1024, 1);
        AtomicInteger loads = new AtomicInteger();

        Optional<byte[]> first = bounded.getOrRender(key, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {1, 2, 3});
        });
        Optional<byte[]> hit = bounded.getOrRender(key, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {9});
        });

        assertThat(loads).hasValue(1);
        assertThat(hit).isPresent();
        assertThat(hit.get()).containsExactly(1, 2, 3);
        assertThat(first).isPresent();

        // Width is part of the key: a different width renders separately.
        bounded.getOrRender(key, 320, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {4, 5, 6});
        });
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
        assertThat(loads).hasValue(2);

        bounded.getOrRender(otherKey, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {4, 5, 6});
        });
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);

        bounded.getOrRender(key, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {7, 8, 9});
        });
        assertThat(loads).hasValue(4);
    }

    @Test
    public void cacheEvictsByByteBudgetAndNeverCachesFallbacksOrOversizedEntries() {
        String first = "notes/first.jpg";
        String second = "notes/second.jpg";
        String empty = "notes/empty.jpg";
        NotesImageVariantService bounded = new NotesImageVariantService(4, 16);
        AtomicInteger loads = new AtomicInteger();

        bounded.getOrRender(first, 640, () -> Optional.of(new byte[] {1, 2, 3}));
        bounded.getOrRender(second, 640, () -> Optional.of(new byte[] {4, 5, 6}));
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);

        bounded.getOrRender(first, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {7, 8, 9});
        });
        assertThat(loads).hasValue(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);

        for (int i = 0; i < 2; i++) {
            Optional<byte[]> none = bounded.getOrRender(empty, 640, () -> {
                loads.incrementAndGet();
                return Optional.empty();
            });
            assertThat(none).isEmpty();
        }
        assertThat(loads).hasValue(3);
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);

        bounded.getOrRender(empty, 640, () -> Optional.of(new byte[] {1, 2, 3, 4, 5}));
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);
    }

    @Test
    public void failedRendersAreNotCached() {
        String key = "notes/failing.jpg";
        NotesImageVariantService bounded = new NotesImageVariantService(1024, 16);
        AtomicInteger loads = new AtomicInteger();

        for (int i = 0; i < 2; i++) {
            RuntimeException failure = catchThrowableOfType(RuntimeException.class,
                    () -> bounded.getOrRender(key, 640, () -> {
                        loads.incrementAndGet();
                        throw new IllegalStateException("boom");
                    }));
            assertThat(failure).hasMessage("boom");
        }
        assertThat(loads).hasValue(2);
        assertThat(bounded.cachedEntryCount()).isZero();

        Optional<byte[]> recovered = bounded.getOrRender(key, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {42});
        });
        assertThat(recovered).isPresent();
        assertThat(loads).hasValue(3);
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
    }

    @Test
    public void concurrentRequestsForOneVariantShareSingleRender() throws Exception {
        String key = "notes/concurrent.jpg";
        AtomicInteger loads = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            java.util.function.Supplier<Optional<byte[]>> renderer = () -> {
                loads.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return Optional.of(new byte[] {42});
            };
            Future<Optional<byte[]>> a = pool.submit(() -> service.getOrRender(key, 640, renderer));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Optional<byte[]>> b = pool.submit(() -> service.getOrRender(key, 640, renderer));
            // Let the follower reach the in-flight map (or observe the cache after release).
            Thread.sleep(50);
            release.countDown();
            assertThat(a.get(5, TimeUnit.SECONDS)).isPresent();
            assertThat(b.get(5, TimeUnit.SECONDS)).isPresent();
            assertThat(loads).hasValue(1);
            assertThat(service.cachedEntryCount()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void concurrentDifferentKeysNeverExceedRenderPermitLimit() throws Exception {
        NotesImageVariantService bounded = new NotesImageVariantService(1024 * 1024, 64, 2);
        int requests = 8;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        try {
            java.util.List<Future<Optional<byte[]>>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < requests; i++) {
                String key = "notes/concurrent-" + i + ".jpg";
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return bounded.getOrRender(key, 640, () -> {
                        int now = active.incrementAndGet();
                        maxActive.accumulateAndGet(now, Math::max);
                        try {
                            Thread.sleep(40);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } finally {
                            active.decrementAndGet();
                        }
                        return Optional.of(new byte[] {1, 2, 3});
                    });
                }));
            }
            start.countDown();
            for (Future<Optional<byte[]>> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isPresent();
            }
            assertThat(maxActive.get()).isLessThanOrEqualTo(2);
            assertThat(bounded.maxConcurrentRenders()).isEqualTo(2);
            assertThat(bounded.cachedEntryCount()).isEqualTo(requests);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void cacheBudgetIsHeapAwareAndBoundedByCap() {
        long mib = 1024L * 1024;
        assertThat(NotesImageVariantService.CACHE_HEAP_PERCENT).isEqualTo(0.02);
        assertThat(NotesImageVariantService.heapAwareCacheBudget(256 * mib, 32 * mib, 0.02))
                .isEqualTo((long) (256 * mib * 0.02))
                .isLessThan(32 * mib);
        assertThat(NotesImageVariantService.heapAwareCacheBudget(448 * mib, 32 * mib, 0.02))
                .isEqualTo((long) (448 * mib * 0.02));
        assertThat(NotesImageVariantService.heapAwareCacheBudget(8L * 1024 * mib, 32 * mib, 0.02))
                .isEqualTo(32 * mib);
        assertThat(NotesImageVariantService.heapAwareCacheBudget(0L, 32 * mib, 0.02)).isPositive();
        assertThat(new NotesImageVariantService().maxCacheBytes())
                .isLessThanOrEqualTo(NotesImageVariantService.MAX_CACHE_BYTES_CAP)
                .isLessThanOrEqualTo((long) (Runtime.getRuntime().maxMemory() * 0.02));
        assertThat(catchThrowableOfType(IllegalArgumentException.class,
                () -> new NotesImageVariantService(1024, 16, 0))).isNotNull();
    }
}
