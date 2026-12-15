package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Reflective Moshi bean for {@code POST /api/v1/conversations/{id}/wallpaper/photo}. */
public final class WallpaperResponse {
    @Nullable private final String wallpaperKey;
    private final int wallpaperDim;

    public WallpaperResponse() {
        this(null, 0);
    }

    public WallpaperResponse(@Nullable String wallpaperKey, int wallpaperDim) {
        this.wallpaperKey = wallpaperKey;
        this.wallpaperDim = wallpaperDim;
    }

    @Nullable
    public String getWallpaperKey() {
        return wallpaperKey;
    }

    public int getWallpaperDim() {
        return wallpaperDim;
    }
}
