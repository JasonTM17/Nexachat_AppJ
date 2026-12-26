package com.nexachat.attachment.service;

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
import java.util.function.Supplier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import com.nexachat.attachment.AvatarVariantFixtures;
import com.nexachat.attachment.support.MediaResponseHelper;
public class AvatarVariantServiceTest {

    private final AvatarVariantService service = new AvatarVariantService();

    @Test
    public void parseWidthAllowsOnlyExactAllowlistAndTreatsBlankAsAbsent() {
        assertThat(AvatarVariantService.parseWidth(null)).isNull();
        assertThat(AvatarVariantService.parseWidth("")).isNull();
        assertThat(AvatarVariantService.parseWidth("   ")).isNull();
        for (int width : new int[] {96, 160, 320}) {
            assertThat(AvatarVariantService.parseWidth(String.valueOf(width))).isEqualTo(width);
            assertThat(AvatarVariantService.parseWidth(" " + width + " ")).isEqualTo(width);
        }
        for (String invalid : new String[] {
                "0", "-160", "1", "159", "161", "480", "640", "160px", "abc", "160.0"}) {
            ApiException error = catchThrowableOfType(ApiException.class,
                    () -> AvatarVariantService.parseWidth(invalid));
            assertThat(error).as("width %s", invalid).isNotNull();
            assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
    }

    @Test
    public void variantEtagIsStrongAndCoversKeyWidthAndEncoderVersion() {
        String key = "avatars/123e4567-e89b-12d3-a456-426614174000.jpg";
        assertThat(AvatarVariantService.variantEtag(key, 160))
                .isEqualTo("\"" + key + "-w160-v1\"");
        assertThat(AvatarVariantService.variantEtag(key, 96))
                .isEqualTo("\"" + key + "-w96-v1\"");
        assertThat(AvatarVariantService.variantEtag(key, 320))
                .isEqualTo("\"" + key + "-w320-v1\"");
        assertThat(AvatarVariantService.variantEtag(key, 160))
                .isNotEqualTo(MediaResponseHelper.strongEtagForStorageKey(key));
    }

    @Test
    public void supportsVariantKeyOnlyMatchesServerGeneratedJpegOrPngAvatarKeys() {
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid + ".jpg")).isTrue();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid + ".jpeg")).isTrue();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid + ".png")).isTrue();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid + ".webp")).isFalse();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid + ".gif")).isFalse();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid + ".PNG")).isFalse();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/legacy.png")).isFalse();
        assertThat(AvatarVariantService.supportsVariantKey("avatars/" + uuid)).isFalse();
        assertThat(AvatarVariantService.supportsVariantKey("attachments/" + uuid + ".jpg")).isFalse();
        assertThat(AvatarVariantService.supportsVariantKey(null)).isFalse();
    }

    @Test
    public void encodeVariantResizesJpegPreservingAspectRatioAndReducesBytes() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        Optional<byte[]> result = service.encodeVariant(original, "image/jpeg", 160);

        assertThat(result).isPresent();
        byte[] variant = result.get();
        BufferedImage decoded = AvatarVariantFixtures.decode(variant);
        assertThat(decoded.getWidth()).isEqualTo(160);
        assertThat(decoded.getHeight()).isEqualTo(160);
        assertThat(decoded.getType()).isEqualTo(BufferedImage.TYPE_3BYTE_BGR);
        assertThat(variant.length).isLessThan(original.length);
        assertThat(variant[0] & 0xff).isEqualTo(0xff);
        assertThat(variant[1] & 0xff).isEqualTo(0xd8);
        assertThat(variant).isNotEqualTo(original);
    }

    @Test
    public void encodeVariantSupportsAllAllowlistedWidthsAndPreservesNonSquareAspect() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(800, 600);
        for (int width : new int[] {96, 160, 320}) {
            Optional<byte[]> result = service.encodeVariant(original, "image/jpeg", width);
            assertThat(result).as("width %d", width).isPresent();
            BufferedImage decoded = AvatarVariantFixtures.decode(result.get());
            assertThat(decoded.getWidth()).isEqualTo(width);
            assertThat(decoded.getHeight()).isEqualTo(Math.round(600.0 * width / 800.0));
        }
    }

    @Test
    public void encodeVariantFlattensPngTransparencyOntoWhite() throws Exception {
        byte[] original = AvatarVariantFixtures.pngWithTransparency(800, 600);
        Optional<byte[]> result = service.encodeVariant(original, "image/png", 160);

        assertThat(result).isPresent();
        BufferedImage decoded = AvatarVariantFixtures.decode(result.get());
        assertThat(decoded.getWidth()).isEqualTo(160);
        assertThat(decoded.getHeight()).isEqualTo(120);
        int transparentArea = decoded.getRGB(20, 20);
        int r = (transparentArea >> 16) & 0xff;
        int g = (transparentArea >> 8) & 0xff;
        int b = transparentArea & 0xff;
        assertThat(r).as("flattened alpha red channel").isGreaterThan(225);
        assertThat(g).as("flattened alpha green channel").isGreaterThan(225);
        assertThat(b).as("flattened alpha blue channel").isGreaterThan(225);
        int redArea = decoded.getRGB(130, 60);
        assertThat((redArea >> 16) & 0xff).isGreaterThan(180);
        assertThat((redArea >> 8) & 0xff).isLessThan(90);
        assertThat(redArea & 0xff).isLessThan(90);
    }

    @Test
    public void encodeVariantFallsBackForUnsupportedCorruptOversizedAndNarrowSources() throws Exception {
        byte[] jpeg = AvatarVariantFixtures.jpeg(640, 640);
        assertThat(service.encodeVariant(jpeg, "image/webp", 160)).isEmpty();
        assertThat(service.encodeVariant(AvatarVariantFixtures.bytes("not an image"), "image/jpeg", 160)).isEmpty();
        assertThat(service.encodeVariant(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01},
                "image/jpeg", 160)).isEmpty();
        assertThat(service.encodeVariant(AvatarVariantFixtures.oversizedJpegHeader(), "image/jpeg", 160)).isEmpty();
        assertThat(service.encodeVariant(jpeg, "image/jpeg", 640)).isEmpty();
        byte[] narrow = AvatarVariantFixtures.jpeg(160, 160);
        assertThat(service.encodeVariant(narrow, "image/jpeg", 160)).isEmpty();
        byte[] narrower = AvatarVariantFixtures.jpeg(120, 120);
        assertThat(service.encodeVariant(narrower, "image/jpeg", 160)).isEmpty();
        assertThat(service.encodeVariant(new byte[0], "image/jpeg", 160)).isEmpty();
        assertThat(service.encodeVariant(null, "image/jpeg", 160)).isEmpty();
    }

    @Test
    public void cacheReusesRenderedVariantAndEvictsLeastRecentlyUsedByEntryLimit() {
        String firstKey = "avatars/11111111-1111-4111-8111-111111111111.jpg";
        String secondKey = "avatars/22222222-2222-4222-8222-222222222222.jpg";
        AvatarVariantService bounded = new AvatarVariantService(1024, 2);
        AtomicInteger loads = new AtomicInteger();

        bounded.getOrRender(firstKey, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {1, 2, 3});
        });
        bounded.getOrRender(secondKey, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {4, 5, 6});
        });
        // Access firstKey so secondKey becomes the least-recently-used entry.
        assertThat(bounded.getOrRender(firstKey, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {9});
        })).contains(new byte[] {1, 2, 3});
        bounded.getOrRender("avatars/33333333-3333-4333-8333-333333333333.jpg", 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {7, 8, 9});
        });

        assertThat(loads).hasValue(3);
        assertThat(bounded.cachedEntryCount()).isEqualTo(2);
        // secondKey was evicted; firstKey stayed cached.
        bounded.getOrRender(firstKey, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {0});
        });
        assertThat(loads).hasValue(3);
        bounded.getOrRender(secondKey, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {0});
        });
        assertThat(loads).hasValue(4);
    }

    @Test
    public void cacheEvictsByByteBudgetAndNeverCachesFallbacksOrOversizedEntries() {
        String first = "avatars/11111111-1111-4111-8111-111111111111.jpg";
        String second = "avatars/22222222-2222-4222-8222-222222222222.jpg";
        String empty = "avatars/33333333-3333-4333-8333-333333333333.jpg";
        AvatarVariantService bounded = new AvatarVariantService(4, 16);
        AtomicInteger loads = new AtomicInteger();

        bounded.getOrRender(first, 160, () -> Optional.of(new byte[] {1, 2, 3}));
        bounded.getOrRender(second, 160, () -> Optional.of(new byte[] {4, 5, 6}));
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);

        bounded.getOrRender(first, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {7, 8, 9});
        });
        assertThat(loads).hasValue(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);

        for (int i = 0; i < 2; i++) {
            Optional<byte[]> none = bounded.getOrRender(empty, 160, () -> {
                loads.incrementAndGet();
                return Optional.empty();
            });
            assertThat(none).isEmpty();
        }
        assertThat(loads).hasValue(3);
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);

        bounded.getOrRender(empty, 160, () -> Optional.of(new byte[] {1, 2, 3, 4, 5}));
        assertThat(bounded.cachedEntryCount()).isEqualTo(1);
        assertThat(bounded.cachedByteCount()).isEqualTo(3);
    }

    @Test
    public void differentWidthsForSameKeyCacheSeparately() {
        String key = "avatars/11111111-1111-4111-8111-111111111111.jpg";
        AtomicInteger loads = new AtomicInteger();
        boundedRender(key, 160, loads, new byte[] {1});
        boundedRender(key, 96, loads, new byte[] {2});
        Optional<byte[]> again = service.getOrRender(key, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {3});
        });
        assertThat(again).contains(new byte[] {1});
        assertThat(loads).hasValue(2);
    }

    private void boundedRender(String key, int width, AtomicInteger loads, byte[] bytes) {
        service.getOrRender(key, width, () -> {
            loads.incrementAndGet();
            return Optional.of(bytes);
        });
    }

    @Test
    public void concurrentRequestsForOneVariantShareSingleRender() throws Exception {
        String key = "avatars/11111111-1111-4111-8111-111111111111.jpg";
        AtomicInteger loads = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Supplier<Optional<byte[]>> renderer = () -> {
                loads.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return Optional.of(new byte[] {42});
            };
            Future<Optional<byte[]>> a = pool.submit(() -> service.getOrRender(key, 160, renderer));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Optional<byte[]>> b = pool.submit(() -> service.getOrRender(key, 160, renderer));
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
    public void failedRenderIsNotCachedAndPropagatesToFollowers() {
        String key = "avatars/11111111-1111-4111-8111-111111111111.jpg";
        AtomicInteger loads = new AtomicInteger();
        assertThat(catchThrowableOfType(IllegalStateException.class, () -> service.getOrRender(key, 160, () -> {
            loads.incrementAndGet();
            throw new IllegalStateException("storage down");
        }))).hasMessage("storage down");
        assertThat(service.cachedEntryCount()).isZero();
        Optional<byte[]> recovered = service.getOrRender(key, 160, () -> {
            loads.incrementAndGet();
            return Optional.of(new byte[] {5});
        });
        assertThat(recovered).contains(new byte[] {5});
        assertThat(loads).hasValue(2);
    }

    @Test
    public void concurrentDifferentKeysNeverExceedRenderPermitLimit() throws Exception {
        AvatarVariantService bounded = new AvatarVariantService(1024 * 1024, 64, 2);
        int requests = 8;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        try {
            java.util.List<Future<Optional<byte[]>>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < requests; i++) {
                String key = "avatars/0000000" + i + "-1111-4111-8111-111111111111.jpg";
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return bounded.getOrRender(key, 160, () -> {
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
        assertThat(AvatarVariantService.CACHE_HEAP_PERCENT).isEqualTo(0.02);
        assertThat(AvatarVariantService.heapAwareCacheBudget(256 * mib, 32 * mib, 0.02))
                .isEqualTo((long) (256 * mib * 0.02))
                .isLessThan(32 * mib);
        assertThat(AvatarVariantService.heapAwareCacheBudget(448 * mib, 32 * mib, 0.02))
                .isEqualTo((long) (448 * mib * 0.02));
        assertThat(AvatarVariantService.heapAwareCacheBudget(8L * 1024 * mib, 32 * mib, 0.02))
                .isEqualTo(32 * mib);
        assertThat(AvatarVariantService.heapAwareCacheBudget(0L, 32 * mib, 0.02)).isPositive();
        assertThat(new AvatarVariantService().maxCacheBytes())
                .isLessThanOrEqualTo(AvatarVariantService.MAX_CACHE_BYTES_CAP)
                .isLessThanOrEqualTo((long) (Runtime.getRuntime().maxMemory() * 0.02));
        assertThat(catchThrowableOfType(IllegalArgumentException.class,
                () -> new AvatarVariantService(1024, 16, 0))).isNotNull();
    }
}
