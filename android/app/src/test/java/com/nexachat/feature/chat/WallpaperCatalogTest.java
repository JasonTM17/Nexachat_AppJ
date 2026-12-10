package com.nexachat.feature.chat;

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
}
