package com.nexachat.core.network.dto;

import androidx.annotation.NonNull;
import java.util.Objects;

/** Request payload for {@code POST /api/v1/links/preview}. */
public final class LinkPreviewRequest {
    public String url;

    public LinkPreviewRequest() {
    }

    public LinkPreviewRequest(@NonNull String url) {
        this.url = Objects.requireNonNull(url, "url");
    }
}
