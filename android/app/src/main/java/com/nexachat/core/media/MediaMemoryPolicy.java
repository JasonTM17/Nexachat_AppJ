package com.nexachat.core.media;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Bounded Glide RAM budget (memory cache + bitmap pool) derived from the process heap class.
 *
 * <p>Why the defaults were insufficient: Glide 5.0.10's {@code MemorySizeCalculator} sizes its
 * caches from the display resolution (2 screens of memory cache and 1 screen of bitmap pool on
 * API 26+, 0 on low-RAM devices), capped at 40% of the heap class (33% on low-RAM devices).
 * On a 1080x2400 display that is about 29.7 MiB even on a 256 MiB heap; on a 1440x3200 display
 * about 52.7 MiB. The default therefore scales with screen size instead of the memory the
 * process can actually afford, and can retain 10-20% of the heap class in decoded images.
 *
 * <p>This policy derives both limits from the heap class instead:
 *
 * <ul>
 *   <li>Normal devices: memory cache = 4% of the heap class clamped to 4-16 MiB; bitmap pool =
 *       3% of the heap class clamped to 2-12 MiB (total at most 28 MiB).
 *   <li>Low-RAM devices: memory cache = 3% of the heap class clamped to 2-8 MiB; bitmap pool =
 *       2% of the heap class clamped to 1-4 MiB (total at most 12 MiB).
 * </ul>
 *
 * <p>Typical whole-MiB budgets (rounded down): 256 MiB heap = 10 + 7 = 17 MiB; 512 MiB heap =
 * 16 + 12 = 28 MiB; 1024 MiB heap = 16 + 12 = 28 MiB; 128 MiB low-RAM heap = 3 + 2 = 5 MiB;
 * 256 MiB low-RAM heap = 7 + 4 = 11 MiB. These sit below Glide's screen-derived defaults for
 * common FHD+/QHD+ profiles while keeping enough cache for the visible feed/chat rows.
 *
 * <p>Heap class resolution:
 *
 * <ul>
 *   <li>{@code getLargeMemoryClass()} is used only when the app manifest actually requests a
 *       large heap ({@link ApplicationInfo#FLAG_LARGE_HEAP}); otherwise {@code getMemoryClass()}
 *       is authoritative. NexaChat does not request a large heap today.
 *   <li>When ActivityManager is missing or reports a non-positive memory class, total RAM is
 *       used as a fallback: {@code totalRam / 16} clamped to 64-512 MiB (4 GiB RAM maps to
 *       256 MiB, 8 GiB to 512 MiB).
 *   <li>When total RAM is also unavailable, a 256 MiB heap class is assumed.
 * </ul>
 *
 * <p>All arithmetic happens in whole MiB with {@code long} before converting to bytes and is
 * clamped before multiplication, so extreme or negative inputs cannot overflow. Glide's array
 * pool (4 MiB normal / 2 MiB low-RAM) and the 1 GiB internal disk cache are not changed here.
 */
public final class MediaMemoryPolicy {

    public static final long MIB = 1024L * 1024L;

    static final long NORMAL_MEMORY_CACHE_PERCENT = 4L;
    static final long NORMAL_BITMAP_POOL_PERCENT = 3L;
    static final long LOW_RAM_MEMORY_CACHE_PERCENT = 3L;
    static final long LOW_RAM_BITMAP_POOL_PERCENT = 2L;

    static final long NORMAL_MIN_MEMORY_CACHE_MIB = 4L;
    static final long NORMAL_MAX_MEMORY_CACHE_MIB = 16L;
    static final long NORMAL_MIN_BITMAP_POOL_MIB = 2L;
    static final long NORMAL_MAX_BITMAP_POOL_MIB = 12L;

    static final long LOW_RAM_MIN_MEMORY_CACHE_MIB = 2L;
    static final long LOW_RAM_MAX_MEMORY_CACHE_MIB = 8L;
    static final long LOW_RAM_MIN_BITMAP_POOL_MIB = 1L;
    static final long LOW_RAM_MAX_BITMAP_POOL_MIB = 4L;

    /** Assumed heap class when neither ActivityManager nor total RAM yields a usable value. */
    static final int DEFAULT_HEAP_CLASS_MB = 256;
    static final int MIN_ESTIMATED_HEAP_CLASS_MB = 64;
    static final int MAX_ESTIMATED_HEAP_CLASS_MB = 512;
    /** Total RAM divisor used only when the heap class is unavailable (RAM / 16). */
    static final long TOTAL_RAM_TO_HEAP_CLASS_DIVISOR = 16L;

    /** Byte limits for Glide's two heap-resident caches. */
    public record Budget(long memoryCacheBytes, long bitmapPoolBytes) {
        public Budget {
            if (memoryCacheBytes <= 0L || bitmapPoolBytes <= 0L) {
                throw new IllegalArgumentException("Glide memory limits must be positive");
            }
        }

        /** Combined memory cache and bitmap pool ceiling in bytes. */
        public long totalBytes() {
            return memoryCacheBytes + bitmapPoolBytes;
        }
    }

    private MediaMemoryPolicy() { }

    /** Computes the budget for a device context, falling back safely when services are missing. */
    @NonNull
    public static Budget forContext(@Nullable Context context) {
        if (context == null) {
            return compute(0, false, 0, false, 0L);
        }
        Context app;
        boolean largeHeap = false;
        ActivityManager manager;
        try {
            Context applicationContext = context.getApplicationContext();
            app = applicationContext == null ? context : applicationContext;
            ApplicationInfo info = app.getApplicationInfo();
            largeHeap = info != null && (info.flags & ApplicationInfo.FLAG_LARGE_HEAP) != 0;
            manager = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        } catch (RuntimeException ignored) {
            return compute(0, false, 0, false, 0L);
        }
        if (manager == null) {
            return compute(0, largeHeap, 0, false, 0L);
        }
        int memoryClass = 0;
        int largeMemoryClass = 0;
        boolean lowRam = false;
        long totalRamBytes = 0L;
        try {
            memoryClass = manager.getMemoryClass();
            largeMemoryClass = manager.getLargeMemoryClass();
            lowRam = manager.isLowRamDevice();
            // getMemoryInfo is a binder call; only pay it when the heap class is unusable.
            if (!hasUsableHeapClass(memoryClass, largeHeap, largeMemoryClass)) {
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                manager.getMemoryInfo(info);
                totalRamBytes = info.totalMem;
            }
        } catch (RuntimeException ignored) {
            // Keep whatever values were read; compute() handles the missing ones.
        }
        return compute(memoryClass, largeHeap, largeMemoryClass, lowRam, totalRamBytes);
    }

    /**
     * Pure budget calculation for a resolved device profile.
     *
     * @param memoryClassMb ActivityManager.getMemoryClass() in MiB, or non-positive when unknown
     * @param largeHeap whether the app manifest requests a large heap
     * @param largeMemoryClassMb ActivityManager.getLargeMemoryClass() in MiB, or non-positive
     * @param lowRamDevice whether ActivityManager reports a low-RAM device
     * @param totalRamBytes total physical RAM in bytes, or non-positive when unknown
     */
    @NonNull
    static Budget compute(
            int memoryClassMb,
            boolean largeHeap,
            int largeMemoryClassMb,
            boolean lowRamDevice,
            long totalRamBytes) {
        long heapClassMb = resolveHeapClassMb(
                memoryClassMb, largeHeap, largeMemoryClassMb, totalRamBytes);
        long cachePercent = lowRamDevice
                ? LOW_RAM_MEMORY_CACHE_PERCENT : NORMAL_MEMORY_CACHE_PERCENT;
        long poolPercent = lowRamDevice
                ? LOW_RAM_BITMAP_POOL_PERCENT : NORMAL_BITMAP_POOL_PERCENT;
        long cacheMb = clamp(
                heapClassMb * cachePercent / 100L,
                lowRamDevice ? LOW_RAM_MIN_MEMORY_CACHE_MIB : NORMAL_MIN_MEMORY_CACHE_MIB,
                lowRamDevice ? LOW_RAM_MAX_MEMORY_CACHE_MIB : NORMAL_MAX_MEMORY_CACHE_MIB);
        long poolMb = clamp(
                heapClassMb * poolPercent / 100L,
                lowRamDevice ? LOW_RAM_MIN_BITMAP_POOL_MIB : NORMAL_MIN_BITMAP_POOL_MIB,
                lowRamDevice ? LOW_RAM_MAX_BITMAP_POOL_MIB : NORMAL_MAX_BITMAP_POOL_MIB);
        return new Budget(cacheMb * MIB, poolMb * MIB);
    }

    private static boolean hasUsableHeapClass(
            int memoryClassMb, boolean largeHeap, int largeMemoryClassMb) {
        return (largeHeap && largeMemoryClassMb > 0) || memoryClassMb > 0;
    }

    private static long resolveHeapClassMb(
            int memoryClassMb,
            boolean largeHeap,
            int largeMemoryClassMb,
            long totalRamBytes) {
        if (largeHeap && largeMemoryClassMb > 0) {
            return largeMemoryClassMb;
        }
        if (memoryClassMb > 0) {
            return memoryClassMb;
        }
        if (totalRamBytes > 0L) {
            long totalRamMb = totalRamBytes / MIB;
            long estimated = totalRamMb / TOTAL_RAM_TO_HEAP_CLASS_DIVISOR;
            return clamp(estimated, MIN_ESTIMATED_HEAP_CLASS_MB, MAX_ESTIMATED_HEAP_CLASS_MB);
        }
        return DEFAULT_HEAP_CLASS_MB;
    }

    private static long clamp(long value, long minimum, long maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
