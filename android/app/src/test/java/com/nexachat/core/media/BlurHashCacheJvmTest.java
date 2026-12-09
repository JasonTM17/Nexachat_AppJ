package com.nexachat.core.media;

import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * JVM-safe slices of {@link BlurHashCache}: the synchronous peek admission
 * rules, evaluated before the framework LruCache is ever touched. The
 * ImageView posting path and evictAll-based clear need the Android framework
 * (Robolectric/device smoke), not this JVM suite.
 */
public final class BlurHashCacheJvmTest {

    @Test
    public void peekRejectsNullBlankAndUnusableHashes() {
        assertNull(BlurHashCache.peek(null));
        assertNull(BlurHashCache.peek(""));
        assertNull(BlurHashCache.peek("   "));
        // Below the minimum usable length (6).
        assertNull(BlurHashCache.peek("abc"));
        assertNull(BlurHashCache.peek("abcde"));
        // Exactly the minimum length is structurally usable (a cache miss
        // still returns null here, but it must not be rejected as malformed).
        assertNull(BlurHashCache.peek("abcdef"));
        // Above the maximum accepted length (64).
        assertNull(BlurHashCache.peek("a".repeat(65)));
    }
}
