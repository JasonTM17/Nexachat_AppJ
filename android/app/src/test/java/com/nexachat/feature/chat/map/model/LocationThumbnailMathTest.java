package com.nexachat.feature.chat.map.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** Parity vectors matching {@code tools/site-tests/social-map.test.mjs}. */
public final class LocationThumbnailMathTest {

    private static final double TOL = 1e-4;

    @Test
    public void nullIslandAtZoomOneLandsAtTileOneOneOrigin() {
        LocationThumbnailMath.TileCoord coord = LocationThumbnailMath.tileFor(0.0, 0.0, 1);
        assertEquals(1, coord.xtile());
        assertEquals(1, coord.ytile());
        assertEquals(0.0f, coord.px(), (float) TOL);
        assertEquals(0.0f, coord.py(), (float) TOL);
    }

    @Test
    public void zoomZeroCentersWorldTile() {
        LocationThumbnailMath.TileCoord coord = LocationThumbnailMath.tileFor(0.0, 0.0, 0);
        assertEquals(0, coord.xtile());
        assertEquals(0, coord.ytile());
        assertEquals(128.0f, coord.px(), (float) TOL);
        assertEquals(128.0f, coord.py(), (float) TOL);
    }

    @Test
    public void hanoiMatchesWebZoom16TileIndices() {
        LocationThumbnailMath.TileCoord coord = LocationThumbnailMath.tileFor(21.0285, 105.8542, 16);
        assertEquals(52038, coord.xtile());
        assertEquals(28850, coord.ytile());
        assertTrue(coord.px() >= 0.0f && coord.px() < 256.0f);
        assertTrue(coord.py() >= 0.0f && coord.py() < 256.0f);
    }

    @Test
    public void clampsPolarAndExtremeLongitudes() {
        LocationThumbnailMath.TileCoord north = LocationThumbnailMath.tileFor(89.0, 0.0, 2);
        assertTrue(north.ytile() >= 0 && north.ytile() < 4);

        LocationThumbnailMath.TileCoord east = LocationThumbnailMath.tileFor(0.0, 179.9999, 3);
        assertEquals(7, east.xtile());

        LocationThumbnailMath.TileCoord southWest = LocationThumbnailMath.tileFor(-89.0, -180.0, 4);
        assertEquals(0, southWest.xtile());
        assertEquals(15, southWest.ytile());
    }

    @Test
    public void buildsDirectOsmTileUrlAndRootLocaleCacheKey() {
        assertEquals("https://tile.openstreetmap.org/16/52038/28850.png",
                LocationThumbnailMath.tileUrl(16, 52038, 28850));
        assertEquals("21.028500,105.854200@16",
                LocationThumbnailMath.cacheKey(21.0285, 105.8542, 16));
    }
}
