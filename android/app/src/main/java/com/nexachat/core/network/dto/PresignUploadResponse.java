package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.Map;

/** Reflective Moshi response for direct-to-object-store presigned upload initialization. */
public final class PresignUploadResponse {

    private final boolean directUploadSupported;
    @Nullable private final String uploadId;
    @Nullable private final String uploadUrl;
    @Nullable private final String method;
    @Nullable private final Map<String, String> requiredHeaders;
    @Nullable private final String uploadToken;
    @Nullable private final String expiresAt;

    public PresignUploadResponse() {
        this(false, null, null, null, Collections.emptyMap(), null, null);
    }

    public PresignUploadResponse(
            boolean directUploadSupported,
            @Nullable String uploadId,
            @Nullable String uploadUrl,
            @Nullable String method,
            @Nullable Map<String, String> requiredHeaders,
            @Nullable String uploadToken,
            @Nullable String expiresAt) {
        this.directUploadSupported = directUploadSupported;
        this.uploadId = uploadId;
        this.uploadUrl = uploadUrl;
        this.method = method;
        this.requiredHeaders = requiredHeaders;
        this.uploadToken = uploadToken;
        this.expiresAt = expiresAt;
    }

    public boolean isDirectUploadSupported() { return directUploadSupported; }
    @Nullable public String getUploadId() { return uploadId; }
    @Nullable public String getUploadUrl() { return uploadUrl; }
    @Nullable public String getMethod() { return method; }
    @Nullable public Map<String, String> getRequiredHeaders() { return requiredHeaders; }
    @Nullable public String getUploadToken() { return uploadToken; }
    @Nullable public String getExpiresAt() { return expiresAt; }
}
