package com.nexachat.feature.chat.sticker.model;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import java.util.List;
/**
 * One bundled sticker pack: its wire id, a localized display-name resource and
 * the sticker ids in grid order. Pure data — see {@link StickerCatalog}.
 */
public final class StickerPack {

    private final String id;
    @StringRes private final int nameRes;
    private final List<String> stickerIds;

    public StickerPack(@NonNull String id, @StringRes int nameRes, @NonNull List<String> stickerIds) {
        this.id = id;
        this.nameRes = nameRes;
        this.stickerIds = List.copyOf(stickerIds);
    }

    @NonNull
    public String getId() {
        return id;
    }

    @StringRes
    public int getNameRes() {
        return nameRes;
    }

    @NonNull
    public List<String> getStickerIds() {
        return stickerIds;
    }

    /** {@code file:///android_asset/stickers/<packId>/<stickerId>.webp}. */
    @NonNull
    public String stickerAssetPath(@NonNull String stickerId) {
        return StickerCatalog.stickerAssetPath(id, stickerId);
    }

    /** {@code file:///android_asset/stickers/<packId>/cover.webp}. */
    @NonNull
    public String coverAssetPath() {
        return StickerCatalog.coverAssetPath(id);
    }
}
