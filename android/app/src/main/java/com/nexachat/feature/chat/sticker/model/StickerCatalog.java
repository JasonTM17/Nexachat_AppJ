package com.nexachat.feature.chat.sticker.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.R;
import java.util.List;
/**
 * The bundled sticker catalog: six packs of sixteen illustrated stickers each,
 * shipped as WebP assets under {@code assets/stickers/}. Pure data so the JVM
 * tests can pin wire tokens, ids and asset paths without Android.
 */
public final class StickerCatalog {

    /** Asset-scheme root every sticker URL is built from. */
    public static final String ASSET_ROOT = "file:///android_asset/stickers/";

    /** Sticker ids in grid order, shared by every pack. */
    public static final List<String> STICKER_IDS = List.of(
            "hi", "love", "haha", "wow", "sad", "cry", "angry", "shy",
            "ok", "yes", "no", "think", "sleep", "party", "thanks", "bye");

    private static final List<StickerPack> PACKS = List.of(
            new StickerPack("gc-meo-may", R.string.sticker_pack_name_gc_meo_may, STICKER_IDS),
            new StickerPack("gc-gau-bong", R.string.sticker_pack_name_gc_gau_bong, STICKER_IDS),
            new StickerPack("gc-cun-con", R.string.sticker_pack_name_gc_cun_con, STICKER_IDS),
            new StickerPack("gc-tho-ngoc", R.string.sticker_pack_name_gc_tho_ngoc, STICKER_IDS),
            new StickerPack("gc-vit-vang", R.string.sticker_pack_name_gc_vit_vang, STICKER_IDS),
            new StickerPack("gc-capybara", R.string.sticker_pack_name_gc_capybara, STICKER_IDS));

    private StickerCatalog() {
    }

    @NonNull
    public static List<StickerPack> packs() {
        return PACKS;
    }

    @Nullable
    public static StickerPack findPack(@Nullable String packId) {
        if (packId == null) {
            return null;
        }
        for (StickerPack pack : PACKS) {
            if (pack.getId().equals(packId)) {
                return pack;
            }
        }
        return null;
    }

    /** True only when {@code packId} is a catalog pack that contains {@code stickerId}. */
    public static boolean isKnown(@Nullable String packId, @Nullable String stickerId) {
        StickerPack pack = findPack(packId);
        return pack != null && stickerId != null && pack.getStickerIds().contains(stickerId);
    }

    /** {@code file:///android_asset/stickers/<packId>/<stickerId>.webp}. */
    @NonNull
    public static String stickerAssetPath(@NonNull String packId, @NonNull String stickerId) {
        return ASSET_ROOT + packId + '/' + stickerId + ".webp";
    }

    /** {@code file:///android_asset/stickers/<packId>/cover.webp}. */
    @NonNull
    public static String coverAssetPath(@NonNull String packId) {
        return ASSET_ROOT + packId + "/cover.webp";
    }
}
