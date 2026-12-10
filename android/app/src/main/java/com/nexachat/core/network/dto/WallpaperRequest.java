package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Reflective Moshi bean for PUT /conversations/{id}/wallpaper (V57, R3). */
public final class WallpaperRequest {
    /** Synced preset key; null/blank resets to the default theme. */
    @Nullable private final String key;
    /** 0..100 scrim strength; only meaningful while a key is set. */
    private final int dim;

    public WallpaperRequest() {
        this(null, 0);
    }

    public WallpaperRequest(@Nullable String key, int dim) {
        this.key = key;
        this.dim = dim;
    }

    @Nullable public String getKey() {
        return key;
    }

    public int getDim() {
        return dim;
    }
}
