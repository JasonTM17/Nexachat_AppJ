package com.nexachat.conversation.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * PUT /conversations/{id}/wallpaper body. A {@code null}/blank {@code key}
 * resets the chat to the default theme (the scrim resets with it); a present
 * key names a synced {@code WallpaperCatalog} preset. {@code dim} is the
 * caller's 0..100 scrim strength and only applies while a key is set.
 */
public record WallpaperRequest(
        @Size(max = 128) String key,
        @Min(0) @Max(100) int dim
) {
}
