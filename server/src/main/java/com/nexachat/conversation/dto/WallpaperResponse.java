package com.nexachat.conversation.dto;

/**
 * Response body for custom chat wallpaper photo upload ({@code POST /conversations/{id}/wallpaper/photo}).
 *
 * @param wallpaperKey synced version token ({@code photo:<hex>}) identifying the active custom wallpaper
 * @param wallpaperDim shared 0..100 readability scrim strength
 */
public record WallpaperResponse(String wallpaperKey, int wallpaperDim) {
}
