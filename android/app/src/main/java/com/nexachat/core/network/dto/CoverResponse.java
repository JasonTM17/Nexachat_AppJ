package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Server-assigned public image path after a successful profile cover upload. */
public final class CoverResponse {
    @Nullable private String coverUrl;

    @Nullable public String getCoverUrl() { return coverUrl; }
}
