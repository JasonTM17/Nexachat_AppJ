package com.nexachat.attachment.controller;

import com.nexachat.common.util.MultipartRequests;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;
import com.nexachat.attachment.service.AvatarUploadService;
/**
 * Self-service avatar upload: POST /api/v1/users/me/avatar.
 */
@RestController
@RequestMapping("/api/v1/users")
public class AvatarController {

    private final AvatarUploadService avatarUploadService;

    public AvatarController(AvatarUploadService avatarUploadService) {
        this.avatarUploadService = avatarUploadService;
    }

    public record CoverResponse(String coverUrl) {}

    @PostMapping("/me/cover")
    public CoverResponse uploadCover(@AuthenticationPrincipal JwtPrincipal principal,
                                     @RequestParam("file") List<MultipartFile> files) throws IOException {
        if (principal == null) throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        return new CoverResponse(avatarUploadService.uploadCover(principal.userId(),
                MultipartRequests.requireSingleFile(files)));
    }

    @DeleteMapping("/me/cover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeCover(@AuthenticationPrincipal JwtPrincipal principal) {
        if (principal == null) throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        avatarUploadService.removeCover(principal.userId());
    }

    @PostMapping("/me/avatar")
    public AvatarResponse uploadAvatar(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam("file") List<MultipartFile> files) throws IOException {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        MultipartFile file = MultipartRequests.requireSingleFile(files);
        return new AvatarResponse(avatarUploadService.uploadUserAvatar(principal.userId(), file));
    }

    /**
     * Response body: the public URL of the stored avatar.
     *
     * @param avatarUrl URL path served by {@link FileController}
     */
    public record AvatarResponse(String avatarUrl) {
    }
}
