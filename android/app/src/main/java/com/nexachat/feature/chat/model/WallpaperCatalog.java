package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.R;
import java.util.List;
/**
 * Curated shared conversation chat wallpaper presets &amp; photo keys (V66). Keys sync
 * through {@code conversations.wallpaper_key}; presets render a theme-independent
 * gradient, while {@code photo:<token>} keys resolve to the shared conversation
 * wallpaper endpoint. A null key means the default theme.
 */
public final class WallpaperCatalog {

    public static final String PHOTO_PREFIX = "photo:";

    /** One synced preset: stable key, localized name, gradient colors. */
    public static final class Preset {
        public final String key;
        public final int nameRes;
        public final int[] colors;
        public final float angle;

        public Preset(String key, int nameRes, float angle, int... colors) {
            this.key = key;
            this.nameRes = nameRes;
            this.angle = angle;
            this.colors = colors;
        }
    }

    public static final Preset AURORA = new Preset(
            "aurora", R.string.wallpaper_aurora, 45f,
            0xFF0F766E, 0xFF0EA5E9, 0xFF38BDF8);
    public static final Preset SUNSET = new Preset(
            "sunset", R.string.wallpaper_sunset, 45f,
            0xFFF97316, 0xFFFB7185, 0xFFFDE68A);
    public static final Preset LAVENDER = new Preset(
            "lavender", R.string.wallpaper_lavender, 315f,
            0xFF7C3AED, 0xFFA78BFA, 0xFFE9D5FF);
    public static final Preset MINT = new Preset(
            "mint", R.string.wallpaper_mint, 135f,
            0xFF065F46, 0xFF10B981, 0xFFA7F3D0);
    public static final Preset PEACH = new Preset(
            "peach", R.string.wallpaper_peach, 225f,
            0xFFFDBA74, 0xFFFBCFE8, 0xFFFFE4E6);
    public static final Preset OCEAN = new Preset(
            "ocean", R.string.wallpaper_ocean, 20f,
            0xFF0C4A6E, 0xFF0369A1, 0xFF7DD3FC);
    public static final Preset MIDNIGHT = new Preset(
            "midnight", R.string.wallpaper_midnight, 315f,
            0xFF0F172A, 0xFF1E293B, 0xFF334155);
    public static final Preset DUNE = new Preset(
            "dune", R.string.wallpaper_dune, 200f,
            0xFFD6A77A, 0xFFE8C39E, 0xFFF5E6D3);

    /** Stable display order; the first entries anchor the picker strip. */
    public static final List<Preset> PRESETS = List.of(
            AURORA, SUNSET, LAVENDER, MINT, PEACH, OCEAN, MIDNIGHT, DUNE);

    private WallpaperCatalog() {
    }

    /** The preset for a synced key, or null for the default theme. */
    @Nullable
    public static Preset byKey(@Nullable String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        for (Preset preset : PRESETS) {
            if (preset.key.equals(key)) {
                return preset;
            }
        }
        return null;
    }

    /** Whether a key names a known preset (unknown keys render as default). */
    public static boolean isValidKey(@NonNull String key) {
        return byKey(key) != null;
    }

    /** True when {@code key} references a shared custom uploaded wallpaper photo. */
    public static boolean isPhotoKey(@Nullable String key) {
        return photoVersion(key) != null;
    }

    /** Extracts the version token from a {@code photo:<token>} key, or {@code null}. */
    @Nullable
    public static String photoVersion(@Nullable String key) {
        if (key == null || !key.startsWith(PHOTO_PREFIX)) {
            return null;
        }
        String token = key.substring(PHOTO_PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }

    /** Builds the API-relative URL for fetching a shared wallpaper photo. */
    @Nullable
    public static String photoUrl(@Nullable String conversationId, @Nullable String wallpaperKey) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        String version = photoVersion(wallpaperKey);
        if (version == null) {
            return null;
        }
        return "/api/v1/conversations/" + conversationId + "/wallpaper/photo?v=" + version;
    }
}
