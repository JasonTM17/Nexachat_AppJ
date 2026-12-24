package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
public final class WallpaperCatalogTest {

    @Test
    public void presetsAreUniqueAndWellFormed() {
        assertFalse(WallpaperCatalog.PRESETS.isEmpty());
        Set<String> keys = new HashSet<>();
        for (WallpaperCatalog.Preset preset : WallpaperCatalog.PRESETS) {
            assertTrue("duplicate preset key: " + preset.key, keys.add(preset.key));
            assertNotNull(WallpaperCatalog.byKey(preset.key));
            assertTrue(WallpaperCatalog.isValidKey(preset.key));
            assertTrue(preset.nameRes != 0);
            assertTrue(preset.colors.length >= 2);
        }
    }

    @Test
    public void unknownOrBlankKeysResolveToNullDefault() {
        assertNull(WallpaperCatalog.byKey(null));
        assertNull(WallpaperCatalog.byKey(""));
        assertNull(WallpaperCatalog.byKey("   "));
        assertNull(WallpaperCatalog.byKey("nonexistent"));
        assertFalse(WallpaperCatalog.isValidKey("nonexistent"));
    }

    @Test
    public void auroraKeyResolves() {
        WallpaperCatalog.Preset aurora = WallpaperCatalog.byKey("aurora");
        assertNotNull(aurora);
        assertEquals("aurora", aurora.key);
    }

    @Test
    public void photoKeysAndUrlHelpersWork() {
        assertTrue(WallpaperCatalog.isPhotoKey("photo:abc123def456"));
        assertEquals("abc123def456", WallpaperCatalog.photoVersion("photo:abc123def456"));
        assertEquals(
                "/api/v1/conversations/conv-1/wallpaper/photo?v=abc123def456",
                WallpaperCatalog.photoUrl("conv-1", "photo:abc123def456"));

        assertFalse(WallpaperCatalog.isPhotoKey(null));
        assertFalse(WallpaperCatalog.isPhotoKey("photo:"));
        assertFalse(WallpaperCatalog.isPhotoKey("aurora"));
        assertNull(WallpaperCatalog.photoUrl(" ", "photo:abc123def456"));
        assertNull(WallpaperCatalog.photoUrl("conv-1", "aurora"));
    }
}
