package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Reflective Moshi request body for attachment and feed-media presign requests. */
public final class PresignUploadRequest {

    @Nullable private final String originalName;
    @Nullable private final String mimeType;
    private final long sizeBytes;
    @Nullable private final Integer width;
    @Nullable private final Integer height;
    @Nullable private final Integer duration;
    @Nullable private final String blurHash;

    public PresignUploadRequest() {
        this(null, null, 0L, null, null, null, null);
    }

    public PresignUploadRequest(
            @Nullable String originalName,
            @Nullable String mimeType,
            long sizeBytes,
            @Nullable Integer width,
            @Nullable Integer height,
            @Nullable Integer duration,
            @Nullable String blurHash) {
        this.originalName = originalName;
        this.mimeType = mimeType;
        this.sizeBytes = sizeBytes;
        this.width = width;
        this.height = height;
        this.duration = duration;
        this.blurHash = blurHash;
    }

    public static PresignUploadRequest forAttachment(
            @Nullable String originalName,
            String mimeType,
            long sizeBytes,
            @Nullable Integer width,
            @Nullable Integer height,
            @Nullable Integer duration,
            @Nullable String blurHash) {
        return new PresignUploadRequest(
                originalName, mimeType, sizeBytes, width, height, duration, blurHash);
    }

    public static PresignUploadRequest forFeedMedia(
            String mimeType,
            long sizeBytes,
            @Nullable Integer width,
            @Nullable Integer height) {
        return new PresignUploadRequest(null, mimeType, sizeBytes, width, height, null, null);
    }

    @Nullable public String getOriginalName() { return originalName; }
    @Nullable public String getMimeType() { return mimeType; }
    public long getSizeBytes() { return sizeBytes; }
    @Nullable public Integer getWidth() { return width; }
    @Nullable public Integer getHeight() { return height; }
    @Nullable public Integer getDuration() { return duration; }
    @Nullable public String getBlurHash() { return blurHash; }
}
