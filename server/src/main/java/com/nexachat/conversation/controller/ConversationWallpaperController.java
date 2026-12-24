package com.nexachat.conversation.controller;

import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.attachment.support.SizedInputStreamResource;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.util.MultipartRequests;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.WallpaperRequest;
import com.nexachat.conversation.dto.WallpaperResponse;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import com.nexachat.conversation.service.ConversationWallpaperService;
/**
 * Shared conversation wallpaper routes under {@code /api/v1/conversations}
 * (V66). Every mutation updates the conversation row and fans out a
 * {@code WALLPAPER_UPDATED} snapshot so all participants converge on the same
 * preset or custom uploaded photo.
 */
@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationWallpaperController {

    private final ConversationWallpaperService wallpaperService;
    private final StorageService storageService;

    public ConversationWallpaperController(ConversationWallpaperService wallpaperService,
                                         StorageService storageService) {
        this.wallpaperService = wallpaperService;
        this.storageService = storageService;
    }

    @PutMapping("/{conversationId}/wallpaper")
    public ResponseEntity<Void> setWallpaper(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId,
            @Valid @RequestBody(required = false) WallpaperRequest request) {
        wallpaperService.setWallpaper(requireUserId(principal), conversationId, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{conversationId}/wallpaper/photo")
    public WallpaperResponse uploadWallpaperPhoto(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId,
            @RequestParam("file") List<MultipartFile> files,
            @RequestParam(value = "dim", required = false) Integer dim) throws IOException {
        MultipartFile file = MultipartRequests.requireSingleFile(files);
        return wallpaperService.uploadWallpaperPhoto(
                requireUserId(principal), conversationId, file, dim);
    }

    @GetMapping("/{conversationId}/wallpaper/photo")
    public ResponseEntity<Resource> getWallpaperPhoto(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId,
            @RequestParam(value = "v", required = false) String version) {
        ConversationWallpaperService.StoredWallpaperPhoto photo =
                wallpaperService.loadWallpaperPhoto(requireUserId(principal), conversationId);
        boolean immutableVersion = version != null && !version.isBlank()
                && ("photo:" + version.trim()).equals(photo.wallpaperKey());
        StorageService.StreamHandle handle = storageService.open(photo.storageKey());
        return MediaResponseHelper.respondSafely(handle, h -> {
            long size = h.sizeBytes();
            CacheControl cacheControl = immutableVersion
                    ? CacheControl.maxAge(1, TimeUnit.DAYS).cachePrivate().immutable()
                    : CacheControl.noStore().cachePrivate();
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(photo.mimeType()))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                    .cacheControl(cacheControl)
                    .contentLength(size)
                    .body(new SizedInputStreamResource(h.content(), size));
        });
    }

    @DeleteMapping("/{conversationId}/wallpaper")
    public ResponseEntity<Void> clearWallpaper(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId) {
        wallpaperService.clearWallpaper(requireUserId(principal), conversationId);
        return ResponseEntity.noContent().build();
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
