package com.nexachat.attachment.model;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.util.Set;
import java.util.UUID;
import com.nexachat.attachment.support.CoverImage;
/** The revision is an optimistic lock. Empty content means local-only mode. */
public record PersonalWallpaper(UUID revision, String preset, byte[] photo) {
    public static final int MAX_BYTES = 512 * 1024;
    public static final PersonalWallpaper EMPTY = new PersonalWallpaper(null, null, null);
    private static final Set<String> PRESETS = Set.of(
            "aurora", "sunset", "lavender", "mint", "peach", "ocean", "midnight", "dune");

    public PersonalWallpaper normalized() {
        if (preset == null && photo == null) return new PersonalWallpaper(UUID.randomUUID(), null, null);
        if (preset != null && (!PRESETS.contains(preset) || photo != null)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED);
        }
        byte[] jpeg = null;
        if (photo != null) {
            if (photo.length > MAX_BYTES) throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
            jpeg = CoverImage.normalize(photo, 1600, 1600);
            if (jpeg.length > MAX_BYTES) throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        return new PersonalWallpaper(UUID.randomUUID(), preset, jpeg);
    }
}
