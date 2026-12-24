package com.nexachat.feature.safety.dto;

import androidx.annotation.Nullable;
import com.squareup.moshi.Json;
/** `POST /reports` body; `details` and `messageSnapshot` are optional. */
public final class ReportRequest {
    @Json(name = "targetType") public final String targetType;
    @Json(name = "targetId") public final String targetId;
    @Json(name = "reason") public final String reason;
    @Json(name = "details") @Nullable public final String details;
    @Json(name = "messageSnapshot") @Nullable public final String messageSnapshot;

    public ReportRequest(
            String targetType,
            String targetId,
            String reason,
            @Nullable String details,
            @Nullable String messageSnapshot) {
        this.targetType = targetType;
        this.targetId = targetId;
        this.reason = reason;
        this.details = details;
        this.messageSnapshot = messageSnapshot;
    }
}
