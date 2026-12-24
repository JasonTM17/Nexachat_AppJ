package com.nexachat.feature.chat.map.model;

import androidx.annotation.NonNull;
import java.util.Locale;
/**
 * Pure Web Mercator slippy-map tile and pixel math mirroring {@code site/social/social-map.js},
 * so Android and Web place the shared-location marker at the exact same pixel inside the z16 tile.
 */
public final class LocationThumbnailMath {

    public static final int TILE_SIZE = 256;
    public static final int DEFAULT_ZOOM = 16;
    public static final double MAX_LATITUDE = 85.05112878;

    /** Tile index plus the coordinate's pixel offset inside that 256x256 tile. */
    public record TileCoord(int xtile, int ytile, float px, float py) {
    }

    private LocationThumbnailMath() {
    }

    @NonNull
    public static TileCoord tileFor(double lat, double lon, int zoom) {
        int clampedZoom = Math.max(0, Math.min(22, zoom));
        double n = Math.pow(2.0, clampedZoom);
        int maxIndex = (int) n - 1;
        double safeLon = Double.isFinite(lon) ? lon : 0.0;
        double safeLat = Double.isFinite(lat) ? lat : 0.0;
        double clampedLat = Math.max(-MAX_LATITUDE, Math.min(MAX_LATITUDE, safeLat));

        double xt = ((safeLon + 180.0) / 360.0) * n;
        double sinLat = Math.sin(Math.toRadians(clampedLat));
        double yt = (0.5 - Math.log((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * Math.PI)) * n;

        int xtile = Math.max(0, Math.min(maxIndex, (int) Math.floor(xt)));
        int ytile = Math.max(0, Math.min(maxIndex, (int) Math.floor(yt)));
        float px = (float) ((xt - xtile) * TILE_SIZE);
        float py = (float) ((yt - ytile) * TILE_SIZE);
        return new TileCoord(xtile, ytile, px, py);
    }

    @NonNull
    public static String tileUrl(int zoom, int xtile, int ytile) {
        return "https://tile.openstreetmap.org/" + zoom + "/" + xtile + "/" + ytile + ".png";
    }

    @NonNull
    public static String cacheKey(double lat, double lon, int zoom) {
        return String.format(Locale.ROOT, "%.6f,%.6f@%d", lat, lon, zoom);
    }
}
