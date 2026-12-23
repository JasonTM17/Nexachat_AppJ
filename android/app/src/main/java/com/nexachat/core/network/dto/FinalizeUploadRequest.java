package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** Reflective Moshi request body to verify and finalize a presigned upload. */
public final class FinalizeUploadRequest {

    @Nullable private final String uploadToken;

    public FinalizeUploadRequest() {
        this(null);
    }

    public FinalizeUploadRequest(@Nullable String uploadToken) {
        this.uploadToken = uploadToken;
    }

    @Nullable public String getUploadToken() { return uploadToken; }
}
