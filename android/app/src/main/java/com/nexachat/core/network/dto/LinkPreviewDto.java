package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** OpenGraph / meta-tag preview returned by {@code POST /api/v1/links/preview}. */
public final class LinkPreviewDto {
    @Nullable public String url;
    @Nullable public String title;
    @Nullable public String description;
    @Nullable public String siteName;
    @Nullable public String imageUrl;

    public LinkPreviewDto() {
    }

    public LinkPreviewDto(
            @Nullable String url,
            @Nullable String title,
            @Nullable String description,
            @Nullable String siteName,
            @Nullable String imageUrl) {
        this.url = url;
        this.title = title;
        this.description = description;
        this.siteName = siteName;
        this.imageUrl = imageUrl;
    }

    public boolean hasRenderableContent() {
        return (title != null && !title.isBlank())
                || (description != null && !description.isBlank())
                || (imageUrl != null && !imageUrl.isBlank())
                || (siteName != null && !siteName.isBlank());
    }
}
