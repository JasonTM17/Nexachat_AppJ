package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;

/** One feed video as the server describes it; {@code url} is relative to the API base. */
public final class FeedVideoRefDto {
    @Nullable private final String url;
    @Nullable private final String mimeType;
    @Nullable private final Integer durationMs;

    public FeedVideoRefDto() {
        this(null, null);
    }

    public FeedVideoRefDto(@Nullable String url, @Nullable String mimeType) {
        this(url, mimeType, null);
    }

    public FeedVideoRefDto(@Nullable String url, @Nullable String mimeType, @Nullable Integer durationMs) {
        this.url = url;
        this.mimeType = mimeType;
        this.durationMs = durationMs;
    }

    @Nullable public String getUrl() { return url; }

    @Nullable public String getMimeType() { return mimeType; }
    @Nullable public Integer getDurationMs() { return durationMs; }
}
