package com.nexachat.feed.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import java.awt.image.BufferedImage;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import com.nexachat.feed.FeedImageVariantFixtures;
public class FeedImageVariantServiceTest {

    private final FeedImageVariantService service = new FeedImageVariantService();

    @Test
    public void parseWidthAllowsOnlyExactWhitelistAndTreatsBlankAsAbsent() {
        assertThat(FeedImageVariantService.parseWidth(null)).isNull();
        assertThat(FeedImageVariantService.parseWidth("")).isNull();
        assertThat(FeedImageVariantService.parseWidth("   ")).isNull();
        for (int width : new int[] {320, 480, 640, 960}) {
            assertThat(FeedImageVariantService.parseWidth(String.valueOf(width))).isEqualTo(width);
        }
        for (String invalid : new String[] {"0", "-640", "641", "1080", "640px", "abc", "640.0"}) {
            ApiException error = catchThrowableOfType(ApiException.class,
                    () -> FeedImageVariantService.parseWidth(invalid));
            assertThat(error).as("width %s", invalid).isNotNull();
            assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
    }

    @Test
    public void encodeVariantResizesJpegPreservingAspectRatioAndReducesBytes() throws Exception {
        byte[] original = FeedImageVariantFixtures.jpeg(1080, 1350);
        Optional<byte[]> result = service.encodeVariant(original, "image/jpeg", 640);

        assertThat(result).isPresent();
        byte[] variant = result.get();
        BufferedImage decoded = FeedImageVariantFixtures.decode(variant);
        assertThat(decoded.getWidth()).isEqualTo(640);
        assertThat(decoded.getHeight()).isEqualTo(800);
        assertThat(decoded.getType()).isEqualTo(BufferedImage.TYPE_3BYTE_BGR);
        assertThat(variant.length).isLessThan(original.length);
        assertThat(variant[0] & 0xff).isEqualTo(0xff);
        assertThat(variant[1] & 0xff).isEqualTo(0xd8);
        assertThat(variant).isNotEqualTo(original);
    }

    @Test
    public void encodeVariantFlattensPngTransparencyOntoWhite() throws Exception {
        byte[] original = FeedImageVariantFixtures.pngWithTransparency(800, 600);
        Optional<byte[]> result = service.encodeVariant(original, "image/png", 640);

        assertThat(result).isPresent();
        BufferedImage decoded = FeedImageVariantFixtures.decode(result.get());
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
        byte[] jpeg = FeedImageVariantFixtures.jpeg(1080, 1350);
        assertThat(service.encodeVariant(jpeg, "image/webp", 640)).isEmpty();
        assertThat(service.encodeVariant(FeedImageVariantFixtures.bytes("not an image"), "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01},
                "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(FeedImageVariantFixtures.oversizedJpegHeader(), "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(jpeg, "image/jpeg", 1080)).isEmpty();
        byte[] narrower = FeedImageVariantFixtures.jpeg(480, 600);
        assertThat(service.encodeVariant(narrower, "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(new byte[0], "image/jpeg", 640)).isEmpty();
        assertThat(service.encodeVariant(jpeg, "image/jpeg", 641)).isEmpty();
    }

    @Test
    public void cacheReusesRenderedVariantAndEvictsByEntryLimit() {
        UUID imageId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        FeedImageVariantService bounded = new FeedImageVariantService(1024, 1);
        AtomicInteger loads = new AtomicInteger();

        Optional<byte[]> first = bounded.getOrRender(imageId, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {1, 2, 3});
        });
        Optional<byte[]> hit = bounded.getOrRender(imageId, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {9});
        });

        assertThat(loads).hasValue(1);
        assertThat(hit).isPresent();
        assertThat(hit.get()).containsExactly(1, 2, 3);
        assertThat(first).isPresent();

        bounded.getOrRender(otherId, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {4, 5, 6});
        });
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);

        bounded.getOrRender(imageId, 640, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {7, 8, 9});
        });
        assertThat(loads).hasValue(3);
    }

    @Test
    public void cacheEvictsByByteBudgetAndNeverCachesFallbacksOrOversizedEntries() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID empty = UUID.randomUUID();
        FeedImageVariantService bounded = new FeedImageVariantService(4, 16);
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

        bounded.getOrRender(empty, 640, () -> Optional.of(new byte[] {1, 2, 3, 4, 5}));
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);
    }

    @Test
    public void concurrentRequestsForOneVariantShareSingleRender() throws Exception {
        UUID imageId = UUID.randomUUID();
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
            Future<Optional<byte[]>> a = pool.submit(() -> service.getOrRender(imageId, 640, renderer));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Optional<byte[]>> b = pool.submit(() -> service.getOrRender(imageId, 640, renderer));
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
        FeedImageVariantService bounded = new FeedImageVariantService(1024 * 1024, 64, 2);
        int requests = 8;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        try {
            java.util.List<Future<Optional<byte[]>>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < requests; i++) {
                UUID imageId = UUID.randomUUID();
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return bounded.getOrRender(imageId, 640, () -> {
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
        assertThat(FeedImageVariantService.CACHE_HEAP_PERCENT).isEqualTo(0.03);
        assertThat(FeedImageVariantService.heapAwareCacheBudget(256 * mib, 64 * mib, 0.03))
                .isEqualTo((long) (256 * mib * 0.03))
                .isLessThan(64 * mib);
        assertThat(FeedImageVariantService.heapAwareCacheBudget(448 * mib, 64 * mib, 0.03))
                .isEqualTo((long) (448 * mib * 0.03));
        // Large heaps stay capped at 64 MiB; a pathological zero heap still yields a positive bound.
        assertThat(FeedImageVariantService.heapAwareCacheBudget(8L * 1024 * mib, 64 * mib, 0.03))
                .isEqualTo(64 * mib);
        assertThat(FeedImageVariantService.heapAwareCacheBudget(0L, 64 * mib, 0.03)).isPositive();
        assertThat(new FeedImageVariantService().maxCacheBytes())
                .isLessThanOrEqualTo(FeedImageVariantService.MAX_CACHE_BYTES_CAP)
                .isLessThanOrEqualTo((long) (Runtime.getRuntime().maxMemory() * 0.03));
        assertThat(catchThrowableOfType(IllegalArgumentException.class,
                () -> new FeedImageVariantService(1024, 16, 0))).isNotNull();
    }

    @Test
    public void interruptedWaiterFallsBackToEmptyAndRestoresInterruptFlag() throws Exception {
        FeedImageVariantService bounded = new FeedImageVariantService(1024, 16, 1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Optional<byte[]>> holder = pool.submit(() ->
                    bounded.getOrRender(UUID.randomUUID(), 640, () -> {
                        entered.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        return Optional.of(new byte[] {1});
                    }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            java.util.concurrent.atomic.AtomicBoolean interrupted = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicReference<Optional<byte[]>> result =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Thread waiter = new Thread(() -> {
                result.set(bounded.getOrRender(UUID.randomUUID(), 640, () -> Optional.of(new byte[] {2})));
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            waiter.start();
            Thread.sleep(100);
            waiter.interrupt();
            waiter.join(5000);
            assertThat(result.get()).isEmpty();
            assertThat(interrupted.get()).isTrue();
            release.countDown();
            assertThat(holder.get(5, TimeUnit.SECONDS)).isPresent();
        } finally {
            pool.shutdownNow();
        }
    }
}
