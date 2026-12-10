package com.nexachat.conversation;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.WallpaperRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Per-member chat wallpaper routes under {@code /api/v1/conversations}
 * (V57, R3). Like mute/archive the state is the caller's own, the calls are
 * idempotent, and the response is an empty {@code 204}: the applied wallpaper
 * is read back from the inbox sync.
 */
@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationWallpaperController {

    private final ConversationWallpaperService wallpaperService;

    public ConversationWallpaperController(ConversationWallpaperService wallpaperService) {
        this.wallpaperService = wallpaperService;
    }

    @PutMapping("/{conversationId}/wallpaper")
    public ResponseEntity<Void> setWallpaper(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId,
            @Valid @RequestBody(required = false) WallpaperRequest request) {
        wallpaperService.setWallpaper(requireUserId(principal), conversationId, request);
        return ResponseEntity.noContent().build();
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
