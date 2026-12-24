package com.nexachat.attachment.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import com.nexachat.attachment.model.PersonalWallpaper;
import com.nexachat.attachment.repository.PersonalWallpaperRepository;
@RestController
@RequestMapping("/api/v1/users/me/wallpaper")
public class PersonalWallpaperController {
    private final PersonalWallpaperRepository wallpapers;

    public PersonalWallpaperController(PersonalWallpaperRepository wallpapers) {
        this.wallpapers = wallpapers;
    }

    @GetMapping
    public ResponseEntity<PersonalWallpaper> get(@AuthenticationPrincipal JwtPrincipal principal) {
        return privateResponse(wallpapers.get(owner(principal)));
    }

    @PutMapping
    public ResponseEntity<PersonalWallpaper> put(@AuthenticationPrincipal JwtPrincipal principal,
                                                  @RequestBody PersonalWallpaper request) {
        UUID id = owner(principal);
        return privateResponse(wallpapers.replace(id, request.revision(), request.normalized()));
    }

    private static UUID owner(JwtPrincipal principal) {
        if (principal == null) throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        return principal.userId();
    }

    private static ResponseEntity<PersonalWallpaper> privateResponse(PersonalWallpaper value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(value);
    }
}
