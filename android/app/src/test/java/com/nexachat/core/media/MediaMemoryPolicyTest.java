package com.nexachat.core.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public final class MediaMemoryPolicyTest {

    private static final long MIB = MediaMemoryPolicy.MIB;
    private static final long GIB = 1024L * MIB;

    @Test
    public void normalHeapBudgetsFollowPercentAndClamps() {
        assertBudget(MediaMemoryPolicy.compute(256, false, 512, false, 0L), 10, 7);
        assertBudget(MediaMemoryPolicy.compute(512, false, 512, false, 0L), 16, 12);
        assertBudget(MediaMemoryPolicy.compute(1024, false, 1024, false, 0L), 16, 12);
        assertBudget(MediaMemoryPolicy.compute(768, false, 0, false, 0L), 16, 12);
        assertBudget(MediaMemoryPolicy.compute(384, false, 0, false, 0L), 15, 11);

        // Minimum clamps keep one feed-sized bitmap cacheable on very small heaps.
        assertBudget(MediaMemoryPolicy.compute(64, false, 0, false, 0L), 4, 2);
        assertBudget(MediaMemoryPolicy.compute(32, false, 0, false, 0L), 4, 2);
        assertBudget(MediaMemoryPolicy.compute(1, false, 0, false, 0L), 4, 2);
    }

    @Test
    public void lowRamDeviceUsesSmallerFractionsAndClamps() {
        assertBudget(MediaMemoryPolicy.compute(128, false, 0, true, 0L), 3, 2);
        assertBudget(MediaMemoryPolicy.compute(256, false, 0, true, 0L), 7, 4);
        assertBudget(MediaMemoryPolicy.compute(512, false, 0, true, 0L), 8, 4);
        assertBudget(MediaMemoryPolicy.compute(64, false, 0, true, 0L), 2, 1);
        assertBudget(MediaMemoryPolicy.compute(32, false, 0, true, 0L), 2, 1);

        for (int heapMb : new int[] {64, 128, 256, 512, 1024}) {
            MediaMemoryPolicy.Budget normal =
                    MediaMemoryPolicy.compute(heapMb, false, 0, false, 0L);
            MediaMemoryPolicy.Budget lowRam =
                    MediaMemoryPolicy.compute(heapMb, false, 0, true, 0L);
            assertTrue("low-RAM budget must stay below normal at " + heapMb + " MiB",
                    lowRam.totalBytes() < normal.totalBytes());
        }
    }

    @Test
    public void largeHeapClassIsUsedOnlyWhenManifestRequestsIt() {
        assertBudget(MediaMemoryPolicy.compute(256, true, 512, false, 0L), 16, 12);
        assertBudget(MediaMemoryPolicy.compute(256, false, 512, false, 0L), 10, 7);
        // Invalid large class falls back to the normal heap class.
        assertBudget(MediaMemoryPolicy.compute(256, true, 0, false, 0L), 10, 7);
        assertBudget(MediaMemoryPolicy.compute(256, true, -1, false, 0L), 10, 7);
        // A valid large class still works when the normal class is missing.
        assertBudget(MediaMemoryPolicy.compute(0, true, 512, false, 0L), 16, 12);
        // Low-RAM clamps still apply when a large heap is requested.
        assertBudget(MediaMemoryPolicy.compute(128, true, 256, true, 0L), 7, 4);
    }

    @Test
    public void missingMemoryClassFallsBackToTotalRamThenDefault() {
        // RAM / 16, clamped to 64..512 MiB.
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, false, 4L * GIB), 10, 7);
        assertBudget(MediaMemoryPolicy.compute(-1, false, 0, false, 8L * GIB), 16, 12);
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, false, 2L * GIB), 5, 3);
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, false, 512L * MIB), 4, 2);
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, false, 64L * GIB), 16, 12);
        // No usable RAM value falls back to the 256 MiB default heap class.
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, false, 0L), 10, 7);
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, false, -1L), 10, 7);
        // Low-RAM clamp applies to the RAM-derived fallback too.
        assertBudget(MediaMemoryPolicy.compute(0, false, 0, true, 2L * GIB), 3, 2);
    }

    @Test
    public void extremeAndNegativeValuesCannotOverflow() {
        MediaMemoryPolicy.Budget maxInt =
                MediaMemoryPolicy.compute(Integer.MAX_VALUE, false, 0, false, 0L);
        assertBudget(maxInt, 16, 12);
        assertBudget(MediaMemoryPolicy.compute(
                Integer.MAX_VALUE, true, Integer.MAX_VALUE, false, Long.MAX_VALUE), 16, 12);
        assertBudget(MediaMemoryPolicy.compute(
                Integer.MIN_VALUE, false, 0, true, Long.MIN_VALUE), 7, 4);
        assertEquals(28L * MIB, maxInt.totalBytes());
        assertTrue(maxInt.memoryCacheBytes() > 0L);
        assertTrue(maxInt.bitmapPoolBytes() > 0L);
    }

    @Test
    public void forContextReadsActivityManagerAndRespectsLargeHeapFlag() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        ApplicationInfo info = mock(ApplicationInfo.class);
        info.flags = 0;
        when(context.getApplicationInfo()).thenReturn(info);
        ActivityManager manager = mock(ActivityManager.class);
        when(manager.getMemoryClass()).thenReturn(256);
        when(manager.getLargeMemoryClass()).thenReturn(512);
        when(manager.isLowRamDevice()).thenReturn(false);
        when(context.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(manager);

        assertBudget(MediaMemoryPolicy.forContext(context), 10, 7);
        verify(manager, never()).getMemoryInfo(any(ActivityManager.MemoryInfo.class));

        info.flags = ApplicationInfo.FLAG_LARGE_HEAP;
        assertBudget(MediaMemoryPolicy.forContext(context), 16, 12);

        info.flags = 0;
        when(manager.isLowRamDevice()).thenReturn(true);
        assertBudget(MediaMemoryPolicy.forContext(context), 7, 4);
        info.flags = ApplicationInfo.FLAG_LARGE_HEAP;
        assertBudget(MediaMemoryPolicy.forContext(context), 8, 4);
    }

    @Test
    public void forContextFallsBackWhenActivityManagerIsMissingOrBroken() {
        assertBudget(MediaMemoryPolicy.forContext(null), 10, 7);

        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        ApplicationInfo info = mock(ApplicationInfo.class);
        info.flags = 0;
        when(context.getApplicationInfo()).thenReturn(info);
        when(context.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(null);
        assertBudget(MediaMemoryPolicy.forContext(context), 10, 7);

        ActivityManager broken = mock(ActivityManager.class);
        when(context.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(broken);
        when(broken.getMemoryClass()).thenThrow(new RuntimeException("vendor bug"));
        assertBudget(MediaMemoryPolicy.forContext(context), 10, 7);

        ActivityManager noHeapClass = mock(ActivityManager.class);
        when(context.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(noHeapClass);
        when(noHeapClass.getMemoryClass()).thenReturn(0);
        when(noHeapClass.getLargeMemoryClass()).thenReturn(0);
        when(noHeapClass.isLowRamDevice()).thenReturn(false);
        doAnswer(invocation -> {
            ActivityManager.MemoryInfo memoryInfo = invocation.getArgument(0);
            memoryInfo.totalMem = 2L * GIB;
            return null;
        }).when(noHeapClass).getMemoryInfo(any(ActivityManager.MemoryInfo.class));
        assertBudget(MediaMemoryPolicy.forContext(context), 5, 3);
    }

    @Test
    public void glideModuleAppliesPolicyAndKeepsDiskAndLoaderContract() throws Exception {
        String source = read("src/main/java/com/nexachat/core/media/MediaGlideModule.java");
        assertTrue(source.contains("MediaMemoryPolicy.forContext(context)"));
        assertTrue(source.contains("builder.setMemoryCache(new LruResourceCache("));
        assertTrue(source.contains("memory.memoryCacheBytes()"));
        assertTrue(source.contains("builder.setBitmapPool(new LruBitmapPool("));
        assertTrue(source.contains("memory.bitmapPoolBytes()"));
        assertTrue(source.contains("InternalCacheDiskCacheFactory"));
        assertTrue(source.contains("MediaCacheConfig.GLIDE_DIRECTORY_NAME"));
        assertTrue(source.contains("MediaCacheConfig.GLIDE_DISK_CACHE_BYTES"));
        assertTrue(source.contains("new AuthenticatedOkHttpModelLoader.Factory(entryPoint.okHttpClient())"));
        assertTrue(source.contains("public boolean isManifestParsingEnabled()"));
        assertFalse(source.contains("DownsampleStrategy.NONE"));
    }

    private static void assertBudget(MediaMemoryPolicy.Budget budget, long cacheMb, long poolMb) {
        assertEquals("memory cache MiB", cacheMb * MIB, budget.memoryCacheBytes());
        assertEquals("bitmap pool MiB", poolMb * MIB, budget.bitmapPoolBytes());
        assertEquals("total MiB", (cacheMb + poolMb) * MIB, budget.totalBytes());
    }

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android/app").resolve(relative);
        }
        assertTrue("missing source " + source, Files.exists(source));
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}
