package com.nexachat.linkpreview.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
public final class LinkPreviewModels {

    private LinkPreviewModels() {
    }

    public record PreviewRequest(
            @NotBlank(message = "url is required")
            @Size(max = 2048, message = "url is too long")
            String url) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PreviewResponse(
            String url,
            String title,
            String description,
            String siteName,
            String imageUrl) {
    }
}
