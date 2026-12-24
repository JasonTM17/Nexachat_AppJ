package com.nexachat.linkpreview.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.linkpreview.dto.LinkPreviewModels.PreviewRequest;
import com.nexachat.linkpreview.dto.LinkPreviewModels.PreviewResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.linkpreview.service.LinkPreviewService;
@RestController
@RequestMapping("/api/v1/links")
public class LinkPreviewController {

    private final LinkPreviewService service;

    public LinkPreviewController(LinkPreviewService service) {
        this.service = service;
    }

    @PostMapping("/preview")
    public ResponseEntity<PreviewResponse> preview(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody PreviewRequest request) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.preview(request.url()));
    }
}
