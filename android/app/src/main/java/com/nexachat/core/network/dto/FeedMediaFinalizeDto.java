package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Reflective Moshi response for {@code POST /api/v1/feed/media/{id}/finalize}. */
public final class FeedMediaFinalizeDto {

    @Nullable private final String mediaId;
    @Nullable private final String imageId;
    @Nullable private final String videoId;
    @Nullable private final String url;
    @Nullable private final Integer width;
    @Nullable private final Integer height;
    @Nullable private final String mimeType;

    public FeedMediaFinalizeDto() {
        this(null, null, null, null, null, null, null);
    }

    public FeedMediaFinalizeDto(
            @Nullable String mediaId,
            @Nullable String imageId,
            @Nullable String videoId,
            @Nullable String url,
            @Nullable Integer width,
            @Nullable Integer height,
            @Nullable String mimeType) {
        this.mediaId = mediaId;
        this.imageId = imageId;
        this.videoId = videoId;
        this.url = url;
        this.width = width;
        this.height = height;
        this.mimeType = mimeType;
    }

    @Nullable public String getMediaId() { return mediaId; }
    @Nullable public String getImageId() { return imageId; }
    @Nullable public String getVideoId() { return videoId; }
    @Nullable public String getUrl() { return url; }
    @Nullable public Integer getWidth() { return width; }
    @Nullable public Integer getHeight() { return height; }
    @Nullable public String getMimeType() { return mimeType; }
}
